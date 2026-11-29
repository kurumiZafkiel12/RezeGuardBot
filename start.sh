#!/bin/bash
# RezeGuardBot 一键部署脚本(Docker 版,交互式配置)
# 用法: bash <(curl -fsSL https://raw.githubusercontent.com/kurumiZafkiel12/RezeGuardBot/dev/start.sh)
set -e

# 防御:如果调用者正站在被删除的目录里(rm -rf 后常见),所有子进程都会失败
cd /

REPO_DIR="/opt/RezeGuardBot"
CONF_DIR="/home/rezeguardbotconf"
REPO_URL="https://github.com/kurumiZafkiel12/RezeGuardBot.git"
BRANCH="dev"

echo "==> [1/4] 检查 Docker..."
if ! command -v docker >/dev/null 2>&1; then
    echo "未检测到 Docker,自动安装中(约 1-2 分钟)..."
    curl -fsSL https://get.docker.com | sh
    systemctl enable --now docker
fi
if ! docker compose version >/dev/null 2>&1; then
    echo "缺少 Compose 插件,尝试补装..."
    (apt-get update && apt-get install -y docker-compose-plugin) \
        || (yum install -y docker-compose-plugin)
fi
command -v git >/dev/null 2>&1 || (apt-get install -y git 2>/dev/null || yum install -y git)
echo "Docker 就绪: $(docker --version)"

echo "==> [2/4] 拉取源码(在 VPS 本地构建镜像,无需 DockerHub)..."
if [ -d "$REPO_DIR/.git" ]; then
    git -C "$REPO_DIR" fetch --depth 1 origin "$BRANCH"
    git -C "$REPO_DIR" reset --hard "origin/$BRANCH"
else
    rm -rf "$REPO_DIR"
    git clone --depth 1 -b "$BRANCH" "$REPO_URL" "$REPO_DIR"
fi

echo "==> [3/4] 配置 bot..."
mkdir -p "$CONF_DIR"
# bot.sql 由 mysql 容器首次启动自动导入,这里同步最新版
cp -f "$REPO_DIR/config/bot.sql" "$CONF_DIR/bot.sql"

# 触发交互式的两种情况:配置文件不存在,或存在但 token 为空
NEED_CONFIG=0
if [ ! -f "$CONF_DIR/config.json" ]; then
    NEED_CONFIG=1
elif grep -q '"token": *""' "$CONF_DIR/config.json"; then
    NEED_CONFIG=1
    echo "检测到 config.json 存在但 token 为空,重新进入交互式配置..."
fi

if [ "$NEED_CONFIG" = "1" ]; then
    if [ ! -t 0 ]; then
        # 非交互环境(管道/CI):落一份空配置模板,靠后续手动编辑
        cp "$REPO_DIR/config/config.json" "$CONF_DIR/config.json"
        echo "非交互环境:已生成模板 $CONF_DIR/config.json,请手动填写 token 与 key"
        INTERACTIVE_DONE=0
    else
        echo "开始交互式配置(输入的内容只写入本机 $CONF_DIR/config.json,权限 600):"
        TG_TOKEN=""
        while [ -z "$TG_TOKEN" ]; do
            read -r -p "① BotFather 下发的 bot token(形如 123456:ABC-xxx): " TG_TOKEN
            [ -z "$TG_TOKEN" ] && echo "  ⚠️ token 不能为空,请重新输入"
        done
        read -r -p "② bot 用户名(不带 @,回车默认 RezeGuardBot): " BOT_NAME
        BOT_NAME=${BOT_NAME:-RezeGuardBot}
        echo "  ℹ️ 文字审核端点需兼容「base + v1/chat/completions」格式:DeepSeek/OpenAI/Ollama/SiliconFlow 均可;"
        echo "     若要用 GLM 做文字审核,建议填 SiliconFlow 的 v1 兼容端点"
        read -r -p "③ 文字审核 API 地址(回车默认 DeepSeek 官方): " T_HOST
        T_HOST=${T_HOST:-https://api.deepseek.com/}
        read -r -p "④ 文字审核模型名(回车默认 deepseek-v4-flash): " T_MODEL
        T_MODEL=${T_MODEL:-deepseek-v4-flash}
        DS_KEY=""
        while [ -z "$DS_KEY" ]; do
            read -r -p "⑤ 文字审核 API Key: " DS_KEY
            [ -z "$DS_KEY" ] && echo "  ⚠️ key 不能为空,请重新输入"
        done
        read -r -p "⑥ 图片审核 API 地址(完整 URL,回车默认智谱免费档端点): " V_URL
        V_URL=${V_URL:-https://open.bigmodel.cn/api/paas/v4/chat/completions}
        read -r -p "⑦ 图片审核模型名(回车默认 glm-4v-flash): " V_MODEL
        V_MODEL=${V_MODEL:-glm-4v-flash}
        read -r -p "⑧ 图片审核 API Key(回车=复用文字审核 key): " V_KEY
        V_KEY=${V_KEY:-$DS_KEY}

        cat > "$CONF_DIR/config.json" <<EOF
{
  "botConfig": {
    "mode": "longPolling",
    "name": "${BOT_NAME}",
    "token": "${TG_TOKEN}",
    "path": ""
  },
  "groupLimit": {
    "status": "close",
    "whiteList": ["", ""]
  },
  "openAIApiKey": ["${DS_KEY}"],
  "openAIModel": "${T_MODEL}",
  "openAIApiHost": "${T_HOST}",
  "aiMaxInputLen": 500,
  "aiPromptFile": "",
  "visionApiUrl": "${V_URL}",
  "visionApiKey": ["${V_KEY}"],
  "visionModel": "${V_MODEL}",
  "api-server": "",
  "googleServiceAccount": {}
}
EOF
        chmod 600 "$CONF_DIR/config.json"
        echo "✅ 配置已写入 $CONF_DIR/config.json"
        INTERACTIVE_DONE=1
        JUST_CONFIGURED=1
    fi
else
    echo "✅ 已有有效配置 $CONF_DIR/config.json,跳过交互(想重新配置就先删掉它)"
    INTERACTIVE_DONE=1
fi

echo "==> [4/4] 构建并启动(首次构建约 5-10 分钟,请耐心等待)..."
cd "$REPO_DIR"
if [ "$INTERACTIVE_DONE" = "1" ] && grep -q '"token": *""' "$CONF_DIR/config.json"; then
    docker compose up -d --build mysql redis
    echo ""
    echo "⚠️  config.json 里 token 还是空的!"
    echo "   已先启动 MySQL/Redis 并自动建库导表。"
    echo "   填好配置后执行: cd $REPO_DIR && docker compose up -d --build"
else
    docker compose up -d --build
    # config.json 是 bind mount,容器内的进程只在启动时读取;强制重启 bot 容器确保新配置生效
    docker compose restart reze-guard-bot >/dev/null 2>&1 || true
fi
docker compose ps
echo ""
echo "✅ 常用命令:"
echo "   看日志: cd $REPO_DIR && docker compose logs -f"
echo "   改配置: nano $CONF_DIR/config.json 后 cd $REPO_DIR && docker compose restart"
