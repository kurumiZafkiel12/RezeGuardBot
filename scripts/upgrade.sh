#!/usr/bin/env bash
# Zero-build upgrade of RezeGuardBot using a pinned OCI image digest (no go build / docker compose build).
set -euo pipefail
exec </dev/null
umask 077

image_ref=${1:-}
if [[ $# -ne 1 || ! "$image_ref" =~ ^[^[:space:]]+@sha256:[0-9a-f]{64}$ ]]; then
    echo '用法：bash scripts/upgrade.sh <image@sha256:64位十六进制摘要>' >&2
    echo '示例：bash scripts/upgrade.sh ghcr.io/kurumizafkiel12/rezeguardbot-go@sha256:...' >&2
    exit 2
fi

deploy_dir=${REZE_DEPLOY_DIR:-/opt/RezeGuardBot}
conf_dir=${REZE_CONF_DIR:-/home/rezeguardbotconf}
backup_root=${REZE_BACKUP_ROOT:-/root}
lock_file=${REZE_LOCK_FILE:-/run/lock/rezeguardbot-upgrade.lock}
skip_git_check=${REZE_SKIP_GIT_CHECK:-0}
skip_runtime_check=${REZE_TEST_NO_TELEGRAM:-0}

export REZE_IMAGE="$image_ref"
export REZE_CONF_DIR="$conf_dir"

step='检查部署'
backup=''
trap 'rc=$?; if ((rc)); then printf "失败步骤：%s（退出码 %s）\n备份目录：%s\n" "$step" "$rc" "${backup:-尚未创建}" >&2; fi' EXIT

mkdir -p "$(dirname "$lock_file")"
exec 9>"$lock_file"
flock -n 9 || { echo '已有升级任务运行中。' >&2; exit 1; }
cd "$deploy_dir"
if [[ "$skip_git_check" != "1" && -d .git && -n "$(git status --porcelain)" ]]; then
    echo '部署仓库有本地改动，请先检查 git status --short。' >&2
    exit 1
fi

step='备份配置和版本'
mkdir -p "$backup_root"
backup=$(mktemp -d "${backup_root}/rezeguardbot-backup-$(date +%Y%m%d-%H%M%S)-XXXXXX")
printf '备份目录：%s\n' "$backup"
cp -a "$conf_dir" "$backup/config"
test -s "$backup/config/config.json"
if [[ -f .env ]]; then
    cp -a .env "$backup/.env.bak"
fi
if [[ -d .git ]]; then
    git rev-parse HEAD > "$backup/previous-commit.txt"
fi
# Compose evaluates required interpolations even for a read-only ps.
compose_ids() {
    MYSQL_ROOT_PASSWORD="${MYSQL_ROOT_PASSWORD:-lookup-only}" docker compose ps "$@"
}
bot_before=$(compose_ids --all -q reze-guard-bot)
if [[ -n "$bot_before" ]]; then
    prev_id=$(docker inspect --format '{{.Image}}' "$bot_before")
    prev_cfg=$(docker inspect --format '{{.Config.Image}}' "$bot_before")
    prev_digest=$(docker inspect --format '{{if .RepoDigests}}{{index .RepoDigests 0}}{{end}}' "$prev_id" 2>/dev/null || true)
    if [[ -n "$prev_digest" ]]; then
        printf '%s\n' "$prev_digest" > "$backup/previous-image.txt"
    elif [[ -n "$prev_cfg" ]]; then
        printf '%s\n' "$prev_cfg" > "$backup/previous-image.txt"
    else
        printf '%s\n' "$prev_id" > "$backup/previous-image.txt"
    fi
    printf '%s\n' "$prev_id" > "$backup/previous-image-id.txt"
fi
echo '配置备份完成'

step='检查环境变量与 .env'
mysql=$(compose_ids -q mysql)
test -n "$mysql"
if [[ -z "${MYSQL_ROOT_PASSWORD:-}" ]] && ! grep -q '^MYSQL_ROOT_PASSWORD=' .env 2>/dev/null; then
    live_pw=$(docker exec "$mysql" printenv MYSQL_ROOT_PASSWORD || true)
    if [[ -z "$live_pw" ]]; then
        echo '未检测到 MYSQL_ROOT_PASSWORD，请先在 .env 中配置现有数据库密码。' >&2
        exit 1
    fi
    printf 'MYSQL_ROOT_PASSWORD=%s\n' "$live_pw" >> .env
    chmod 600 .env
    unset live_pw
    echo '已从运行中的 MySQL 容器同步 MYSQL_ROOT_PASSWORD 到 .env（权限 600）'
fi

step='备份 MySQL'
dump_ok=0
for _ in 1 2 3; do
    if docker compose exec -T mysql sh -ec '
        MYSQL_PWD="${MYSQL_ROOT_PASSWORD:?}" exec mysqldump -h 127.0.0.1 --protocol=TCP -uroot \
            --single-transaction --quick --no-tablespaces --routines --events --databases "${MYSQL_DATABASE:?}"
    ' > "$backup/mysql.sql"; then
        if tail -n 5 "$backup/mysql.sql" | grep -q '^-- Dump completed on '; then
            dump_ok=1
            break
        fi
    fi
    sleep 2
done
test "$dump_ok" -eq 1
echo 'MySQL 备份完成'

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

step='拉取固定摘要镜像并核对版本'
docker pull "$image_ref"
version_out=$(docker run --rm "$image_ref" -version)
test -n "$version_out"
printf '拉取镜像版本：%s\n' "$version_out"

step='执行镜像 -check 预检'
docker compose run --rm --no-deps reze-guard-bot -check

step='写入 REZE_IMAGE 到 .env（保留其余配置）'
python3 - "$deploy_dir/.env" "$image_ref" <<'PY'
import os
import sys

env_path, image_ref = sys.argv[1], sys.argv[2]
lines = []
if os.path.exists(env_path):
    with open(env_path, encoding="utf-8") as f:
        lines = f.read().splitlines()

replaced = False
out = []
for line in lines:
    if line.startswith("REZE_IMAGE="):
        out.append(f"REZE_IMAGE={image_ref}")
        replaced = True
    else:
        out.append(line)
if not replaced:
    out.append(f"REZE_IMAGE={image_ref}")

tmp_path = env_path + ".tmp"
fd = os.open(tmp_path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
with os.fdopen(fd, "w", encoding="utf-8") as f:
    f.write("\n".join(out) + "\n")
os.replace(tmp_path, env_path)
PY

step='仅重建 Bot 容器（免编译）'
docker compose up -d --no-deps --no-build --force-recreate reze-guard-bot

step='核对运行状态'
bot=$(docker compose ps --all -q reze-guard-bot)
test -n "$bot"
test "$(docker inspect --format '{{.Config.Image}}' "$bot")" = "$image_ref"
test "$(docker compose ps -q mysql)" = "$mysql"
test "$(docker compose ps -q redis)" = "$redis"
if [[ "$skip_runtime_check" != "1" ]]; then
    sleep 10
    test "$(docker inspect --format '{{.State.Status}} {{.RestartCount}}' "$bot")" = 'running 0'
fi
docker compose ps
printf '\n升级完成（容器已就绪，请另行在真实 Telegram 群验收消息与申诉）：\n'
printf '当前镜像：%s（版本 %s）\n' "$image_ref" "$version_out"
printf '备份目录：%s\n' "$backup"
if [[ -s "$backup/previous-image.txt" ]]; then
    printf '回滚命令：bash %s/scripts/rollback.sh %s\n' "$deploy_dir" "$backup"
fi
