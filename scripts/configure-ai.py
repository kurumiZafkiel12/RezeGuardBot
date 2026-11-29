#!/usr/bin/env python3
"""Change or test one RezeGuardBot AI provider from the VPS terminal."""
import getpass
import json
import os
import re
import subprocess
import sys
import tempfile
import urllib.error
import urllib.parse
import urllib.request
import warnings
from pathlib import Path

CONFIG = Path("/home/rezeguardbotconf/config.json")
DEPLOYMENT = Path("/opt/RezeGuardBot")


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


def endpoint(address):
    parts = urllib.parse.urlsplit(address)
    if parts.scheme not in ("http", "https") or not parts.hostname or parts.username is not None:
        raise ValueError("请输入 HTTP(S) API 地址，地址中不要包含凭据。")
    if parts.query or parts.fragment:
        raise ValueError("API 地址不能包含查询参数或片段。")
    path = parts.path.rstrip("/")
    if path.endswith(("/v1", "/chat/completions")):
        raise ValueError("文字审核需要基础地址，程序会追加 v1/chat/completions。")
    return address.rstrip("/") + "/v1/chat/completions"


def describe_http_error(error):
    status = f"HTTP {error.code}"
    try:
        payload = json.loads(error.read(8192))
    except (ValueError, OSError):
        if error.code == 403 and error.headers and error.headers.get("CF-Ray"):
            return status + "（Cloudflare 返回非 JSON 拒绝，请核对网关访问规则）"
        return status
    if not isinstance(payload, dict):
        return status
    detail = payload.get("error")
    code = payload.get("code") or (detail.get("code") if isinstance(detail, dict) else None)
    if isinstance(code, str) and re.fullmatch(r"[A-Za-z][A-Za-z0-9_]{0,47}", code):
        return f"{status}（API 错误码 {code}）"
    return status + "（API 返回 JSON 错误）"


def probe(address, model, key):
    prompt = '这是审核接口测试。仅用 JSON 返回 {"spamChance":0,"spamReason":"test"}。'
    body = {"model": model, "temperature": 0.2, "max_tokens": 1000,
            "messages": [{"role": "system", "content": prompt}],
            "response_format": {"type": "json_object"}}
    if "deepseek" in address.lower() or model.lower().startswith("deepseek"):
        body["thinking"] = {"type": "disabled"}
    req = urllib.request.Request(endpoint(address), json.dumps(body).encode(), {
        "Authorization": "Bearer " + key, "Content-Type": "application/json",
        "User-Agent": "RezeGuardBot/configure-ai",
    })
    try:
        with urllib.request.build_opener(NoRedirect()).open(req, timeout=30) as response:
            content = json.load(response)["choices"][0]["message"]["content"].strip()
        chance = json.loads(content)["spamChance"]
        if type(chance) is not int or not 0 <= chance <= 10:
            return "spamChance 必须是 0 到 10 的整数"
        return None
    except urllib.error.HTTPError as exc:
        with exc:
            return describe_http_error(exc)
    except (urllib.error.URLError, OSError):
        return "网络、证书或超时错误"
    except (ValueError, KeyError, IndexError, TypeError, AttributeError):
        return "响应不符合审核 JSON 格式"


def save(config, original):
    if CONFIG.read_bytes() != original:
        raise ValueError("配置文件在操作过程中已被修改，请重新执行。")
    temporary = None
    try:
        with tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", dir=CONFIG.parent,
                                         delete=False) as output:
            temporary = Path(output.name)
            json.dump(config, output, indent=2, ensure_ascii=False)
            output.write("\n")
            output.flush()
            os.fsync(output.fileno())
        os.replace(temporary, CONFIG)
    finally:
        if temporary is not None and temporary.exists():
            temporary.unlink()


def run():
    if not sys.stdin.isatty() or not sys.stderr.isatty():
        raise ValueError("请在 VPS 交互终端运行，以便隐藏 Key 输入。")
    original = CONFIG.read_bytes()
    config = json.loads(original)
    if not isinstance(config, dict):
        raise ValueError("配置文件必须是 JSON 对象。")
    action = input("1 更换 API（先测试）  2 测试现有 API  0 退出：").strip()
    if action not in ("1", "2"):
        return 0
    addr, model_name, key_name = "openAIApiHost", "openAIModel", "openAIApiKey"
    address = config.get(addr) or "https://api.deepseek.com/"
    model = config.get(model_name) or "deepseek-v4-flash"
    stored = config.get(key_name)
    keys = stored or []
    if action == "1":
        previous = urllib.parse.urlsplit(address)
        address = input("API 地址（回车保留，填写基础地址）：").strip() or address
        model = input(f"模型名 [{model}]：").strip() or model
        endpoint(address)
        current = urllib.parse.urlsplit(address)
        if (previous.scheme, previous.netloc) != (current.scheme, current.netloc):
            keys = []
            print("API 主机已变更，请输入新服务的 Key。")
        with warnings.catch_warnings():
            warnings.simplefilter("error", getpass.GetPassWarning)
            key = getpass.getpass("API Key（隐藏输入，回车保留可用的现有 Key）：").strip()
        if key:
            keys = stored = [key]
    if not isinstance(keys, list) or not keys or any(
        not isinstance(key, str) or not key.strip()
        or any(not 33 <= ord(char) <= 126 for char in key.strip()) for key in keys
    ):
        raise ValueError("缺少有效的 API Key，请选择更换 API。")
    for index, key in enumerate(keys, 1):
        error = probe(address, model, key.strip())
        if error:
            print(f"Key #{index} 测试失败：{error}。", file=sys.stderr)
            return 1
        print(f"Key #{index} 连接和审核 JSON 测试通过。")

    if action == "2" or input("保存并重建 Bot 容器？[y/N]：").strip().lower() != "y":
        return 0
    config[addr] = address.rstrip("/") + "/"
    config[model_name] = model
    if stored:
        config[key_name] = stored
    save(config, original)
    print("配置已保存，正在重建 Bot 容器。")
    return subprocess.run([
        "docker", "compose", "up", "-d", "--no-deps", "--no-build", "--force-recreate", "reze-guard-bot",
    ], cwd=DEPLOYMENT, check=False).returncode


if __name__ == "__main__":
    try:
        sys.exit(run())
    except (EOFError, KeyboardInterrupt, getpass.GetPassWarning):
        print("\n操作取消。", file=sys.stderr)
        sys.exit(1)
    except ValueError as exc:
        print(f"操作失败：{exc}", file=sys.stderr)
        sys.exit(1)
    except (OSError, TypeError, AttributeError):
        print("操作失败，请检查配置文件及部署目录权限。", file=sys.stderr)
        sys.exit(1)