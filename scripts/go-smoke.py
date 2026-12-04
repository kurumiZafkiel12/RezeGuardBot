"""Exercise the built Go binary against disposable MySQL/Redis and a mock Bot API."""
import argparse
from collections import deque
from concurrent.futures import ThreadPoolExecutor
from contextlib import ExitStack
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import re
import secrets
import socket
import subprocess
import tempfile
import threading
import time
from uuid import uuid4
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen

GROUP, CHANNEL, OWNER, ADMIN, BOT = -100601, -100602, 91, 92, 900
FIRST, SECOND, AD, HIGH = 701, 702, 703, 704
BANNED, DENIED, DELETE_ONLY = 705, 706, 707
NICK = 'Name <A&B>'


def wait(fn, timeout=15):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        try:
            result = fn()
            if result:
                return result
        except (URLError, ConnectionError):
            pass
        time.sleep(0.1)
    raise AssertionError(f'condition did not become true: {fn.__name__}')


def user(uid):
    return dict(id=uid, first_name=NICK, is_bot=uid == BOT)


def chat(cid):
    if cid == GROUP:
        return dict(id=cid, type='supergroup', title='Fixture group')
    if cid == CHANNEL:
        return dict(id=cid, type='channel', title='Fixture log')
    return dict(id=cid, type='private', first_name=NICK)


class API:
    def __init__(self):
        self.lock = threading.Lock()
        self.queue = deque()
        self.messages = []
        self.answers = {}
        self.members = {}
        self.revoked = False
        self.retry = 0
        self.sent_restrictions = []
        self.deleted = []

    def member(self, uid):
        if uid == OWNER:
            return dict(status='creator', user=user(uid), is_anonymous=False)
        if uid == ADMIN and not self.revoked:
            return dict(status='administrator', user=user(uid), can_restrict_members=True)
        return self.members.get(uid, dict(status='member', user=user(uid)))

    def call(self, name, params):
        with self.lock:
            if name == 'getMe':
                return dict(user(BOT), username='FixtureBot')
            if name == 'getUpdates':
                offset = params.get('offset', 0)
                while self.queue and self.queue[0]['update_id'] < offset:
                    self.queue.popleft()
                return list(self.queue)
            if name == 'getChatMember':
                return self.member(params['user_id'])
            if name == 'getChatAdministrators':
                return [self.member(OWNER), self.member(ADMIN)]
            if name == 'getChat':
                return dict(chat(params['chat_id']), bio='')
            if name == 'restrictChatMember':
                uid = params['user_id']
                enabled = params['permissions'].get('can_send_messages', False)
                self.sent_restrictions.append((uid, enabled, time.monotonic()))
                self.members[uid] = (dict(status='member', user=user(uid)) if enabled else
                                     dict(status='restricted', user=user(uid), is_member=True,
                                          until_date=params.get('until_date', 0)))
            if name == 'banChatMember':
                uid = params['user_id']
                self.members[uid] = dict(status='kicked', user=user(uid), until_date=0)
            if name == 'unbanChatMember':
                assert params['only_if_banned'] is True
                uid = params['user_id']
                if self.member(uid)['status'] == 'kicked':
                    self.members[uid] = dict(status='left', user=user(uid))
            if name == 'deleteMessage':
                self.deleted.append((params['chat_id'], params['message_id']))
            if name == 'sendMessage':
                cid, text = params['chat_id'], params['text']
                if '已永久限制发言' in text and not self.retry:
                    self.retry += 1
                    raise ValueError('synthetic rate limit')
                msg = dict(message_id=100 + len(self.messages), chat=chat(cid),
                           date=int(time.time()), text=text)
                assert not params.get('parse_mode'), 'notification uses an implicit parser'
                if params.get('reply_markup'):
                    msg['reply_markup'] = params['reply_markup']
                self.messages.append(msg)
                return msg
            if name == 'answerCallbackQuery':
                self.answers[params['callback_query_id']] = params.get('text', '')
            if name == 'editMessageReplyMarkup':
                return dict(message_id=params['message_id'], chat=chat(params['chat_id']), date=int(time.time()))
            return True

    def find(self, cid, phrase, after=0):
        with self.lock:
            return next((m for m in self.messages if m['chat']['id'] == cid and
                         phrase in m['text'] and m['message_id'] > after), None)


