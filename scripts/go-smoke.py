"""Exercise the built Go binary against disposable MySQL/Redis and a mock Bot API."""
import argparse
from collections import deque
from concurrent.futures import ThreadPoolExecutor
from contextlib import ExitStack
from email.parser import BytesParser
from email.policy import default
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

OWNER, ADMIN, BOT = 91, 92, 900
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


class API:
    def __init__(self, group, channel):
        self.group = group
        self.channel = channel
        self.lock = threading.Lock()
        self.queue = deque()
        self.messages = []
        self.answers = {}
        self.members = {}
        self.revoked = False
        self.retry = 0
        self.sent_restrictions = []
        self.deleted = []
        self.approvals = []
        self.denials = []
        self.permissions = dict(can_send_messages=True, can_invite_users=False)

    def chat(self, cid):
        if cid == self.group:
            return dict(id=cid, type='supergroup', title='Fixture group')
        if cid == self.channel:
            return dict(id=cid, type='channel', title='Fixture log')
        return dict(id=cid, type='private', first_name=NICK)

    def member(self, uid):
        if uid == OWNER:
            return dict(status='creator', user=user(uid), is_anonymous=False)
        if uid == ADMIN and not self.revoked:
            return dict(status='administrator', user=user(uid), can_restrict_members=True, can_delete_messages=True)
        if uid == 849:
            return dict(status='administrator', user=user(uid), can_restrict_members=False, can_delete_messages=True)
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
                uid = params['chat_id']
                return dict(self.chat(uid), bio='ad-fixture' if uid == 818 else '', permissions=self.permissions)
            if name == 'restrictChatMember':
                uid = params['user_id']
                enabled = params['permissions'].get('can_send_messages', False)
                self.sent_restrictions.append((uid, enabled, params.get('until_date', 0), time.monotonic()))
                self.members[uid] = (dict(status='member', user=user(uid)) if enabled else
                                     dict(status='restricted', user=user(uid), is_member=True,
                                          until_date=params.get('until_date', 0)))
            if name == 'banChatMember':
                uid = params['user_id']
                self.members[uid] = dict(status='kicked', user=user(uid), until_date=params.get('until_date', 0))
            if name == 'unbanChatMember':
                assert params['only_if_banned'] is True
                uid = params['user_id']
                if self.member(uid)['status'] == 'kicked':
                    self.members[uid] = dict(status='left', user=user(uid))
            if name == 'deleteMessage':
                self.deleted.append((params['chat_id'], params['message_id']))
            if name == 'deleteMessages':
                self.deleted.extend((params['chat_id'], mid) for mid in params['message_ids'])
            if name == 'setChatPermissions':
                self.permissions = params['permissions']
            if name == 'approveChatJoinRequest':
                self.approvals.append(params['user_id'])
            if name == 'declineChatJoinRequest':
                self.denials.append(params['user_id'])
            if name in ('sendMessage', 'sendPhoto'):
                cid = int(params['chat_id'])
                text = params.get('text', params.get('caption'))
                if '已永久限制发言' in text and not self.retry:
                    self.retry += 1
                    raise ValueError('synthetic rate limit')
                msg = dict(message_id=100 + len(self.messages), chat=self.chat(cid),
                           date=int(time.time()), text=text)
                if '已永久限制发言' in text:
                    assert not params.get('parse_mode'), 'penalty notice must preserve literal nicknames'
                if params.get('reply_markup'):
                    msg['reply_markup'] = params['reply_markup']
                if name == 'sendPhoto':
                    assert params.get('photo_valid')
                    msg['test_photo'] = True
                self.messages.append(msg)
                return msg
            if name == 'answerCallbackQuery':
                self.answers[params['callback_query_id']] = params.get('text', '')
            if name == 'editMessageReplyMarkup':
                return dict(message_id=params['message_id'], chat=self.chat(params['chat_id']), date=int(time.time()))
            return True

    def find(self, cid, phrase, after=0):
        with self.lock:
            return next((m for m in self.messages if m['chat']['id'] == cid and
                         phrase in m['text'] and m['message_id'] > after), None)


