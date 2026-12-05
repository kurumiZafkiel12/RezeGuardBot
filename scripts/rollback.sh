#!/usr/bin/env bash
# Roll back RezeGuardBot to a previous image recorded by scripts/upgrade.sh (or an explicit pinned image).
set -euo pipefail
exec </dev/null
umask 077

target=${1:-}
if [[ $# -ne 1 || -z "$target" ]]; then
    echo '用法：bash scripts/rollback.sh <备份目录|image@sha256:...>' >&2
    exit 2
fi

deploy_dir=${REZE_DEPLOY_DIR:-/opt/RezeGuardBot}
conf_dir=${REZE_CONF_DIR:-/home/rezeguardbotconf}
lock_file=${REZE_LOCK_FILE:-/run/lock/rezeguardbot-upgrade.lock}
skip_runtime_check=${REZE_TEST_NO_TELEGRAM:-0}

if [[ -d "$target" ]]; then
    if [[ ! -s "$target/previous-image.txt" ]]; then
        echo "备份目录中未找到 previous-image.txt：$target" >&2
        exit 1
    fi
    image_ref=$(head -n 1 "$target/previous-image.txt" | tr -d '\r\n')
else
    image_ref="$target"
fi

test -n "$image_ref"
export REZE_IMAGE="$image_ref"
export REZE_CONF_DIR="$conf_dir"

mkdir -p "$(dirname "$lock_file")"
exec 9>"$lock_file"
flock -n 9 || { echo '已有升级或回滚任务运行中。' >&2; exit 1; }
cd "$deploy_dir"

mysql=$(docker compose ps -q mysql)
redis=$(docker compose ps -q redis)
test -n "$mysql"
test -n "$redis"

if [[ "$image_ref" =~ ^[^[:space:]]+@sha256:[0-9a-f]{64}$ ]]; then
    docker pull "$image_ref"
fi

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

docker compose up -d --no-deps --no-build --force-recreate reze-guard-bot

bot=$(docker compose ps --all -q reze-guard-bot)
test -n "$bot"
test "$(docker inspect --format '{{.Config.Image}}' "$bot")" = "$image_ref"
test "$(docker compose ps -q mysql)" = "$mysql"
test "$(docker compose ps -q redis)" = "$redis"
if [[ "$skip_runtime_check" != "1" ]]; then
    sleep 10
    test "$(docker inspect --format '{{.State.Status}} {{.RestartCount}}' "$bot")" = 'running 0'
fi
printf '回滚完成：%s（MySQL 与 Redis 容器未重建）\n' "$image_ref"
