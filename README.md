<div align="center">
<img src="assets/icon.svg" width="96" alt="RezeGuardBot icon">

# RezeGuardBot

**面向 Telegram 群组的 Go 群管与反垃圾机器人**

[![License: GPL-3.0](https://img.shields.io/badge/License-GPL--3.0-blue.svg)](LICENSE) ![Go](https://img.shields.io/badge/Go-00ADD8) [![Release](https://img.shields.io/github/v/release/kurumiZafkiel12/RezeGuardBot)](https://github.com/kurumiZafkiel12/RezeGuardBot/releases)
</div>

使用 [telego](https://github.com/mymmrac/telego) 构建。

## 使用

- 群内可通过 `/mute`、`/ban`、`/tempban`、`/unmute`、`/unban`、`/kick`、`/info` 管理成员。可回复目标消息或指定用户 ID。时长接受分钟数或 `30m`、`2h`、`1d`。
- `/lockall`、`/unlockall`、`/slowmode`、`/files`、`/cleanup`、`/bansticker` 管理发言与内容。 `/governance` 设置日志频道、域名白名单、链接、矩阵重复广告及语种策略。 `/rule` 管理文字规则。
- 开启 `/reportmode on` 后，回复成员消息发送 `/report` 或 `@admin`。管理员可在申诉或举报卡片内裁决。群主可从日志频道撤销对应处罚。
- `/community` 配置入群审批、Bio 过滤和欢迎语。 `/rules` 提供群规，`/notes` 管理资料，`/zombies` 私聊返回待人工复核的账号名单。
- 私聊 `/preview` 可体验算术、表情、关注频道和高防图片键盘。群管理员可用 `/verification compute|emoji|joinChannel|highDefense|off` 选择正式验证方式。

## 构建与旧配置

需要 Go 1.27.4 或更新的兼容版本。运行 `go test ./...`，用 `go build ./cmd/rezeguardbot` 构建单个二进制。使用 `-version` 查询版本。

- `-config` 兼容旧格式的 `config.json`。默认读取当前目录下的文件，也可用 `REZE_CONFIG`。Webhook 密钥从旧配置或 `REZE_WEBHOOK_SECRET` 读取。
- MySQL 连接读取 `REZE_MYSQL_DSN` 或原有 `SPRING_DATASOURCE_*`。Go 在已有库上增加所需表及迁移标记。隔离空库可导入 `config/bot.sql`；已有库沿用原库及数据卷。
- Redis 默认连接 `redis:6379`，可通过 `REZE_REDIS_URL` 指定。入群审批使用 `REZE_CAS_API_KEY`。
- `-check` 检查配置和存储连通性。Webhook 默认监听 `:8080`，可通过 `-listen` 修改。
- Compose 保留原容器服务名、MySQL 和 Redis 数据卷名及宿主配置路径。切换时让 Go 与 Java 分时使用同一个 Bot，仅重建 Bot 服务。MySQL 凭据由部署方提供，通过环境变量注入。
- `scripts/go-smoke.py` 用隔离 MySQL、Redis 和模拟 Telegram/CAS 验收两个接收模式。参数见 `--help`。烟测会新建测试数据库。

## 许可证

GPL-3.0，见 [LICENSE](LICENSE)。
