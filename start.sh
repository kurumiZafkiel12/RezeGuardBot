#!/bin/bash
# RezeGuardBot Docker deployment.
set -e
set -o pipefail

cd /
umask 077
REPO_DIR="/opt/RezeGuardBot"
CONF_DIR="/home/rezeguardbotconf"
CONFIG="$CONF_DIR/config.json"
REPO_URL="https://github.com/kurumiZafkiel12/RezeGuardBot.git"
BRANCH="dev"

install_packages() {
    if command -v apt-get >/dev/null 2>&1; then
        apt-get update
        apt-get install -y "$@"
    else
        yum install -y "$@"
    fi
}

echo "==> [1/4] 检查部署依赖..."
missing=()
for command in git python3; do
    command -v "$command" >/dev/null 2>&1 || missing+=("$command")
done
if [ "${#missing[@]}" -gt 0 ]; then
    install_packages "${missing[@]}"
fi
if ! command -v docker >/dev/null 2>&1; then
    curl -fsSL https://get.docker.com | sh
    systemctl enable --now docker
fi
if ! docker compose version >/dev/null 2>&1; then
    install_packages docker-compose-plugin
fi

echo "==> [2/4] 同步 dev 源码..."
if [ -e "$REPO_DIR" ] && [ ! -d "$REPO_DIR/.git" ]; then
    echo "部署目录已存在且不是 Git 仓库，请保留目录内容并移开后重试：$REPO_DIR" >&2
    exit 1
fi
if [ -d "$REPO_DIR/.git" ]; then
    if [ "$(git -C "$REPO_DIR" remote get-url origin)" != "$REPO_URL" ] ||
        [ "$(git -C "$REPO_DIR" branch --show-current)" != "$BRANCH" ] ||
        [ -n "$(git -C "$REPO_DIR" status --porcelain)" ]; then
        echo "部署仓库的远端、分支或本地修改需要处理：$REPO_DIR" >&2
        exit 1
    fi
    git -C "$REPO_DIR" pull --ff-only origin "$BRANCH"
else
    git clone --depth 1 -b "$BRANCH" "$REPO_URL" "$REPO_DIR"
fi

echo "==> [3/4] 检查 Bot 配置..."
mkdir -p "$CONF_DIR"
# The MySQL image must be able to read the initialization SQL as its mysql user.
install -m 644 "$REPO_DIR/config/bot.sql" "$CONF_DIR/bot.sql"
new_config=0
if [ ! -e "$CONFIG" ]; then
    install -m 600 "$REPO_DIR/config/config.json" "$CONFIG"
    new_config=1
fi

# 0: nonblank string token, 1: missing/blank token, 2: malformed configuration.
config_status() {
    python3 - "$CONFIG" <<'PY'
import json
import sys

try:
    with open(sys.argv[1], encoding="utf-8") as source:
        config = json.load(source)
    bot = config.get("botConfig", {})
    token = bot.get("token")
    if token is not None and not isinstance(token, str):
        raise ValueError("invalid token type")
except (OSError, ValueError, AttributeError):
    sys.exit(2)
sys.exit(0 if token and token.strip() else 1)
PY
}

status=0
config_status || status=$?
if [ "$status" = 1 ] && [ -t 0 ]; then
    echo "填写 Bot 配置。留空时保留已有的审核配置，或采用提示中的默认值。"
    TG_TOKEN=""
    while [[ ! "$TG_TOKEN" =~ [^[:space:]] ]]; do
        read -r -s -p "① BotFather Token（必填）: " TG_TOKEN
        printf '\n'
    done
    read -r -p "② Bot 用户名（不带 @，可由 Telegram 自动识别）: " BOT_NAME
    read -r -p "③ 文字 API 基础地址（默认 https://api.deepseek.com/）: " T_HOST
    read -r -p "④ 文字模型（默认 deepseek-v4-flash）: " T_MODEL
    read -r -s -p "⑤ 文字 API Key（留空保留已有 Key）: " T_KEY
    printf '\n'
    read -r -p "⑥ 图片 API 完整 URL（默认智谱 Chat Completions）: " V_URL
    read -r -p "⑦ 图片模型（默认 glm-4v-flash）: " V_MODEL
    read -r -s -p "⑧ 图片 API Key（留空保留已有 Key，否则复用文字 Key）: " V_KEY
    printf '\n'
    TG_TOKEN="$TG_TOKEN" BOT_NAME="$BOT_NAME" T_HOST="$T_HOST" T_MODEL="$T_MODEL" \
        T_KEY="$T_KEY" V_URL="$V_URL" V_MODEL="$V_MODEL" V_KEY="$V_KEY" \
        python3 - "$CONFIG" <<'PY'
import json
import os
import sys
import tempfile

path = sys.argv[1]
with open(path, encoding="utf-8") as source:
    config = json.load(source)
bot = config.get("botConfig") or {}
bot["token"] = os.environ["TG_TOKEN"].strip()
name = os.environ["BOT_NAME"].strip().lstrip("@")
if name:
    bot["name"] = name
bot.setdefault("mode", "longPolling")
config["botConfig"] = bot

for field, variable, default in (
    ("openAIApiHost", "T_HOST", "https://api.deepseek.com/"),
    ("openAIModel", "T_MODEL", "deepseek-v4-flash"),
    ("visionApiUrl", "V_URL", "https://open.bigmodel.cn/api/paas/v4/chat/completions"),
    ("visionModel", "V_MODEL", "glm-4v-flash"),
):
    config[field] = os.environ[variable].strip() or config.get(field) or default

text_key = os.environ["T_KEY"].strip()
vision_key = os.environ["V_KEY"].strip()
text_keys = [text_key] if text_key else config.get("openAIApiKey")
if not isinstance(text_keys, list) or not text_keys or not str(text_keys[0] or "").strip():
    sys.exit("文字审核 API Key 不能为空，请重跑脚本填写。")
config["openAIApiKey"] = text_keys
vision_keys = config.get("visionApiKey")
if vision_key:
    config["visionApiKey"] = [vision_key]
elif not isinstance(vision_keys, list) or not vision_keys or not str(vision_keys[0] or "").strip():
    config["visionApiKey"] = text_keys

with tempfile.NamedTemporaryFile(
    mode="w", encoding="utf-8", dir=os.path.dirname(path), delete=False
) as target:
    temp_path = target.name
    try:
        json.dump(config, target, ensure_ascii=False, indent=2)
        target.write("\n")
        target.close()
        os.replace(temp_path, path)
    finally:
        if os.path.exists(temp_path):
            os.unlink(temp_path)
PY
fi

status=0
config_status || status=$?
cd "$REPO_DIR"
echo "==> [4/4] 启动服务..."
if [ "$status" != 0 ]; then
    docker compose stop reze-guard-bot
    docker compose up -d mysql redis
    if [ "$status" = 2 ]; then
        echo "无法读取有效的 JSON 配置，已保留原文件：$CONFIG" >&2
        exit 1
    fi
    if [ "$new_config" = 1 ]; then
        echo "已生成配置模板：$CONFIG"
    fi
    echo "仅启动了 MySQL 和 Redis。填写配置后重跑本脚本。"
    exit 0
fi

chmod 600 "$CONFIG"
# Recreate only the bot so a config replaced by an editor is mounted again.
docker compose up -d --wait mysql redis
docker compose up -d --build --force-recreate --no-deps reze-guard-bot
docker compose ps
echo "查看 Bot 日志：cd $REPO_DIR && docker compose logs -f reze-guard-bot"