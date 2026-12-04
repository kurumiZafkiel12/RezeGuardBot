# Changelog

## 0.0.2

- 恢复适配 Go 版的 VPS 安全升级脚本 `scripts/upgrade.sh`（支持 `main` 或精确 SHA、自动备份配置/MySQL/Redis、自动从运行中 MySQL 容器同步 `MYSQL_ROOT_PASSWORD` 到 `600` 权限 `.env`、升级前执行 `-check` 预检），并补充 `.env.example` 与 `/.env` 忽略规则。
- 修复 `confirmTimeoutUpdate` 漏判 `emoji` / `joinChannel` 普通 90 秒验证模式的延迟回补问题。
- 补齐私聊 `/start` 交互按钮（一键拉群直授管理员、验证预览入口）与群管命令 `/trust`、`/untrust`、`/dryrun`。
- 管理员裁决申诉后，联动清空该案在所有管理员私聊与日志频道已投递申诉卡片的按钮。

## 0.0.1

- 首个 Go 版本，支持 Long Polling、Webhook 和 Docker 单进程镜像。
- 提供群管执法、附件和贴纸控制、日志撤销、举报与申诉、链接白名单、矩阵广告拦截、入群审批、Bio 检查、欢迎语、群规、资料和注销账号扫描。
- 私聊可预览算术、渐进表情、关联频道和图片键盘验证。普通验证超时后确认永久禁言并发通知，高防挑战超时保留临时限制。
- 兼容已有 MySQL 8 群配置和审计表、审计游标、旧临时封禁，以及现有配置与 Redis 接口。
