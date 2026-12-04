"""Run the packaged bot against disposable MySQL 8 and Redis instances and a local Bot API."""

import argparse
import json
import queue
import subprocess
import tempfile
import threading
import time
import xml.etree.ElementTree as ET
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from itertools import count
from pathlib import Path
from urllib.error import HTTPError
from urllib.parse import parse_qs, urlsplit
from urllib.request import Request, urlopen

ROOT = Path(__file__).resolve().parents[1]
OWNER, BOT, CHANNEL = 101, 999, -1008900123002
SECRET = "test_webhook_secret"


def user(identifier):
    return {"id": identifier, "is_bot": identifier == BOT, "first_name": f"U{identifier}",
            **({"username": "RezeSmokeBot", "can_join_groups": True} if identifier == BOT else {})}


def chat(identifier):
    kind = "channel" if identifier == CHANNEL else "supergroup" if identifier < 0 else "private"
    return {"id": identifier, "type": kind, "title": "Acceptance",
            **({"invite_link": "https://t.me/+ownSmoke"} if kind == "supergroup" else {})}


def message(identifier, where, author, **fields):
    return {"message_id": identifier, "from": user(author), "chat": chat(where), "date": int(time.time()), **fields}


def wait_for(check, description, timeout=25):
    until = time.monotonic() + timeout
    while time.monotonic() < until:
        value = check()
        if value:
            return value
        time.sleep(0.15)
    raise AssertionError(description)


class Telegram:
    def __init__(self):
        self.updates = queue.Queue()
        self.polling = {}
        self.calls = []
        self.sanctions = {}
        self.member_status = {}
        self.profiles = {}
        self.bios = {}
        self.rate_limit_once = set()
        self.fail_ban_once = set()
        self.cas = {}
        self.blocked_fragment = None
        self.lock = threading.Lock()
        self.ids = count(5000)

    def result(self, method, body):
        with self.lock:
            if method == "banchatmember" and (int(body["chat_id"]), int(body["user_id"])) in self.fail_ban_once:
                self.fail_ban_once.remove((int(body["chat_id"]), int(body["user_id"])))
                self.calls.append(("failedbanchatmember", body))
                return ApiError(500, "Mock temporary ban failure", {})
            if method == "sendmessage" and self.blocked_fragment and self.blocked_fragment in body["text"]:
                self.calls.append(("failedsendmessage", body))
                return None
            self.calls.append((method, body))
            if method == "getme":
                return user(BOT)
            if method == "getchatadministrators":
                return [self.member(int(body["chat_id"]), OWNER)]
            if method == "getchatmember":
                location = int(body["chat_id"]), int(body["user_id"])
                body["_time"] = time.monotonic()
                if location in self.rate_limit_once:
                    self.rate_limit_once.remove(location)
                    return ApiError(429, "Too Many Requests", {"retry_after": 1})
                return self.member(*location)
            if method == "getchat":
                identifier = int(body["chat_id"])
                return {**chat(identifier), **({"bio": self.bios[identifier]} if identifier in self.bios else {})}
            if method == "createchatinvitelink":
                return {"invite_link": "https://t.me/+raidSmoke", "creator": user(BOT), "creates_join_request": True,
                        "is_primary": False, "is_revoked": False}
            if method == "sendmessage":
                body["_mock_message_id"] = next(self.ids)
                return message(body["_mock_message_id"], int(body["chat_id"]), BOT, text=body["text"])
            if method in ("banchatmember", "restrictchatmember", "unbanchatmember"):
                key = int(body["chat_id"]), int(body["user_id"])
                released = method == "unbanchatmember" or (
                    method == "restrictchatmember" and body["permissions"].get("can_send_messages"))
                if released:
                    self.sanctions.pop(key, None)
                    if method == "unbanchatmember" and body.get("only_if_banned") is False:
                        self.member_status[key] = "left"
                else:
                    self.sanctions[key] = ("kicked" if method == "banchatmember" else "restricted",
                                           int(body.get("until_date") or 0))
                return True
            if method == "getupdates":
                offset = int(body.get("offset") or 0)
                while not self.updates.empty():
                    update = self.updates.get_nowait()
                    self.polling[update["update_id"]] = update
                self.polling = {identifier: update for identifier, update in self.polling.items() if identifier >= offset}
                return list(self.polling.values())
            return True

    def member(self, group, identifier):
        result = {"user": user(identifier) | self.profiles.get(identifier, {}),
                  "status": self.member_status.get((group, identifier), "member")}
        if identifier == OWNER:
            result.update(status="creator", is_anonymous=False)
        elif identifier == BOT:
            result.update(status="administrator", can_delete_messages=True, can_post_messages=True,
                          can_restrict_members=True, is_anonymous=False)
        elif (group, identifier) in self.sanctions:
            result["status"], result["until_date"] = self.sanctions[group, identifier]
        elif result["status"] == "administrator":
            result.update(can_restrict_members=True, can_delete_messages=True, can_invite_users=True, is_anonymous=False)
        return result

    def matches(self, method, after=0, **fields):
        with self.lock:
            return [body for name, body in self.calls[after:] if name == method
                    and all(str(body.get(key)) == str(value) for key, value in fields.items())]

    def sent(self, fragment, where=CHANNEL, after=0):
        return next((body for body in self.matches("sendmessage", after, chat_id=where)
                     if fragment in body["text"]), None)

    def handler(self):
        telegram = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def do_POST(self):
                self.respond()

            def do_GET(self):
                self.respond()

            def respond(self):
                uri = urlsplit(self.path)
                method = uri.path.rsplit("/", 1)[-1].lower()
                length = int(self.headers.get("Content-Length", "0"))
                raw = self.rfile.read(length).decode()
                body = json.loads(raw) if raw.startswith("{") else {
                    key: values[-1] for key, values in parse_qs(raw or uri.query).items()}
                if method == "getupdates":
                    time.sleep(0.1)
                if uri.path == "/cas/check":
                    with telegram.lock:
                        telegram.calls.append(("cas", body))
                        status = telegram.cas.get(int(body["user_id"]), 404)
                    payload = {"ok": True, "result": {"offenses": 1}} if status == 200 else {
                        "ok": False, "error_code": status, "description": "Mock CAS reply"}
                    self.send_json(status, payload)
                    return
                result = telegram.result(method, body)
                if isinstance(result, ApiError):
                    self.send_json(result.code, {"ok": False, "error_code": result.code, "description": result.description,
                                                 "parameters": result.parameters})
                elif result is None:
                    self.send_json(400, {"ok": False, "error_code": 400, "description": "Mock send unavailable"})
                else:
                    self.send_json(200, {"ok": True, "result": result})

            def send_json(self, status, payload):
                response = json.dumps(payload).encode()
                try:
                    self.send_response(status)
                    self.send_header("Content-Type", "application/json")
                    self.send_header("Content-Length", str(len(response)))
                    self.end_headers()
                    self.wfile.write(response)
                except (BrokenPipeError, ConnectionAbortedError, ConnectionResetError):
                    pass

        return Handler