def handler(api):
    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            if self.path == '/cas/check?user_id=816':
                body = dict(ok=True, result=dict(confirmed=True))
            else:
                body = dict(ok=False, error_code=404)
            self.send_response(200 if body['ok'] else 404)
            self.send_header('Content-Type', 'application/json')
            self.end_headers()
            self.wfile.write(json.dumps(body).encode())

        def do_POST(self):
            content_type = self.headers.get('Content-Type', '')
            if self.headers.get('Transfer-Encoding') == 'chunked':
                chunks = []
                while True:
                    size = int(self.rfile.readline().strip(), 16)
                    if not size:
                        self.rfile.readline()
                        break
                    chunks.append(self.rfile.read(size))
                    self.rfile.readline()
                raw = b''.join(chunks)
            else:
                raw = self.rfile.read(int(self.headers.get('Content-Length', '0')))
            if content_type.startswith('multipart/form-data'):
                mime = BytesParser(policy=default).parsebytes(b'Content-Type: ' + content_type.encode() + b'\r\n\r\n' + raw)
                params = {}
                for field in mime.iter_parts():
                    name = field.get_param('name', header='content-disposition')
                    if field.get_filename():
                        params['photo_valid'] = field.get_payload(decode=True).startswith(b'\x89PNG\r\n\x1a\n')
                    elif name == 'reply_markup':
                        params[name] = json.loads(field.get_payload(decode=True))
                    else:
                        params[name] = field.get_payload(decode=True).decode()
            else:
                params = json.loads(raw or b'{}')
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
    GROUP = -1006000000000-secrets.randbelow(1_000_000_000)
    CHANNEL = GROUP-1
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
             UPDATE groupinfo SET reportFlag='open' WHERE groupId='{GROUP}';
             INSERT INTO botrecord(groupId,userId,joinTimestamp,violationCount,floodCount)
             VALUES('{GROUP}','{FIRST}','0',3,2),('{GROUP}','{AD}','0',3,2);
             CREATE TABLE governance_feed(group_id BIGINT PRIMARY KEY,channel_id BIGINT,cursor_id BIGINT NOT NULL DEFAULT 0);
             INSERT INTO governance_feed VALUES({GROUP},{CHANNEL},0);
             INSERT INTO auditlog(groupId,userId,action,reason) VALUES('{GROUP}','{FIRST}','LEGACY_FIXTURE','旧游标待投递');
             CREATE TABLE group_antiad_policy(group_id BIGINT PRIMARY KEY,enabled BOOLEAN,
                  use_shared_blacklist BOOLEAN,punish_action VARCHAR(12));
             INSERT INTO group_antiad_policy VALUES({GROUP},1,1,'mute');
             CREATE TABLE shared_ad_signatures(id BIGINT PRIMARY KEY,kind VARCHAR(20),value VARCHAR(200),level INT);
             INSERT INTO shared_ad_signatures VALUES(1,'phrase','ad-fixture',1);""")
    api = API(GROUP, CHANNEL)
    chat = api.chat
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
                   REZE_REDIS_URL=f"redis://127.0.0.1:{args.redis_port}/{10 if mode == 'webhook' else 11}",
                   REZE_CAS_LOCAL_API=f'http://127.0.0.1:{server.server_port}/cas/check',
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

        def update(expected=204, **body):
            nonlocal update_id
            update_id += 1
            item = dict(update_id=update_id, **body)
            if mode == 'webhook':
                req = Request(hook, data=json.dumps(item).encode(), headers={
                    'X-Telegram-Bot-Api-Secret-Token': 'Fixture_Webhook', 'Content-Type': 'application/json'})
                try:
                    with urlopen(req, timeout=15) as response:
                        assert response.status == expected
                except HTTPError as exc:
                    if exc.code != expected:
                        raise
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

        def group_message(uid, mid, text=None, **extra):
            msg = dict(message_id=mid, date=int(time.time()), chat=chat(GROUP), **{'from': user(uid)}, **extra)
            if text is not None:
                msg['text'] = text
            update(message=msg)
            return msg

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
        assert api.member(FIRST)['status'] == 'restricted' and api.member(FIRST)['until_date'] > 0
        assert api.member(SECOND)['status'] == 'member'
        assert len(api.sent_restrictions) == 3

        wait(lambda: api.find(CHANNEL, '旧游标待投递'))
        assert sql("SELECT COUNT(*) FROM reze_schema_migration WHERE name='legacy-audit-cursor'") == '1'
        dm(OWNER, '/preview')
        menu = wait(lambda: api.find(OWNER, '验证方式预览'))
        for mode_name, label in [('compute', '算术验证'), ('emoji', '渐进表情'),
                                 ('channel', '关注关联频道'), ('keypad', '高防私聊键盘')]:
            assert '已打开' in callback(OWNER, menu, f'pv:{mode_name}')
            question = wait(lambda: api.find(OWNER, '预览 · ' + label))
            keys = [key for row in question['reply_markup']['inline_keyboard'] for key in row]
            text = question['text']
            if mode_name == 'compute':
                x, y = map(int, re.search(r'(\d+) \+ (\d+)', text).groups())
                selected = [str(x + y)]
            elif mode_name == 'emoji':
                names = dict(zip(['苹果', '小猫', '西瓜', '汽车', '熊猫', '飞机'], ['🍎', '🐱', '🍉', '🚗', '🐼', '✈️']))
                selected = [names[re.search(r'「([^」]+)」', text).group(1)]]
            elif mode_name == 'keypad':
                assert question.get('test_photo') and len(keys) == 11
                assert '已输入 1 位' in callback(OWNER, question, next(x['callback_data'] for x in keys if x['text'] == '1'))
                assert '已清除' in callback(OWNER, question, next(x['callback_data'] for x in keys if x['text'] == '清除'))
                continue
            else:
                selected = ['模拟完成验证']
            for key in selected:
                result = callback(OWNER, question, next(x['callback_data'] for x in keys if x['text'] == key))
            assert '预览通过' in result
        assert len(api.sent_restrictions) == 3

        # Force a database failure after Telegram confirms the release for this fixture user.
        recovery_user = 848
        join(recovery_user)
        recovery_prompt = wait(lambda: api.find(GROUP, '90 秒内完成验证', verified['message_id']))
        x, y = map(int, re.search(r'(\d+) \+ (\d+)', recovery_prompt['text']).groups())
        recovery_answer = next(key['callback_data'] for key in recovery_prompt['reply_markup']['inline_keyboard'][0]
                               if int(key['text']) == x + y)
        sql(f"""DELIMITER //
