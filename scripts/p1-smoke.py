"""Run the packaged bot against disposable MySQL 8 and Redis instances and a local Bot API."""

import argparse
import json
import queue
import subprocess
import tempfile
import threading
import time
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
        self.blocked_fragment = None
        self.lock = threading.Lock()
        self.ids = count(5000)

    def result(self, method, body):
        with self.lock:
            if method == "sendmessage" and self.blocked_fragment and self.blocked_fragment in body["text"]:
                self.calls.append(("failedsendmessage", body))
                return None
            self.calls.append((method, body))
            if method == "getme":
                return user(BOT)
            if method == "getchatadministrators":
                return [self.member(int(body["chat_id"]), OWNER)]
            if method == "getchatmember":
                return self.member(int(body["chat_id"]), int(body["user_id"]))
            if method == "getchat":
                return chat(int(body["chat_id"]))
            if method == "createchatinvitelink":
                return {"invite_link": "https://t.me/+raidSmoke", "creator": user(BOT), "creates_join_request": True,
                        "is_primary": False, "is_revoked": False}
            if method == "sendmessage":
                return message(next(self.ids), int(body["chat_id"]), BOT, text=body["text"])
            if method in ("banchatmember", "restrictchatmember", "unbanchatmember"):
                key = int(body["chat_id"]), int(body["user_id"])
                released = method == "unbanchatmember" or (
                    method == "restrictchatmember" and body["permissions"].get("can_send_messages"))
                if released:
                    self.sanctions.pop(key, None)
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
        result = {"user": user(identifier), "status": "member"}
        if identifier == OWNER:
            result.update(status="creator", is_anonymous=False)
        elif identifier == BOT:
            result.update(status="administrator", can_delete_messages=True, can_post_messages=True,
                          can_restrict_members=True, is_anonymous=False)
        elif (group, identifier) in self.sanctions:
            result["status"], result["until_date"] = self.sanctions[group, identifier]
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
                result = telegram.result(method, body)
                if result is None:
                    response = json.dumps({"ok": False, "error_code": 400, "description": "Mock send unavailable"}).encode()
                    self.send_response(400)
                else:
                    response = json.dumps({"ok": True, "result": result}).encode()
                    self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(response)))
                self.end_headers()
                try:
                    self.wfile.write(response)
                except (BrokenPipeError, ConnectionAbortedError, ConnectionResetError):
                    pass

        return Handler


class Acceptance:
    def __init__(self, args, mode):
        self.args, self.mode = args, mode
        self.group = -1008800123001 if mode == "webhook" else -1008800123003
        self.decoy = self.group - 20
        self.schema = f"reze_smoke_{mode.lower()}_{time.time_ns()}"
        self.telegram = Telegram()
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), self.telegram.handler())
        self.port = args.webhook_port if mode == "webhook" else args.webhook_port + 1
        self.ids = count(100)

    def mysql(self, query, database=True, check=True):
        command = [self.args.mysql, "--protocol=TCP", "-h", "127.0.0.1", "-P", str(self.args.mysql_port),
                   "-u", "root", "--default-character-set=utf8mb4", "-BN"]
        if database:
            command.append(self.schema)
        return subprocess.run(command, input=query, encoding="utf-8", capture_output=True, check=check)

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

    def say(self, identifier, author, text, target=None, edited=False):
        fields = {"text": text}
        if target is not None:
            fields["reply_to_message"] = message(9000 + identifier, self.group, target, text="reported message")
        self.update("edited_message" if edited else "message", message(identifier, self.group, author, **fields))

    def command(self, identifier, text, target=None):
        start = len(self.telegram.calls)
        self.say(identifier, OWNER, text, target)
        return wait_for(lambda: next((body for body in self.telegram.matches("sendmessage", start, chat_id=self.group)
                                      if body.get("reply_to_message_id") == identifier), None), text)

    def click(self, name, data, actor=OWNER):
        self.update("callback_query", {"id": name, "from": user(actor), "data": data,
                                       "chat_instance": "local", "message": message(5001, CHANNEL, BOT, text="button")})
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
        with tempfile.TemporaryDirectory(prefix="rezeguard-p1-", dir=self.args.logs) as temp:
            work = Path(temp)
            (work / "config.json").write_text(json.dumps(
                {"botConfig": {"mode": self.mode, "name": "RezeSmokeBot", "token": "999:smoke-token",
                               "path": f"https://mock.invalid:{self.port}/rezeguardbot", "secretToken": SECRET},
                 "groupLimit": {"status": "close", "whiteList": []}}), encoding="utf-8")
            logfile = self.args.logs / f"{self.mode}.log"
            with logfile.open("wb") as log, subprocess.Popen(
                    [self.args.java, "-Xmx256m", "-Dfile.encoding=UTF-8",
                     f"-Dreze.telegram.local-api=http://127.0.0.1:{self.server.server_port}/bot",
                     "-jar", str(self.args.jar), f"--server.port={self.port}", "--server.address=127.0.0.1",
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
                    wait_for(ready, f"{self.mode} JAR startup", 45)
                    self.verify()
                    print(f"PASS {self.mode}: P0 and P1 packaged acceptance", flush=True)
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

        assert "已设置日志频道" in self.command(10, f"/governance channel {CHANNEL}")["text"]
        original = self.sql(f"SELECT cursor_id FROM governance_feed WHERE group_id={self.group}")
        self.sql(f"INSERT INTO auditlog(groupId,action) VALUES ('{self.group}','CURSOR_A'),"
                 f"('{self.decoy}','DECOY'),('{self.group}','CURSOR_B')")
        wait_for(lambda: self.telegram.sent("CURSOR_B"), "feed did not deliver 2 new entries")
        assert self.telegram.sent("CURSOR_A")
        assert int(self.sql(f"SELECT cursor_id FROM governance_feed WHERE group_id={self.group}")) > int(original)
        assert not self.telegram.sent("BEFORE_BINDING") and not self.telegram.sent("DECOY")
        with self.telegram.lock:
            self.telegram.blocked_fragment = "CURSOR_RETRY"
        self.sql(f"INSERT INTO auditlog(groupId,action) VALUES ('{self.group}','CURSOR_RETRY'),"
                 f"('{self.group}','AFTER_RETRY')")
        wait_for(lambda: self.telegram.matches("failedsendmessage"), "expected temporary audit delivery failure")
        assert not self.telegram.sent("AFTER_RETRY")
        retry_id = int(self.sql("SELECT rid FROM auditlog WHERE action='CURSOR_RETRY'"))
        assert int(self.sql(f"SELECT cursor_id FROM governance_feed WHERE group_id={self.group}")) < retry_id
        with self.telegram.lock:
            self.telegram.blocked_fragment = None
        wait_for(lambda: self.telegram.sent("AFTER_RETRY"), "cursor did not resume after delivery recovered")
        assert self.telegram.sent("CURSOR_RETRY")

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


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java", default="java")
    parser.add_argument("--mysql", default="mysql")
    parser.add_argument("--mysql-port", type=int, default=13389)
    parser.add_argument("--redis-port", type=int, default=16389)
    parser.add_argument("--webhook-port", type=int, default=18089)
    parser.add_argument("--jar", type=Path, default=ROOT / "target" / "reze-guard-bot-0.0.3.jar")
    parser.add_argument("--mode", choices=("webhook", "longPolling"), required=True)
    parser.add_argument("--logs", type=Path, required=True)
    args = parser.parse_args()
    args.jar, args.logs = args.jar.resolve(), args.logs.resolve()
    Acceptance(args, args.mode).run()


if __name__ == "__main__":
    main()
