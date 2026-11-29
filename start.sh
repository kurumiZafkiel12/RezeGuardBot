#!/bin/bash
# RezeGuardBot 一键部署脚本(Docker 版)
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

echo "==> [3/4] 准备配置目录 $CONF_DIR ..."
mkdir -p "$CONF_DIR"
# bot.sql 由 mysql 容器首次启动自动导入,这里同步最新版
cp -f "$REPO_DIR/config/bot.sql" "$CONF_DIR/bot.sql"
if [ ! -f "$CONF_DIR/config.json" ]; then
    cp "$REPO_DIR/config/config.json" "$CONF_DIR/config.json"
    echo "已生成全新 $CONF_DIR/config.json"
else
    echo "保留已有 $CONF_DIR/config.json(不会被覆盖)"
fi
chmod 600 "$CONF_DIR/config.json" 2>/dev/null || true

echo "==> [4/4] 构建并启动(首次构建约 5-10 分钟,请耐心等待)..."
cd "$REPO_DIR"
if grep -q '"token": *""' "$CONF_DIR/config.json"; then
    docker compose up -d --build mysql redis
    echo ""
    echo -e "\e[33m⚠️  config.json 里 token 还是空的!"
    echo "   已先启动 MySQL/Redis 并自动建库导表。"
    echo "   请执行: nano $CONF_DIR/config.json 填入 token 和模型 key,"
    echo "   然后执行: cd $REPO_DIR && docker compose up -d --build\e[0m"
else
    docker compose up -d --build
fi
docker compose ps
echo ""
echo "✅ 常用命令:"
echo "   看日志: cd $REPO_DIR && docker compose logs -f"
echo "   改配置: nano $CONF_DIR/config.json 后 cd $REPO_DIR && docker compose restart"