CREATE TRIGGER fixture_verification_write_failure BEFORE UPDATE ON reze_verify
FOR EACH ROW BEGIN IF OLD.user_id={recovery_user} AND NEW.state='verified'
THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='fixture write failed'; END IF; END//
DELIMITER ;
""")
        update(expected=503, callback_query=dict(id='fixture-recovery', message=recovery_prompt,
               data=recovery_answer, chat_instance='mock', **{'from': user(recovery_user)}))
        wait(lambda: api.member(recovery_user)['status'] == 'member')
        assert sql(f'SELECT state FROM reze_verify WHERE user_id={recovery_user}') == 'releasing'
        sql(f'UPDATE reze_verify SET deadline=UNIX_TIMESTAMP()-1 WHERE user_id={recovery_user}')
        sql('DROP TRIGGER fixture_verification_write_failure')
        wait(lambda: sql(f'SELECT state FROM reze_verify WHERE user_id={recovery_user}') == 'verified')
        assert all(uid != recovery_user or enabled or until > 0
                   for uid, enabled, until, _ in api.sent_restrictions)

        group_message(OWNER, 600, '/files delete')
        wait(lambda: sql(f"SELECT file_mode FROM group_p0_controls WHERE group_id={GROUP}") == 'delete')
        group_message(849, 640, '/files ban')
        wait(lambda: api.find(GROUP, '启用自动封禁需要'))
        assert sql(f"SELECT file_mode FROM group_p0_controls WHERE group_id={GROUP}") == 'delete'
        group_message(849, 641, '/govern matrix on')
        wait(lambda: api.find(GROUP, '启用自动处罚需要'))
        assert sql(f"SELECT COUNT(*) FROM governance_content WHERE group_id={GROUP} AND matrix=1") == '0'
        group_message(810, 601, document=dict(file_id='fixture', file_unique_id='file', file_name='test.ＥＸＥ'))
        wait(lambda: (GROUP, 601) in api.deleted)
        sticker = dict(file_id='s', file_unique_id='s', type='regular', width=2, height=2,
                       is_animated=False, is_video=False, set_name='FixturePack')
        ref = group_message(810, 602, sticker=sticker)
        group_message(OWNER, 603, '/bansticker', reply_to_message=ref)
        wait(lambda: sql(f"SELECT COUNT(*) FROM group_blocked_sticker_sets WHERE group_id={GROUP}") == '1')
        group_message(810, 604, sticker=sticker)
        wait(lambda: (GROUP, 604) in api.deleted)
        sql(f"UPDATE groupinfo SET clearInfoFlag='open' WHERE groupId='{GROUP}'")
        group_message(810, 605, new_chat_title='Renamed group')
        wait(lambda: (GROUP, 605) in api.deleted)
        group_message(OWNER, 606, '/lockall')
        wait(lambda: api.permissions.get('can_send_messages') is False)
        group_message(OWNER, 607, '/unlockall')
        wait(lambda: api.permissions.get('can_send_messages') is True)
        assert api.permissions.get('can_invite_users') is False
        group_message(OWNER, 608, '/slowmode 20')
        wait(lambda: sql(f"SELECT slow_seconds FROM group_p0_controls WHERE group_id={GROUP}") == '20')
        group_message(810, 609, 'Normal note')
        group_message(810, 610, 'Second note')
        wait(lambda: (GROUP, 610) in api.deleted)
        group_message(OWNER, 611, '/slowmode 0')
        wait(lambda: sql(f"SELECT slow_seconds FROM group_p0_controls WHERE group_id={GROUP}") == '0')
        group_message(OWNER, 612, f'/info {FIRST}')
        wait(lambda: api.find(GROUP, '违规 3 · 刷屏 2'))
        group_message(OWNER, 630, '/rule add phrase 违规引流')
        wait(lambda: sql(f"SELECT COUNT(*) FROM moderation_rule WHERE group_id={GROUP}") == '1')
        update(edited_message=dict(message_id=631,date=int(time.time()),edit_date=int(time.time()),
                                   chat=chat(GROUP),text='违 规 引 流',**{'from':user(810)}))
        wait(lambda: (GROUP, 631) in api.deleted)
        assert sql('SELECT COUNT(*) FROM reze_case WHERE user_id=810') == '0'

        target = group_message(811, 613, 'A reportable sample')
        group_message(810, 614, '@admin 请处理', reply_to_message=target)
        card = wait(lambda: api.find(CHANNEL, '成员举报 #'))
        report_id = re.search(r'举报 #(\d+)', card['text']).group(1)
        assert '已处理' in callback(OWNER, card, f'rr:{report_id}:delete')
        wait(lambda: (GROUP, 613) in api.deleted)
        group_message(OWNER, 615, '/tempban 812 1m')
        wait(lambda: api.member(812)['status'] == 'kicked')
        temp_id = wait(lambda: sql('SELECT id FROM reze_case WHERE user_id=812 AND state="open"'))
        temp_audit = wait(lambda: api.find(CHANNEL, '管理员执行 /tempban'))
        assert '已解除' in callback(OWNER, temp_audit, f'ru:{temp_id}')
        wait(lambda: api.member(812)['status'] == 'left')
        group_message(OWNER, 616, '/tempban 813 1m')
        wait(lambda: api.member(813)['status'] == 'kicked')
        wait(lambda: sql('SELECT id FROM reze_case WHERE user_id=813 AND state="open"'))
        with api.lock:
            api.members[813]['until_date'] = int(time.time()) - 1
            modified_until = api.members[813]['until_date']
        sql(f'UPDATE reze_case SET until_at={modified_until} WHERE user_id=813')
        wait(lambda: api.member(813)['status'] == 'left')

        sql(f"INSERT INTO governance_content(group_id,links,matrix,scripts,domains) VALUES({GROUP},1,1,1,'example.com')")
        group_message(810, 617, 'https://docs.example.com/allowed')
        group_message(810, 618, 'https://t.me/+foreign-invite')
        wait(lambda: (GROUP, 618) in api.deleted)
        assert (GROUP, 617) not in api.deleted
        group_message(810, 619, 'Пример русского сообщения')
        wait(lambda: (GROUP, 619) in api.deleted)
        marker = uuid4().hex
        for i in range(3):
            group_message(820+i, 620+i, f'https://example.com/{marker}')
        wait(lambda: all(api.member(uid)['status'] == 'kicked' for uid in (820, 821, 822)))
        wait(lambda: all((GROUP, mid) in api.deleted for mid in (620, 621, 622)))

        sql(f"INSERT INTO group_community(group_id,entry_gate,bio_check,welcome_text,welcome_ttl,rules_text) VALUES({GROUP},1,1,'欢迎 {{user}}',5,'群规样本')")
        group_message(OWNER, 625, '/notes set 下载 5 https://example.com 资料样本')
        wait(lambda: sql(f"SELECT COUNT(*) FROM group_resource_note WHERE group_id={GROUP}") == '1')
        group_message(810, 626, '#下载')
        note = wait(lambda: api.find(GROUP, '资料样本'))
        group_message(810, 627, '/rules')
        wait(lambda: api.find(GROUP, '群规样本'))
        dm(810, f'/rules {GROUP}')
        wait(lambda: api.find(810, '群规样本'))
        group_message(818, 628, 'ordinary text')
        wait(lambda: api.member(818)['status'] == 'kicked')
        for uid in (815, 816):
            update(chat_join_request=dict(chat=chat(GROUP), date=int(time.time()), user_chat_id=uid, **{'from': user(uid)}))
        welcome_challenge = wait(lambda: api.find(815, '入群验证 · 群'))
        x, y = map(int, re.search(r'(\d+) \+ (\d+)', welcome_challenge['text']).groups())
        key = next(xkey['callback_data'] for xkey in welcome_challenge['reply_markup']['inline_keyboard'][0] if int(xkey['text']) == x+y)
        assert '不属于你' in callback(816, welcome_challenge, key)
        assert '验证通过' in callback(815, welcome_challenge, key)
        wait(lambda: 815 in api.approvals)
        wait(lambda: 816 in api.denials)
        sql(f"UPDATE groupinfo SET intoGroupCheckFlag='close' WHERE groupId='{GROUP}'")
        join(830)
        old_welcome = wait(lambda: api.find(GROUP, '欢迎 '))
        join(831)
        new_welcome = wait(lambda: api.find(GROUP, '欢迎 ', old_welcome['message_id']))
        sql(f"UPDATE groupinfo SET intoGroupCheckFlag='open' WHERE groupId='{GROUP}'")
        wait(lambda: (GROUP, old_welcome['message_id']) in api.deleted)
        wait(lambda: (GROUP, new_welcome['message_id']) in api.deleted)
        wait(lambda: (GROUP, note['message_id']) in api.deleted)
        for uid in range(840, 845):
            update(chat_member=dict(chat=chat(GROUP), date=int(time.time()), **{'from': user(ADMIN)},
                old_chat_member=dict(status='member', user=user(uid)),
                new_chat_member=dict(status='kicked', user=user(uid), until_date=0)))
        wait(lambda: api.find(OWNER, '管理员异常批量处置'))
        group_message(OWNER, 629, '/zombies')
        wait(lambda: api.find(OWNER, '疑似注销账号'))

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
        t = next(stamp for uid, enabled, until, stamp in api.sent_restrictions
                 if uid == FIRST and not enabled and until == 0)
        assert t - start_window >= 90, t - start_window
        assert NICK in notice['text'] and api.retry == 1
        assert all(uid != SECOND or enabled or until > 0 for uid, enabled, until, _ in api.sent_restrictions)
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
