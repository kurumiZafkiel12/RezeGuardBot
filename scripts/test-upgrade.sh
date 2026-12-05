#!/usr/bin/env bash
# End-to-end test in an isolated Compose sandbox:
# proves pull-by-digest, -version, -check, bot-only recreate, .env preservation, and rollback.
set -euo pipefail

base_image=${1:?usage: test-upgrade.sh <local-image> <expected-version>}
expected_version=${2:?usage: test-upgrade.sh <local-image> <expected-version>}

work=$(mktemp -d)
registry_name="reze-test-registry-$$"
project="rezetest$$"

cleanup() {
    set +e
    if [[ -d "$work/deploy" ]]; then
        (cd "$work/deploy" && REZE_IMAGE="$base_image" REZE_CONF_DIR="$work/conf" COMPOSE_PROJECT_NAME="$project" docker compose down -v --remove-orphans >/dev/null 2>&1)
    fi
    docker rm -f "$registry_name" >/dev/null 2>&1
    rm -rf "$work"
}
trap cleanup EXIT

echo "==> Starting local OCI registry"
docker run -d --rm --name "$registry_name" -p 127.0.0.1:5000:5000 registry:2 >/dev/null
for _ in $(seq 1 20); do
    if curl -fsS http://127.0.0.1:5000/v2/ >/dev/null 2>&1; then
        break
    fi
    sleep 1
done

echo "==> Publishing two distinct digests (old & new) to local registry"
old_tag="127.0.0.1:5000/rezeguardbot-go:old"
new_tag="127.0.0.1:5000/rezeguardbot-go:new"

printf 'FROM %s\nLABEL test.rev=old\n' "$base_image" | docker build -q -t "$old_tag" - >/dev/null
docker tag "$base_image" "$new_tag"
docker push -q "$old_tag" >/dev/null
docker push -q "$new_tag" >/dev/null

old_ref=$(docker inspect --format '{{index .RepoDigests 0}}' "$old_tag")
new_ref=$(docker inspect --format '{{index .RepoDigests 0}}' "$new_tag")
test -n "$old_ref"
test -n "$new_ref"
test "$old_ref" != "$new_ref"
echo "OLD_REF=$old_ref"
echo "NEW_REF=$new_ref"

# Remove local tags so upgrade.sh must genuinely pull by digest
docker rmi "$old_tag" "$new_tag" >/dev/null

echo "==> Preparing isolated deploy dir, legacy MySQL schema, config.json, and .env"
mkdir -p "$work/deploy/scripts" "$work/conf" "$work/backups"
cp docker-compose.yml "$work/deploy/docker-compose.yml"
cp scripts/upgrade.sh scripts/rollback.sh "$work/deploy/scripts/"
chmod +x "$work/deploy/scripts/upgrade.sh" "$work/deploy/scripts/rollback.sh"

cat > "$work/conf/config.json" <<'JSON'
{
  "botConfig": {
    "token": "123456:TEST_TOKEN_NOT_REAL",
    "mode": "longPolling"
  },
  "groupLimit": {
    "status": "close",
    "whiteList": []
  }
}
JSON