class ApiError:
    def __init__(self, code, description, parameters):
        self.code = code
        self.description = description
        self.parameters = parameters


class Acceptance:
    def __init__(self, args, mode):
        self.args, self.mode = args, mode
        nonce = time.time_ns() // 1000 % 80_000_000
        self.group = -(1_000_000_000_000 + nonce * 100 + (1 if mode == "webhook" else 3))
        self.decoy = self.group - 20
        self.gate_group = self.group - 10
        self.zombie_group = self.group - 30
        self.schema = f"reze_smoke_{mode.lower()}_{time.time_ns()}"
        self.telegram = Telegram()
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), self.telegram.handler())
        self.port = args.webhook_port if mode == "webhook" else args.webhook_port + 1
        self.ids = count(100)

    def mysql_command(self, database=True):
        command = [self.args.mysql, "--protocol=TCP", "-h", "127.0.0.1", "-P", str(self.args.mysql_port),
                   "-u", "root", "--default-character-set=utf8mb4", "-BN"]
        if database:
            command.append(self.schema)
        return command

    def mysql(self, query, database=True, check=True):
        result = subprocess.run(self.mysql_command(database), input=query, encoding="utf-8", capture_output=True)
        if check and result.returncode:
            raise RuntimeError(result.stderr.strip())
        return result

    def sql(self, query, database=True):
        return self.mysql(query, database).stdout.strip()

    def ready(self):
        tables = self.sql("SHOW TABLES LIKE 'governance_feed'")
        return tables == "governance_feed" and self.telegram.matches("setmycommands") and (
            self.telegram.matches("setwebhook") if self.mode == "webhook" else self.telegram.matches("getupdates"))

    def update(self, field, content):
        update = {"update_id": next(self.ids), field: content}
        if self.mode == "longPolling":
            self.telegram.updates.put(update)
            return
        request = Request(f"http://127.0.0.1:{self.port}/rezeguardbot", data=json.dumps(update).encode(),
                          headers={"Content-Type": "application/json", "X-Telegram-Bot-Api-Secret-Token": SECRET})
        with urlopen(request, timeout=5) as result:
            assert result.status == 200

    def say(self, identifier, author, text, target=None, edited=False, where=None):
        where = self.group if where is None else where
        fields = {"text": text}
        if target is not None:
            fields["reply_to_message"] = message(9000 + identifier, where, target, text="reported message")
        self.update("edited_message" if edited else "message", message(identifier, where, author, **fields))

    def command(self, identifier, text, target=None, where=None):
        where = self.group if where is None else where
        start = len(self.telegram.calls)
        self.say(identifier, OWNER, text, target, where=where)
        return wait_for(lambda: next((body for body in self.telegram.matches("sendmessage", start, chat_id=where)
                                      if body.get("reply_to_message_id") == identifier), None), text)

    def click(self, name, data, actor=OWNER, where=CHANNEL, message_id=5001):
        self.update("callback_query", {"id": name, "from": user(actor), "data": data,
                                       "chat_instance": "local", "message": message(message_id, where, BOT, text="button")})
        return wait_for(lambda: self.telegram.matches("answercallbackquery", callback_query_id=name), name)[0]["text"]

    @staticmethod
    def buttons(body):
        return {button["text"]: button for row in body["reply_markup"]["inline_keyboard"] for button in row}

    def prepare(self):
        assert self.sql("SELECT VERSION()", False).startswith("8.")
        self.sql(f"CREATE DATABASE {self.schema} CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci", False)
        self.sql((ROOT / "config" / "bot.sql").read_text(encoding="utf-8"))
        self.sql(f"INSERT INTO groupinfo(groupId,groupName,reportFlag,clearInfoFlag,antiRaidFlag) VALUES"
                 f"('{self.group}','Acceptance','open','open','open'),('{self.decoy}','Decoy','open','close','close');"
                 f"INSERT INTO auditlog(groupId,action) VALUES('{self.group}','BEFORE_BINDING')")
        self.sql("CREATE TABLE governance_feed (group_id BIGINT PRIMARY KEY, channel_id BIGINT NOT NULL,"
                 " cursor_id BIGINT NOT NULL) ENGINE=InnoDB;"
                 f"INSERT INTO auditlog(groupId,action) VALUES('{self.decoy}','MIGRATION_DELIVERED');"
                 f"INSERT INTO governance_feed VALUES({self.decoy},{CHANNEL},LAST_INSERT_ID());"
                 f"INSERT INTO auditlog(groupId,action) VALUES('{self.decoy}','MIGRATION_PENDING')")
        if self.args.p2:
            self.sql("INSERT INTO groupinfo(groupId,groupName,intoGroupUserNameCheckFlag,keyWords) VALUES"
                     f"('{self.gate_group}','Entry','open','p2 | ^BannedNick$===Name rejected&&intoGroupBan=20'),"
                     f"('{self.zombie_group}','Known members','close',NULL);"
                     "INSERT INTO globalban(userId, reason) VALUES('402','fixture')")
        assert self.sql("SELECT @@collation_connection") == "utf8mb4_0900_ai_ci"
        assert self.sql("SELECT collation_name FROM information_schema.columns WHERE table_schema=DATABASE()"
                        " AND table_name='auditlog' AND column_name='groupId'") == "utf8mb4_general_ci"
        conflict = self.mysql("CREATE TEMPORARY TABLE old_policy(group_id BIGINT NOT NULL);"
                              f"INSERT INTO old_policy VALUES({self.group});"
                              "SELECT audit.rid FROM old_policy policy JOIN auditlog audit"
                              " ON audit.groupId=CAST(policy.group_id AS CHAR)", check=False)
        assert conflict.returncode != 0 and "ERROR 1267" in conflict.stderr

    def run(self):
        self.prepare()
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.args.logs.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(prefix="rezeguard-smoke-", dir=self.args.logs) as temp:
            work = Path(temp)
            (work / "config.json").write_text(json.dumps(
                {"botConfig": {"mode": self.mode, "name": "RezeSmokeBot", "token": "999:smoke-token",
                               "path": f"https://mock.invalid:{self.port}/rezeguardbot", "secretToken": SECRET},
                 "groupLimit": {"status": "close", "whiteList": []}}), encoding="utf-8")
            logfile = self.args.logs / f"{self.mode}.log"
            with logfile.open("wb") as log, subprocess.Popen(
                    [self.args.java, "-Xmx256m", "-Dfile.encoding=UTF-8",
                     f"-Dreze.telegram.local-api=http://127.0.0.1:{self.server.server_port}/bot",
                     f"-Dreze.cas.local-api=http://127.0.0.1:{self.server.server_port}/cas/check",
                     "-jar", str(self.args.jar), f"--server.port={self.port}", "--server.address=127.0.0.1",
                     "--logging.level.root=INFO",
                     f"--spring.datasource.url=jdbc:mysql://127.0.0.1:{self.args.mysql_port}/{self.schema}"
                     "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC",
                     "--spring.datasource.username=root", "--spring.datasource.password=",
                     "--spring.redis.host=127.0.0.1", f"--spring.redis.port={self.args.redis_port}",
                     f"--spring.redis.database={6 if self.mode == 'webhook' else 7}"],
                    cwd=work, stdout=log, stderr=subprocess.STDOUT) as bot:
                try:
                    def ready():
                        if bot.poll() is not None:
                            raise AssertionError(f"JAR exited with {bot.returncode} during startup, see {logfile}")
                        return self.ready()
                    wait_for(ready, f"{self.mode} JAR startup, see {logfile}", 120)
                    self.verify()
                    if self.args.p2:
                        self.verify_p2()
                    print(f"PASS {self.mode}: {'P0, P1 and P2' if self.args.p2 else 'P0 and P1'} packaged acceptance", flush=True)
                finally:
                    bot.terminate()
                    bot.wait(timeout=15)
                    self.server.shutdown()

    def verify(self):
        assert self.sql("SELECT DISTINCT variable_value FROM performance_schema.variables_by_thread v"
                        " JOIN performance_schema.threads t ON v.thread_id=t.thread_id"
                        " WHERE variable_name='collation_connection' AND processlist_db=DATABASE()"
                        " AND processlist_id<>CONNECTION_ID()") == "utf8mb4_0900_ai_ci"
        if self.mode == "webhook":
            bad = Request(f"http://127.0.0.1:{self.port}/rezeguardbot", data=b'{"update_id":1}',
                          headers={"Content-Type": "application/json"})
            try:
                urlopen(bad, timeout=5)
            except HTTPError as error:
                assert error.code == 403
            else:
                raise AssertionError("Webhook accepted a missing secret")

        wait_for(lambda: self.telegram.sent("MIGRATION_PENDING"), "previously queued audit migrated")
        assert not self.telegram.sent("MIGRATION_DELIVERED"), "migration must not replay the old cursor"
        assert "已设置日志频道" in self.command(10, f"/governance channel {CHANNEL}")["text"]
        original = self.sql(f"SELECT cursor_id FROM governance_feed WHERE group_id={self.group}")
        self.enqueue_audits("CURSOR_A", "CURSOR_B")
        self.sql(f"INSERT INTO auditlog(groupId,action) VALUES ('{self.gate_group}','DECOY')")
        wait_for(lambda: self.telegram.sent("CURSOR_B"), "feed did not deliver 2 new entries")
        assert self.telegram.sent("CURSOR_A")
        assert int(self.sql(f"SELECT cursor_id FROM governance_feed WHERE group_id={self.group}")) > int(original)
        assert not self.telegram.sent("BEFORE_BINDING") and not self.telegram.sent("DECOY")
        with self.telegram.lock:
            self.telegram.blocked_fragment = "CURSOR_RETRY"
        self.enqueue_audits("CURSOR_RETRY", "AFTER_RETRY")
        wait_for(lambda: self.telegram.matches("failedsendmessage"), "expected temporary audit delivery failure")
        assert not self.telegram.sent("AFTER_RETRY")
        retry_id = int(self.sql("SELECT rid FROM auditlog WHERE action='CURSOR_RETRY'"))
        assert int(self.sql(f"SELECT cursor_id FROM governance_feed WHERE group_id={self.group}")) < retry_id
        with self.telegram.lock:
            self.telegram.blocked_fragment = None
        wait_for(lambda: self.telegram.sent("AFTER_RETRY"), "cursor did not resume after delivery recovered")
        assert self.telegram.sent("CURSOR_RETRY")
        self.verify_late_audit_commit()
        self.verify_report_retry()

        assert "已封禁" in self.command(11, "/tempban 60s", 201)["text"]
        assert "已封禁" in self.command(12, "/tempban 60s", 202)["text"]
        assert self.telegram.sanctions[self.group, 201][1] >= int(time.time()) + 50
        assert self.sql(f"SELECT COUNT(*) FROM managed_sanction WHERE group_id={self.group} AND user_id IN (201,202)") == "2"
        with self.telegram.lock:
            self.telegram.sanctions[self.group, 202] = ("kicked", 0)

        assert "已禁言" in self.command(13, "/mute 10m", 203)["text"]
        alert = wait_for(lambda: next((body for body in self.telegram.matches("sendmessage", chat_id=CHANNEL)
                         if "ADMIN_MUTE" in body["text"] and "203" in body["text"]), None), "missing audit mute")
        undo = self.buttons(alert)["↩️ 撤销处罚"]["callback_data"]
        assert "权限" in self.click("forbidden", undo, 204)
        assert "已撤销" in self.click("undo", undo)
        assert "已撤销或被更新" in self.click("undo-repeat", undo)

        for identifier, command, target, button, status in [(14, "@admin", 210, "删消息", "deleted"),
                (15, "/report review", 211, "禁言 1h", "muted"), (16, "/report", 212, "封禁", "banned"),
                (17, "@admin review", 213, "忽略", "dismissed")]:
            after = len(self.telegram.calls)
            self.say(identifier, 240 + identifier, command, target)
            notification = wait_for(lambda: self.telegram.sent(f"原消息 ID {9000 + identifier}", after=after), command)
            actions = self.buttons(notification)
            assert {"删消息", "禁言 1h", "封禁", "忽略", "查看原消息"} <= actions.keys()
            self.click(f"report-{identifier}", actions[button]["callback_data"])
            assert self.sql(f"SELECT state FROM moderator_report WHERE group_id={self.group}"
                            f" AND message_id={9000 + identifier}") == status
            if status == "deleted":
                assert self.telegram.matches("deletemessage", message_id=9000 + identifier)

        assert "已保存" in self.command(18, "/governance domains example.org,t.me")["text"]
        assert "已保存" in self.command(19, "/governance links on")["text"]
        self.say(20, 220, "https://www.example.org/news")
        self.say(21, 221, "https://example.org.invalid/ad")
        self.say(22, 222, "https://t.me/+foreignSmoke")
        self.say(23, 223, "https://t.me/+ownSmoke")
        wait_for(lambda: self.telegram.matches("deletemessage", message_id=21)
                 and self.telegram.matches("deletemessage", message_id=22), "unfamiliar links not deleted")
        assert "已保存" in self.command(24, "/governance links off")["text"]
        assert "已保存" in self.command(25, "/governance matrix on")["text"]
        assert "已保存" in self.command(40, "/governance matrixraid on")["text"]
        for identifier, author in [(26, 225), (27, 225), (28, 226)]:
            self.say(identifier, author, "Same advertisement https://ads.invalid/join")
            time.sleep(.3)
        assert not self.telegram.matches("banchatmember", user_id=225)
        self.say(29, 227, "Same advertisement https://ads.invalid/join")
        wait_for(lambda: all(self.telegram.matches("banchatmember", user_id=user_id) for user_id in (225, 226, 227)),
                 "matrix did not detect 3 different accounts")
        for identifier in (26, 27, 28, 29):
            wait_for(lambda: self.telegram.matches("deletemessage", message_id=identifier),
                     f"matrix delete missing for message {identifier}")
        wait_for(lambda: self.telegram.matches("createchatinvitelink", chat_id=self.group),
                 "optional matrix Anti-Raid did not start")

        self.say(30, 228, "Это рекламное сообщение проверяет правило")
        assert "已保存" in self.command(31, "/governance scripts on")["text"]
        self.say(32, 229, "هذا إعلان لاختبار سياسة المجموعة")
        wait_for(lambda: self.telegram.matches("deletemessage", message_id=32), "non-target script was not blocked")
        assert not self.telegram.matches("deletemessage", message_id=20)
        assert not self.telegram.matches("deletemessage", message_id=23)
        assert not self.telegram.matches("deletemessage", message_id=30)

        self.sql(f"INSERT INTO group_p0_controls(group_id,file_mode) VALUES({self.decoy},'delete')")
        self.update("message", message(33, self.decoy, 235, document={
            "file_id": "f", "file_unique_id": "u", "file_name": "payload.exe", "file_size": 1}))
        wait_for(lambda: self.telegram.matches("deletemessage", message_id=33), "P0 unsafe attachment")
        assert "已解除" in self.command(34, "/unban", 212)["text"]
        assert self.telegram.matches("unbanchatmember", user_id=212)
        self.say(35, 236, "هذا إعلان محرر لاختبار سياسة المجموعة", edited=True)
        wait_for(lambda: self.telegram.matches("deletemessage", message_id=35), "edited message moderation")
        pack = {"file_id": "s", "file_unique_id": "s0", "width": 10, "height": 10, "is_animated": False,
                "is_video": False, "type": "regular", "set_name": "AcceptancePack"}
        self.update("message", message(36, self.group, OWNER, text="/bansticker",
                    reply_to_message=message(9036, self.group, 236, sticker=pack)))
        wait_for(lambda: self.sql(f"SELECT COUNT(*) FROM group_blocked_sticker_sets WHERE group_id={self.group}") == "1",
                 "P0 sticker pack command")
        self.update("message", message(37, self.group, 236, sticker=pack))
        wait_for(lambda: self.telegram.matches("deletemessage", message_id=37), "P0 sticker pack deletion")
        self.update("message", message(38, self.group, 236, new_chat_title="Acceptance renamed"))
        wait_for(lambda: self.telegram.matches("deletemessage", message_id=38), "P0 service message cleanup")
        self.command(39, "/info 212")
        wait_for(lambda: self.telegram.sent("成员违规画像", where=OWNER), "P0 private member profile")
        self.sql(f"INSERT INTO group_antiad_policy(group_id,enabled,punish_action) VALUES({self.group},TRUE,'mute')")
        self.update("edited_message", message(41, self.group, 237, text="Edited",
                    entities=[{"type": "text_link", "offset": 0, "length": 6, "url": "https://ads.invalid/edit"}]))
        wait_for(lambda: self.telegram.matches("deletemessage", message_id=41), "P0 edited hidden ad")
        ad_audit = wait_for(lambda: self.telegram.sent("ANTIAD_MUTE"), "ad penalty did not reach audit channel")
        assert "已撤销" in self.click("undo-ad", self.buttons(ad_audit)["↩️ 撤销处罚"]["callback_data"])

        wait_for(lambda: self.telegram.matches("unbanchatmember", user_id=201), "tempban was not automatically released", 75)
        wait_for(lambda: self.sql(f"SELECT COUNT(*) FROM managed_sanction WHERE group_id={self.group}"
                                  " AND user_id=202") == "0", "expired row with subsequent permanent ban", 15)
        assert not self.telegram.matches("unbanchatmember", user_id=202)
        assert self.telegram.sanctions[self.group, 202] == ("kicked", 0)
        assert len([body for body in self.telegram.matches("sendmessage", chat_id=CHANNEL)
                    if "CURSOR_A" in body["text"]]) == 1

    def join_request(self, identifier, first=None):
        applicant = user(identifier)
        if first:
            applicant["first_name"] = first
            applicant["last_name"] = "Test"
        self.update("chat_join_request", {"chat": chat(self.gate_group), "from": applicant,
                    "user_chat_id": 10000 + identifier, "date": int(time.time()),
                    "invite_link": {"invite_link": "https://t.me/+screening", "creator": user(OWNER),
                                    "creates_join_request": True, "is_primary": False, "is_revoked": False}})

    def member_update(self, where, actor, target, previous, after):
        self.update("chat_member", {"chat": chat(where), "from": user(actor), "date": int(time.time()),
                    "old_chat_member": {"status": previous, "user": user(target), "until_date": 0},
                    "new_chat_member": {"status": after, "user": user(target), "until_date": 0}})

    def verify_p2(self):
        self.verify_gate()
        self.verify_resources()
        self.verify_admin_alert()
        self.verify_bio()
        self.verify_deleted_cleanup()
        print(f"PASS {self.mode}: entry gate, Bio, welcome/rules, notes, admin alerts, deleted-account cleanup", flush=True)

    def audit_queue_insert(self):
        return ("INSERT INTO governance_audit_delivery(audit_id,group_id,channel_id)"
                f" SELECT LAST_INSERT_ID(),group_id,channel_id FROM governance_feed WHERE group_id={self.group};")

    def enqueue_audits(self, *actions):
        rows = "".join(f"INSERT INTO auditlog(groupId,action) VALUES('{self.group}','{action}');"
                       + self.audit_queue_insert() for action in actions)
        self.sql("START TRANSACTION;" + rows + "COMMIT;")

    def verify_late_audit_commit(self):
        command = self.mysql_command() + ["--unbuffered"]
        with subprocess.Popen(command, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                              text=True, encoding="utf-8") as earlier:
            try:
                earlier.stdin.write("START TRANSACTION;\n"
                                    f"INSERT INTO auditlog(groupId,action) VALUES('{self.group}','LATE_COMMIT');\n"
                                    "SELECT LAST_INSERT_ID();\n")
                earlier.stdin.flush()
                lower_id = int(earlier.stdout.readline())
                self.enqueue_audits("EARLY_COMMIT")
                wait_for(lambda: self.telegram.sent("EARLY_COMMIT"), "higher audit ID delivered first")
                wait_for(lambda: int(self.sql(f"SELECT cursor_id FROM governance_feed WHERE group_id={self.group}")) > lower_id,
                         "higher audit delivery confirmed before the lower ID committed")
                assert not self.telegram.sent("LATE_COMMIT")
                earlier.stdin.write(self.audit_queue_insert() + "\nCOMMIT;\n")
                earlier.stdin.close()
                assert earlier.wait(timeout=8) == 0
            finally:
                if earlier.poll() is None:
                    earlier.kill()
        wait_for(lambda: self.telegram.sent("LATE_COMMIT"), "lower audit ID delivered after late commit")
        wait_for(lambda: self.sql(f"SELECT COUNT(*) FROM governance_audit_delivery WHERE audit_id={lower_id}") == "0",
                 "lower audit delivery confirmed")

    def verify_report_retry(self):
        with self.telegram.lock:
            self.telegram.blocked_fragment = "原消息 ID 9088"
        target = message(9088, self.group, 620, text="try again")
        self.update("message", message(88, self.group, 621, text="/report", reply_to_message=target))
        wait_for(lambda: len([body for body in self.telegram.matches("failedsendmessage")
                              if "9088" in body["text"]]) >= 2, "initial channel and owner sends failed")
        with self.telegram.lock:
            self.telegram.blocked_fragment = None
        notification = wait_for(lambda: self.telegram.sent("原消息 ID 9088"), "actionable report automatically retried")
        assert "删消息" in self.buttons(notification)
        wait_for(lambda: self.sql(f"SELECT n.state FROM moderator_report_notice n JOIN moderator_report r ON r.id=n.report_id"
                                  f" WHERE r.group_id={self.group} AND r.message_id=9088") == "sent", "report marked sent")
        assert self.sql(f"SELECT COUNT(*) FROM moderator_report_vote v JOIN moderator_report r ON r.id=v.report_id"
                        f" WHERE r.group_id={self.group} AND r.message_id=9088") == "1"
        assert "驳回" in self.click("retried-notice", self.buttons(notification)["忽略"]["callback_data"])

    def verify_gate(self):
        group = self.gate_group
        assert "已保存" in self.command(401, "/community entry on", where=group)["text"]
        with self.telegram.lock:
            self.telegram.cas.update({403: 200, 405: 503})
        for identifier, name in [(401, None), (402, None), (403, None), (404, "BannedNick"),
                                 (405, None), (406, None)]:
            self.join_request(identifier, name)
        prompt = wait_for(lambda: self.telegram.sent("入群验证", where=10401), "private entry challenge")
        choices = self.buttons(prompt)
        a, b = self.sql(f"SELECT a,b FROM join_request_gate WHERE group_id={group} AND user_id=401").split()
        correct = choices[str(int(a) + int(b))]["callback_data"]
        assert not self.telegram.matches("approvechatjoinrequest", user_id=401)
        assert "与你无关" in self.click("entry-spoof", correct, actor=410, where=10401)
        assert "通过" in self.click("entry-verified", correct, actor=401, where=10401)
        wait_for(lambda: self.telegram.matches("approvechatjoinrequest", user_id=401), "verified applicant is approved")
        assert "与你无关" in self.click("entry-replay", correct, actor=401, where=10401)

        prompt = wait_for(lambda: self.telegram.sent("入群验证", where=10406), "second private challenge")
        a, b = self.sql(f"SELECT a,b FROM join_request_gate WHERE group_id={group} AND user_id=406").split()
        wrong = next(button["callback_data"] for label, button in self.buttons(prompt).items() if int(label) != int(a) + int(b))
        assert "拒绝" in self.click("entry-wrong", wrong, actor=406, where=10406)
        wait_for(lambda: self.telegram.matches("cas", user_id=405), "CAS unavailable fixture must be queried")
        assert not self.telegram.sent("入群验证", where=10405) and not self.telegram.matches("approvechatjoinrequest", user_id=405)
        self.sql(f"UPDATE join_request_gate SET expires_at=UNIX_TIMESTAMP()-1,next_at=0 WHERE group_id={group} AND user_id=405")
        for identifier in (402, 403, 404, 405, 406):
            wait_for(lambda: self.telegram.matches("declinechatjoinrequest", user_id=identifier),
                     f"expected decline for applicant {identifier}")
        assert self.sql(f"SELECT COUNT(*) FROM join_request_inbox WHERE group_id={group} AND state='declined'") == "5"
        assert self.sql(f"SELECT COUNT(*) FROM join_request_inbox WHERE group_id={group} AND state='approved'") == "1"

    def verify_resources(self):
        group = self.gate_group
        assert "已更新群规" in self.command(410, "/rules set 请勿刷屏或发布广告", where=group)["text"]
        self.say(411, 410, "/rules", where=group)
        rules = wait_for(lambda: self.telegram.sent("请勿刷屏或发布广告", where=group), "public rules")
        assert self.buttons(rules)["私聊查看群规"]["url"].endswith(f"p2rules_{group}")
        self.say(412, 410, f"/start p2rules_{group}", where=410)
        wait_for(lambda: self.telegram.sent("请勿刷屏或发布广告", where=410), "private rules via deep link")
        with self.telegram.lock:
            self.telegram.member_status[(group, 411)] = "left"
        self.say(413, 411, f"/rules {group}", where=411)
        wait_for(lambda: self.telegram.sent("只有当前群成员", where=411), "nonmember cannot read private rules")

        assert "已保存资料" in self.command(414, "/notes set 下载 5 https://example.org/reze 程序下载", where=group)["text"]
        self.say(415, 410, "#下载", where=group)
        card = wait_for(lambda: self.telegram.sent("程序下载", where=group), "notes hashtag card")
        assert self.buttons(card)["打开资料"]["url"] == "https://example.org/reze"
        self.say(416, 410, "/notes 下载", where=self.decoy)
        wait_for(lambda: self.telegram.sent("找不到资料", where=self.decoy), "note isolated by group")
        assert "已保存欢迎语" in self.command(417, "/community welcome 5 欢迎 {user} 到 {group}", where=group)["text"]
        self.member_update(group, 420, 420, "left", "member")
        first = wait_for(lambda: self.telegram.sent("欢迎 U420", where=group), "first welcome")
        self.member_update(group, 421, 421, "left", "member")
        second = wait_for(lambda: self.telegram.sent("欢迎 U421", where=group), "second welcome")
        wait_for(lambda: self.telegram.matches("deletemessage", message_id=first["_mock_message_id"]), "replaced welcome deleted", 4)
        wait_for(lambda: self.telegram.matches("deletemessage", message_id=second["_mock_message_id"]), "new welcome self-destructs", 12)
        wait_for(lambda: self.telegram.matches("deletemessage", message_id=card["_mock_message_id"]), "note self-destructs", 8)

    def verify_admin_alert(self):
        group = self.gate_group
        for identifier in range(430, 434):
            self.member_update(group, OWNER, identifier, "member", "kicked" if identifier % 2 == 0 else "left")
        self.member_update(group, OWNER, 430, "member", "kicked")
        self.member_update(group, 434, 434, "member", "left")
        wait_for(lambda: self.sql(f"SELECT COUNT(*) FROM admin_removal_event WHERE group_id={group}") == "4",
                 "four distinct native targets recorded")
        assert not self.telegram.sent("管理员异常批量处置", where=OWNER)
        assert "已踢出" in self.command(435, "/kick 435", where=group)["text"]
        warning = wait_for(lambda: self.telegram.sent("管理员异常批量处置", where=OWNER), "group owner alert on the fifth target")
        assert f"群 {group}" in warning["text"] and "5 名成员" in warning["text"]
        self.member_update(group, OWNER, 436, "member", "kicked")
        assert self.sql(f"SELECT COUNT(*) FROM admin_removal_alert WHERE group_id={group}") == "1"

    def verify_bio(self):
        group = self.gate_group
        with self.telegram.lock:
            self.telegram.bios.update({450: "个人介绍", 451: "带你赚U", 452: "带你赚U"})
            self.telegram.fail_ban_once.add((group, 451))
        assert "已保存" in self.command(450, "/community bio on", where=group)["text"]
        self.say(451, 450, "日常话题", where=group)
        wait_for(lambda: self.telegram.matches("getchat", chat_id=450), "clean Bio sampled")
        time.sleep(2.1)
        self.say(452, 450, "继续上次的话题", where=group)
        self.sql(f"INSERT INTO group_trusted_users(group_id,user_id,added_by,created_at) VALUES({group},452,{OWNER},0)")
        self.say(453, 452, "受信任成员的发言", where=group)
        self.say(454, 451, "普通消息，但资料有广告", where=group)
        wait_for(lambda: self.telegram.matches("failedbanchatmember", user_id=451), "first Bio ban was rejected")
        assert self.telegram.matches("deletemessage", message_id=454)
        for identifier in (455, 456, 457):
            if self.telegram.matches("banchatmember", user_id=451):
                break
            time.sleep(0.4)
            self.say(identifier, 451, "继续发言，等待重试封禁", where=group)
        wait_for(lambda: self.telegram.matches("banchatmember", user_id=451), "cached positive Bio retried despite previous failure")
        assert len(self.telegram.matches("getchat", chat_id=451)) == 1
        assert not self.telegram.matches("getchat", chat_id=452)
        assert len(self.telegram.matches("getchat", chat_id=450)) == 1
        assert self.sql(f"SELECT COUNT(*) FROM auditlog WHERE groupId='{group}' AND action='BIO_AD_BAN'") == "1"

    def verify_deleted_cleanup(self):
        group = self.zombie_group
        self.sql(f"INSERT INTO group_observed_member(group_id,user_id) VALUES({group},803),({group},804),({group},805);"
                 f"INSERT INTO botrecord(groupId,userId,joinTimestamp)"
                 f" VALUES('{group}','801',UNIX_TIMESTAMP()),('{group}','802',UNIX_TIMESTAMP());"
                 f"INSERT INTO group_trusted_users(group_id,user_id,added_by,created_at) VALUES({group},805,{OWNER},0)")
        with self.telegram.lock:
            self.telegram.profiles.update({identifier: {"first_name": "Deleted Account"} for identifier in range(801, 806)})
            self.telegram.profiles[803]["username"] = "not_deleted"
            self.telegram.member_status[(group, 804)] = "administrator"
            self.telegram.rate_limit_once.add((group, 801))
        self.say(460, OWNER, "/zombies", where=group)
        preview = wait_for(lambda: self.telegram.sent("符合 Deleted Account", where=OWNER), "private deleted-account preview")
        assert "801, 802" in preview["text"] and all(str(identifier) not in preview["text"] for identifier in (803, 804, 805))
        assert not self.telegram.sent("符合 Deleted Account", where=group) and preview.get("reply_markup") is None
        assert not self.telegram.matches("unbanchatmember", chat_id=group)
        requests = self.telegram.matches("getchatmember", chat_id=group, user_id=801)
        assert len(requests) >= 2 and requests[1]["_time"] - requests[0]["_time"] >= 0.9
        with self.telegram.lock:
            self.telegram.sanctions[group, 801] = ("kicked", 0)
        assert "已停用" in self.click("zombies-old-button", "p2z:legacy", where=group)
        assert not self.telegram.matches("unbanchatmember", chat_id=group)
        assert self.telegram.sanctions[group, 801] == ("kicked", 0) and not self.telegram.matches("banchatmember", chat_id=group)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java", default="java")
    parser.add_argument("--mysql", default="mysql")
    parser.add_argument("--mysql-port", type=int, default=13389)
    parser.add_argument("--redis-port", type=int, default=16389)
    parser.add_argument("--webhook-port", type=int, default=18089)
    version = ET.parse(ROOT / "pom.xml").getroot().findtext("{http://maven.apache.org/POM/4.0.0}version")
    parser.add_argument("--jar", type=Path, default=ROOT / "target" / f"reze-guard-bot-{version}.jar")
    parser.add_argument("--mode", choices=("webhook", "longPolling"), required=True)
    parser.add_argument("--logs", type=Path, required=True)
    parser.add_argument("--p2", action="store_true", help="append all six Batch 3 P2 workflows")
    args = parser.parse_args()
    args.jar, args.logs = args.jar.resolve(), args.logs.resolve()
    Acceptance(args, args.mode).run()


if __name__ == "__main__":
    main()