def handler(api):
    class Handler(BaseHTTPRequestHandler):
        def do_POST(self):
            params = json.loads(self.rfile.read(int(self.headers['Content-Length'])) or b'{}')
            method = self.path.rsplit('/', 1)[-1]
            try:
                result = api.call(method, params)
                body = dict(ok=True, result=result)
            except ValueError:
                body = dict(ok=False, error_code=429, description='retry', parameters=dict(retry_after=1))
            if method == 'getUpdates' and not body.get('result'):
                time.sleep(.2)
            status = 200 if body['ok'] else 429
            body = json.dumps(body).encode()
            try:
                self.send_response(status)
                self.send_header('Content-Type', 'application/json')
                self.send_header('Content-Length', str(len(body)))
                self.end_headers()
                self.wfile.write(body)
            except (BrokenPipeError, ConnectionResetError):
                pass

        def log_message(self, *_):
            pass
    return Handler


def smoke(args, mode):
    schema = f'reze_go_{mode.lower()}_{uuid4().hex[:10]}'
    def sql(query, selected=True):
        cmd = [args.mysql, '-h', '127.0.0.1', '-P', str(args.mysql_port), '-u', 'root',
               '--default-character-set=utf8mb4', '-N', '-B']
        if selected:
            cmd.append(schema)
        return subprocess.run(cmd, input=query, text=True, encoding='utf-8',
                              capture_output=True, check=True).stdout.strip()

    sql(f'CREATE DATABASE {schema} CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;', False)
    sql(Path('config/bot.sql').read_text(encoding='utf-8'))
    equal = sql("SELECT CONCAT(@@collation_connection,'/',collation_name) FROM information_schema.columns "
                "WHERE table_schema=DATABASE() AND table_name='auditlog' AND column_name='groupId';")
    assert equal == 'utf8mb4_0900_ai_ci/utf8mb4_general_ci', equal
    sql(f"""INSERT INTO groupinfo(groupId,groupName,captchaMode,intoGroupCheckFlag)
             VALUES('{GROUP}','Fixture group','compute','open');
             INSERT INTO botrecord(groupId,userId,joinTimestamp,violationCount,floodCount)
             VALUES('{GROUP}','{FIRST}','0',3,2),('{GROUP}','{AD}','0',3,2);
             CREATE TABLE governance_feed(group_id BIGINT PRIMARY KEY,channel_id BIGINT);
             INSERT INTO governance_feed VALUES({GROUP},{CHANNEL});
             CREATE TABLE group_antiad_policy(group_id BIGINT PRIMARY KEY,enabled BOOLEAN,
                  use_shared_blacklist BOOLEAN,punish_action VARCHAR(12));
             INSERT INTO group_antiad_policy VALUES({GROUP},1,1,'mute');
             CREATE TABLE shared_ad_signatures(id BIGINT PRIMARY KEY,kind VARCHAR(20),value VARCHAR(200),level INT);
             INSERT INTO shared_ad_signatures VALUES(1,'phrase','ad-fixture',1);""")
    api = API()
    with ExitStack() as stack:
        temp = stack.enter_context(tempfile.TemporaryDirectory(prefix=f'rezego-{mode}-'))
        server = stack.enter_context(ThreadingHTTPServer(('127.0.0.1', 0), handler(api)))
        threading.Thread(target=server.serve_forever, daemon=True).start()
        stack.callback(server.shutdown)
        with socket.socket() as sock:
            sock.bind(('127.0.0.1', 0))
            port = sock.getsockname()[1]
        config = dict(botConfig=dict(token=f'{BOT}:{secrets.token_hex(18)[:35]}', mode=mode, path='https://example.invalid/hook',
                                     secretToken='Fixture_Webhook'))
        config_path = Path(temp) / 'config.json'
        config_path.write_text(json.dumps(config), encoding='utf-8')
        env = dict(os.environ, REZE_MYSQL_DSN=f'root@tcp(127.0.0.1:{args.mysql_port})/{schema}?collation=utf8mb4_0900_ai_ci',
                   REZE_REDIS_URL=f'redis://127.0.0.1:{args.redis_port}/0',
                   REZE_TELEGRAM_LOCAL_API=f'http://127.0.0.1:{server.server_port}', GOMEMLIMIT='256MiB')
        logfile = stack.enter_context((Path(args.logs) / f'{mode}.log').open('w', encoding='utf-8'))
        started = time.monotonic()
        process = subprocess.Popen([args.exe, '-config', str(config_path), '-listen', f'127.0.0.1:{port}'],
                                   env=env, stdout=logfile, stderr=logfile)
        def terminate():
            process.terminate()
            process.wait(timeout=10)
        stack.callback(terminate)
        ready = wait(lambda: 'bot ready' in Path(logfile.name).read_text(encoding='utf-8'))
        assert ready
        startup = time.monotonic() - started
        startup_rss = None
        if os.name == 'nt':
            startup_rss = int(subprocess.check_output(
                ['powershell.exe', '-NoProfile', '-Command', f'(Get-Process -Id {process.pid}).WorkingSet64'],
                text=True).strip())
        update_id = 0
        hook = f'http://127.0.0.1:{port}/hook'
        if mode == 'webhook':
            try:
                urlopen(Request(hook, data=b'{"update_id":1}'))
                raise AssertionError('unsigned webhook accepted')
            except HTTPError as exc:
                assert exc.code == 401

        def update(**body):
            nonlocal update_id
            update_id += 1
            item = dict(update_id=update_id, **body)
            if mode == 'webhook':
                req = Request(hook, data=json.dumps(item).encode(), headers={
                    'X-Telegram-Bot-Api-Secret-Token': 'Fixture_Webhook', 'Content-Type': 'application/json'})
                with urlopen(req, timeout=15) as response:
                    assert response.status == 204
            else:
                with api.lock:
                    api.queue.append(item)
            return str(update_id)

        def join(uid):
            update(chat_member=dict(chat=chat(GROUP), date=int(time.time()), **{'from': user(uid)},
                                    old_chat_member=dict(status='left', user=user(uid)),
                                    new_chat_member=dict(status='member', user=user(uid))))

        def dm(uid, text):
            update(message=dict(message_id=400+update_id, date=int(time.time()), chat=chat(uid),
                                text=text, **{'from': user(uid)}))

        def advert(uid, mid):
            update(message=dict(message_id=mid, date=int(time.time()), chat=chat(GROUP),
                                text='AD-FIXTURE', **{'from': user(uid)}))

        def callback(uid, msg, data):
            cbid = f'callback-{update_id}'
            update(callback_query=dict(id=cbid, message=msg, data=data, chat_instance='mock', **{'from': user(uid)}))
            return wait(lambda: api.answers.get(cbid))

        dm(ADMIN, '/start')
        start_window = time.monotonic()
        join(FIRST)
        first_prompt = wait(lambda: api.find(GROUP, '90 秒内完成验证'))
        join(SECOND)
        verified = wait(lambda: api.find(GROUP, '90 秒内完成验证', first_prompt['message_id']))
        a, b = map(int, re.search(r'(\d+) \+ (\d+)', verified['text']).groups())
        answer = next(x['callback_data'] for x in verified['reply_markup']['inline_keyboard'][0]
                      if int(x['text']) == a+b)
        assert '不属于你' in callback(FIRST, verified, answer)
        assert '验证通过' in callback(SECOND, verified, answer)
        assert not api.sent_restrictions

        advert(AD, 501)
        ad_notice = wait(lambda: api.find(GROUP, '禁言 1 小时'))
        ad_case = ad_notice['reply_markup']['inline_keyboard'][0][0]['url'].rsplit('_', 1)[-1]
        dm(AD, '/start appeal_' + ad_case)
        ad_card = wait(lambda: api.find(CHANNEL, '申诉 #' + ad_case))
        old = api.member(AD)
        new = dict(status='kicked', user=user(AD), until_date=0)
        with api.lock:
            api.members[AD] = new
        update(chat_member=dict(chat=chat(GROUP), date=int(time.time()), **{'from': user(OWNER)},
                                old_chat_member=old, new_chat_member=new))
        assert '已被替换' in callback(OWNER, ad_card, 'ry:' + ad_case)
        assert api.member(AD)['status'] == 'kicked'

        sql(f"UPDATE group_antiad_policy SET punish_action='delete' WHERE group_id={GROUP}")
        advert(DELETE_ONLY, 502)
        wait(lambda: (GROUP, 502) in api.deleted)
        assert api.member(DELETE_ONLY)['status'] == 'member'
        assert sql(f'SELECT COUNT(*) FROM reze_case WHERE user_id={DELETE_ONLY}') == '0'

        sql(f"UPDATE group_antiad_policy SET punish_action='ban' WHERE group_id={GROUP}")
        for uid, approve in [(BANNED, True), (DENIED, False)]:
            advert(uid, 503 + int(approve))
            wait(lambda: api.member(uid)['status'] == 'kicked')
            expected = wait(lambda: sql(f'SELECT id FROM reze_case WHERE user_id={uid}'))
            wait(lambda: sql(f"SELECT COUNT(*) FROM reze_notice WHERE case_id={expected} AND event='penalty' AND state='sent'") == '1')
            dm(uid, '/start appeal_' + expected)
            card = wait(lambda: api.find(CHANNEL, '申诉 #' + expected))
            if approve:
                assert '已解除封禁' in callback(OWNER, card, 'ry:' + expected)
                assert api.member(uid)['status'] == 'left'
            else:
                assert '维持原处罚' in callback(OWNER, card, 'rn:' + expected)
                assert api.member(uid)['status'] == 'kicked'

        notice = wait(lambda: api.find(GROUP, '已永久限制发言'), timeout=115)
        t = next(stamp for uid, enabled, stamp in api.sent_restrictions if uid == FIRST and not enabled)
        assert t - start_window >= 90, t - start_window
        assert NICK in notice['text'] and api.retry == 1
        assert not any(uid == SECOND for uid, _, _ in api.sent_restrictions)
        case = notice['reply_markup']['inline_keyboard'][0][0]['url'].rsplit('_', 1)[-1]
        dm(SECOND, '/start appeal_' + case)
        wait(lambda: api.find(SECOND, '不属于你'))
        dm(FIRST, '/start appeal_' + case)
        staff = wait(lambda: api.find(ADMIN, '申诉 #' + case))
        wait(lambda: api.find(OWNER, '申诉 #' + case))
        decision = wait(lambda: api.find(CHANNEL, '申诉 #' + case))
        dm(FIRST, '/start appeal_' + case)
        wait(lambda: api.find(FIRST, '已提交、已处理'))
        api.revoked = True
        assert '当前没有' in callback(ADMIN, staff, 'ry:' + case)
        assert '已通过' in callback(OWNER, decision, 'ry:' + case)
        assert '已处理' in callback(OWNER, decision, 'rn:' + case)
        assert sql(f"SELECT violationCount,floodCount FROM botrecord WHERE userId='{FIRST}'") == '0\t0'
        assert sql(f"SELECT COUNT(*) FROM auditlog WHERE groupId='{GROUP}' AND userId='{FIRST}' AND action LIKE 'GO_%'") == '3'

        sql(f"UPDATE groupinfo SET captchaMode='highDefense' WHERE groupId='{GROUP}';")
        join(HIGH)
        high = wait(lambda: api.find(GROUP, '临时限制发言 10 分钟'))
        until = api.member(HIGH)['until_date']
        assert 594 <= until - int(time.time()) <= 601, until
        high_id = high['reply_markup']['inline_keyboard'][0][0]['url'].rsplit('_',1)[-1]
        dm(HIGH, '/start verify_' + high_id)
        wait(lambda: api.find(HIGH, '有效期 120 秒'))
        count = sql(f"SELECT deadline-UNIX_TIMESTAMP() FROM reze_verify WHERE id={high_id}")
        assert 116 <= int(count) <= 121, count
        sql(f"UPDATE reze_verify SET deadline=UNIX_TIMESTAMP()-1 WHERE id={high_id}")
        wait(lambda: api.find(GROUP, '仍受原 10 分钟临时限制'))
        assert api.member(HIGH)['until_date'] == until
        assert 'notice not delivered' in Path(logfile.name).read_text(encoding='utf-8')
        rss = f'; startup working set {startup_rss / 2**20:.1f} MiB' if startup_rss is not None else ''
        print(f'{mode} PASS; readiness {startup:.2f}s; restriction after {t-start_window:.2f}s; {equal}{rss}', flush=True)


if __name__ == '__main__':
    p = argparse.ArgumentParser()
    p.add_argument('--exe', required=True)
    p.add_argument('--mysql', required=True)
    p.add_argument('--mysql-port', type=int, required=True)
    p.add_argument('--redis-port', type=int, required=True)
    p.add_argument('--logs', required=True)
    args = p.parse_args()
    Path(args.logs).mkdir(parents=True, exist_ok=True)
    with ThreadPoolExecutor(max_workers=2) as pool:
        outcomes = [pool.submit(smoke, args, mode) for mode in ('longPolling', 'webhook')]
        for item in outcomes:
            item.result()