cat > "$work/conf/bot.sql" <<'SQL'
CREATE TABLE IF NOT EXISTS groupinfo (
  groupId VARCHAR(64) PRIMARY KEY,
  groupName VARCHAR(255) DEFAULT '',
  captchaMode VARCHAR(32) DEFAULT 'compute',
  intoGroupCheckFlag VARCHAR(16) DEFAULT 'close',
  clearInfoFlag VARCHAR(16) DEFAULT 'close',
  reportFlag VARCHAR(16) DEFAULT 'close'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS botrecord (
  rid BIGINT AUTO_INCREMENT PRIMARY KEY,
  groupId VARCHAR(64) NOT NULL,
  userId VARCHAR(64) NOT NULL,
  joinTimestamp VARCHAR(32) DEFAULT '',
  violationCount INT DEFAULT 0,
  floodCount INT DEFAULT 0
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS auditlog (
  rid BIGINT AUTO_INCREMENT PRIMARY KEY,
  groupId VARCHAR(64) NOT NULL,
  userId VARCHAR(64) NOT NULL,
  action VARCHAR(64) DEFAULT '',
  reason VARCHAR(512) DEFAULT ''
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
SQL

pw=$(openssl rand -hex 12)
cat > "$work/deploy/.env" <<EOF
MYSQL_ROOT_PASSWORD=${pw}
REZE_IMAGE=${old_ref}
KEEP_ME=unchanged
EOF
chmod 600 "$work/deploy/.env"

export COMPOSE_PROJECT_NAME="$project"
export REZE_DEPLOY_DIR="$work/deploy"
export REZE_CONF_DIR="$work/conf"
export REZE_BACKUP_ROOT="$work/backups"
export REZE_LOCK_FILE="$work/upgrade.lock"
export REZE_SKIP_GIT_CHECK=1
export REZE_TEST_NO_TELEGRAM=1

echo "==> Starting mysql, redis, and initial bot container on OLD_REF"
(cd "$work/deploy" && docker compose up -d --wait mysql redis)
echo "==> Waiting for MySQL init (bot.sql) and final mysqld socket to be ready"
for _ in $(seq 1 30); do
    if (cd "$work/deploy" && docker compose exec -T mysql sh -ec 'MYSQL_PWD="${MYSQL_ROOT_PASSWORD:?}" mysql -uroot -D "${MYSQL_DATABASE:?}" -e "SELECT 1 FROM groupinfo LIMIT 0"' >/dev/null 2>&1); then
        break
    fi
    sleep 1
done
(cd "$work/deploy" && docker compose up -d --no-deps --no-build reze-guard-bot)

mysql_before=$(cd "$work/deploy" && docker compose ps -q mysql)
redis_before=$(cd "$work/deploy" && docker compose ps -q redis)
bot_before=$(cd "$work/deploy" && docker compose ps --all -q reze-guard-bot)
test -n "$mysql_before"
test -n "$redis_before"
test -n "$bot_before"

echo "==> Running scripts/upgrade.sh to NEW_REF"
bash "$work/deploy/scripts/upgrade.sh" "$new_ref"

mysql_after=$(cd "$work/deploy" && docker compose ps -q mysql)
redis_after=$(cd "$work/deploy" && docker compose ps -q redis)
bot_after=$(cd "$work/deploy" && docker compose ps --all -q reze-guard-bot)

test "$mysql_after" = "$mysql_before"
test "$redis_after" = "$redis_before"
test "$bot_after" != "$bot_before"
test "$(docker inspect --format '{{.Config.Image}}' "$bot_after")" = "$new_ref"
test "$(docker run --rm "$new_ref" -version)" = "$expected_version"
grep -q '^KEEP_ME=unchanged$' "$work/deploy/.env"
grep -q "^REZE_IMAGE=${new_ref}$" "$work/deploy/.env"

backup_dir=$(find "$work/backups" -mindepth 1 -maxdepth 1 -type d | head -n 1)
test -s "$backup_dir/config/config.json"
test -s "$backup_dir/mysql.sql"
test -s "$backup_dir/redis.rdb"
test -s "$backup_dir/SHA256SUMS"
test -s "$backup_dir/previous-image.txt"
test "$(cat "$backup_dir/previous-image.txt")" = "$old_ref"

echo "==> Running scripts/rollback.sh back to OLD_REF"
bash "$work/deploy/scripts/rollback.sh" "$backup_dir"

mysql_rb=$(cd "$work/deploy" && docker compose ps -q mysql)
redis_rb=$(cd "$work/deploy" && docker compose ps -q redis)
bot_rb=$(cd "$work/deploy" && docker compose ps --all -q reze-guard-bot)

test "$mysql_rb" = "$mysql_before"
test "$redis_rb" = "$redis_before"
test "$(docker inspect --format '{{.Config.Image}}' "$bot_rb")" = "$old_ref"
grep -q '^KEEP_ME=unchanged$' "$work/deploy/.env"
grep -q "^REZE_IMAGE=${old_ref}$" "$work/deploy/.env"

echo "==> PASS: digest pull, -version, -check, bot-only recreate, .env preservation, and rollback verified!"
