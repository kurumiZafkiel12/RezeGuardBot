#!/usr/bin/env bash
# Upgrade an existing RezeGuardBot Compose installation to an exact commit (or main).
set -euo pipefail
exec </dev/null
umask 077

target=${1:-main}
if [[ $# -gt 1 || ( "$target" != "main" && ! "$target" =~ ^[0-9a-f]{7,40}$ ) ]]; then
    echo '用法：bash scripts/upgrade.sh [main|<Git 提交 SHA>]' >&2
    exit 2
fi

step='检查部署'
backup=''
trap 'rc=$?; if ((rc)); then printf "失败步骤：%s（退出码 %s）\n备份目录：%s\n" "$step" "$rc" "${backup:-尚未创建}" >&2; fi' EXIT

exec 9>/run/lock/rezeguardbot-upgrade.lock
flock -n 9 || { echo '已有升级任务运行中。' >&2; exit 1; }
cd /opt/RezeGuardBot
if [[ -n "$(git status --porcelain)" ]]; then
    echo '部署仓库有本地改动，请先检查 git status --short。' >&2
    exit 1
fi

step='备份配置和版本'
backup=$(mktemp -d "/root/rezeguardbot-backup-$(date +%Y%m%d-%H%M%S)-XXXXXX")
printf '备份目录：%s\n' "$backup"
cp -a /home/rezeguardbotconf "$backup/config"
test -s "$backup/config/config.json"
git rev-parse HEAD > "$backup/previous-commit.txt"
bot_before=$(docker compose ps --all -q reze-guard-bot || true)
if [[ -n "$bot_before" ]]; then
    docker inspect --format '{{.Image}}' "$bot_before" > "$backup/previous-image.txt"
fi
echo '配置备份完成'

step='备份 MySQL'
mysql=$(docker compose ps -q mysql)
test -n "$mysql"
docker compose exec -T mysql sh -ec '
    MYSQL_PWD="${MYSQL_ROOT_PASSWORD:?}" exec mysqldump -uroot --single-transaction --quick \
        --no-tablespaces --routines --events --databases "${MYSQL_DATABASE:?}"
' > "$backup/mysql.sql"
tail -n 5 "$backup/mysql.sql" | grep -q '^-- Dump completed on '
echo 'MySQL 备份完成'

step='检查环境变量与 .env'
if [[ -z "${MYSQL_ROOT_PASSWORD:-}" ]] && ! grep -q '^MYSQL_ROOT_PASSWORD=' .env 2>/dev/null; then
    live_pw=$(docker exec "$mysql" printenv MYSQL_ROOT_PASSWORD || true)
    if [[ -z "$live_pw" ]]; then
        echo '未检测到 MYSQL_ROOT_PASSWORD，请先在 /opt/RezeGuardBot/.env 中配置现有数据库密码。' >&2
        exit 1
    fi
    printf 'MYSQL_ROOT_PASSWORD=%s\n' "$live_pw" >> .env
    chmod 600 .env
    unset live_pw
    echo '已从运行中的 MySQL 容器同步 MYSQL_ROOT_PASSWORD 到 .env（权限 600）'
fi

step='备份 Redis'
redis=$(docker compose ps -q redis)
test -n "$redis"
reply=$(docker compose exec -T redis redis-cli --raw SAVE)
test "${reply//$'\r'/}" = OK
docker cp "$redis:/data/dump.rdb" "$backup/redis.rdb"
test -s "$backup/redis.rdb"
docker compose exec -T redis sh -ec '
    snapshot=$(mktemp)
    trap "rm -f -- \"$snapshot\"" EXIT
    cat > "$snapshot"
    redis-check-rdb "$snapshot"
' < "$backup/redis.rdb"
(cd "$backup" && sha256sum mysql.sql redis.rdb > SHA256SUMS)
echo 'Redis 备份完成'

step='检查 Bot 配置'
python3 - "$backup/config/config.json" <<'PY'
import json
import sys

with open(sys.argv[1], encoding="utf-8") as source:
    token = json.load(source).get("botConfig", {}).get("token")
if not isinstance(token, str) or not token.strip():
    sys.exit("现有配置的 Bot Token 为空。")
PY

step='检出指定提交'
repo_url='https://github.com/kurumiZafkiel12/RezeGuardBot.git'
if [[ "$target" == "main" ]]; then
    git fetch --no-tags "$repo_url" refs/heads/main
    revision=$(git rev-parse 'FETCH_HEAD^{commit}')
elif [[ ${#target} -eq 40 ]]; then
    git fetch --no-tags "$repo_url" "$target"
    revision=$(git rev-parse 'FETCH_HEAD^{commit}')
    test "$revision" = "$target"
else
    git fetch --no-tags "$repo_url" refs/heads/main
    revision=$(git rev-parse --verify "${target}^{commit}")
    git merge-base --is-ancestor "$revision" FETCH_HEAD
fi
git switch --detach "$revision"
test "$(git rev-parse HEAD)" = "$revision"

step='构建并校验 Bot'
docker compose build reze-guard-bot
docker compose run --rm --no-deps reze-guard-bot -check

step='重建并启动 Bot'
docker compose up -d --no-deps --no-build --force-recreate reze-guard-bot

step='核对运行状态'
sleep 10
bot=$(docker compose ps -q reze-guard-bot)
test -n "$bot"
test "$(docker inspect --format '{{.State.Status}} {{.RestartCount}}' "$bot")" = 'running 0'
test "$(docker compose ps -q mysql)" = "$mysql"
test "$(docker compose ps -q redis)" = "$redis"
docker compose ps
printf '\n部署成功：%s\n备份目录：%s\n' "$(git rev-parse --short=7 HEAD)" "$backup"
