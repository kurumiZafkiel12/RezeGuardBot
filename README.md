# RezeGuardBot

RezeGuardBot 是 Telegram 群管与反垃圾机器人。Go 开发版本从 0.0.1 起步，使用 [telego](https://github.com/mymmrac/telego)。

本阶段供隔离验收。已接入普通算术验证、高防私聊验证、超时通知和部分反广告处罚的申诉。现有群管功能仍在迁移中。

## 构建与检查

需要 Go 1.27。运行 `go test ./...`，用 `go build ./cmd/rezeguardbot` 构建单个二进制。使用 `-version` 查询版本。

- `-config` 读取旧格式的 `config.json`。默认读取当前目录下的文件，或使用 `REZE_CONFIG`。Webhook 需要原配置中的密钥字段或 `REZE_WEBHOOK_SECRET`。
- MySQL 连接读取 `REZE_MYSQL_DSN` 或原有 `SPRING_DATASOURCE_*`。使用已有库，测试空库可先导入 `config/bot.sql`。
- Redis 默认连接 `redis:6379`，可通过 `REZE_REDIS_URL` 指定。
- `-check` 检查配置和存储连通性。Webhook 默认监听 `:8080`，可通过 `-listen` 修改。
- `scripts/go-smoke.py` 在隔离的 MySQL、Redis 和模拟 Telegram 上验收两个接收模式。具体参数见脚本的 `--help`。烟测会新建测试数据库。
