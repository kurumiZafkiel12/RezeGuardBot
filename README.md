<div align="center">
<img src="assets/icon.svg" width="96" alt="RezeGuardBot icon">

# RezeGuardBot

**面向 Telegram 群组的 Go 群管与反垃圾机器人**

[![License: GPL-3.0](https://img.shields.io/badge/License-GPL--3.0-blue.svg)](LICENSE) ![Go](https://img.shields.io/badge/Go-00ADD8) [![Release](https://img.shields.io/github/v/release/kurumiZafkiel12/RezeGuardBot)](https://github.com/kurumiZafkiel12/RezeGuardBot/releases)
</div>

RezeGuardBot 是一个用 Go 编写、基于 [telego](https://github.com/mymmrac/telego) 的 Telegram 群组管理与反垃圾机器人。它把入群验证、中文黑灰产广告拦截、内容锁、夜间静默、处罚申诉和私聊可视化管理面板做成一套完整闭环：广告号进群先过验证，混进来发广告会被自动删消息、记警告、禁言乃至封禁；误判了管理员能在私聊里一键撤销，成员也能走申诉流程。（项目名 Reze 取自《电锯人》的蕾塞。）

本项目由早期的 Java 版重写为 Go 版，兼容已有 MySQL 8 群配置与审计表、旧临时封禁和现有配置，老群迁移过来不用推倒重来。

## 功能

### 入群验证

新成员入群先临时禁言，验证通过自动解禁，可在私聊面板里按群选择验证方式：

- **算术 / 渐进表情 / 关注频道**：90 秒窗口，超时转为永久禁言并附「🛡️ 申诉」按钮；发题失败自动回滚解禁，不会误伤真人。
- **高防图片验证（`highDefense`）**：验证码图片下直接点选 6 位数字答案（6 个选项、3 次容错），入群起 120 秒严格计时，未完成自动封禁并附申诉入口。
- **私聊按钮验证（`privateButton`）**：优先私聊推送一键验证按钮，群内零消息；成员没启动过 Bot 时，群内只发一条仅本人有效的跳转按钮，通过或超时自动清理。
- **私聊跳转验证**：算术、表情、关注频道、混合随机都可以转移到私聊作答，群里只留一条跳转按钮，不刷屏。
- **混合验证**：多选验证方式池，新成员入群随机抽一种出题。
- **手动复核 `/reverify`**：对可疑潜伏广告号单独发起二次验证，期间禁言，24 小时未完成自动移出群组（不永封）。即使本群没开自动入群验证也能独立使用。
- **管理员直接通过**：所有验证卡片底部都有「👮 管理员直接通过」按钮，门外入群申请也能在私聊待办中心一键批准。
- 私聊 `/preview` 可先体验算术、表情、关注频道和高防图片四种验证长什么样。

### 反广告与反垃圾

- **中文黑灰产反混淆引擎**：多层归一化剥离零宽字符、组合删除线与穿插标点，折叠繁简与形近字（如 `曰入→日入`），还原谐音与偏旁拆字（如 `吱富宝/zfb→支付宝`、`薇信→微信`、`支亻寸宝`），并识别「日入伍仟」式收益承诺句式、「有支付宝/银行卡就能做」式账号变现诱导和收租实名号黑产。内置高危广告词库 60+ 条。
- **低误杀的外链策略**：普通官网、论坛、文档、博客正常放行，只精准拦截 Telegram 拉人链、短链跳转、裸 IP、高危垃圾后缀和带引流/返利词的外链；常见技术与官方域名内置白名单。需要严格禁全部外链时，可在内容锁里单独开启。
- **多形态拦截**：密集自定义表情、内联 Bot（`via_bot`）、外链按钮、跨群引用、Story 分享、矩阵重复广告、语种策略等都有对应判定，且都要求与引流意图组合命中才处罚，日常聊天、@好友闲聊、外语短句交流不会被误伤。
- **处罚阶梯**：仅删消息 → 删+记警告 → 删+禁言 1 小时 → 删+封禁，可按群配置；警告累计满阈值自动执行处罚。自动删消息会发一条 15 秒自毁提示说明命中原因，不再静默删。
- **规则试跑**：私聊粘贴样本文字，零副作用查看命中的全部规则与拟执行动作，调规则前先演练。

### 群管理

- **成员执法**：`/mute`、`/ban`、`/tempban`、`/unmute`、`/unban`、`/kick`、`/info`，回复目标消息或指定用户 ID 即可，时长接受分钟数或 `30m`、`2h`、`1d`；支持 @ 成员列表点选定位无用户名成员。
- **警告阶梯**：`/warn`、`/unwarn`、`/warns`，处罚确认成功后才清零计数。
- **发言与内容**：`/lockall`、`/unlockall` 全员禁言与解除，`/slowmode` 慢速模式，`/files`、`/bansticker` 附件与贴纸控制，`/cleanup` 与 `/purge` 清理消息（单次最多 100 条）。
- **内容锁与新人保护**：禁转发、禁媒体、禁外链等内容锁，以及新人冷启动保护（入群后一段时间内限制媒体）。
- **夜间静默**：`/nightmode` 按北京时间定时锁群/解锁；手动 `/lockall` 与夜间锁严格区分，夜间调度绝不会误解除管理员的手动禁言。
- **治理设置**：`/governance` 设置日志频道、域名白名单、链接与矩阵广告策略；`/rule` 管理本地文字规则；`/trust`、`/untrust` 信任名单；`/dryrun` 试运行。
- **社区功能**：`/community` 配置入群审批、Bio 过滤和欢迎语；`/rules` 群规，`/notes` 资料，`/zombies` 私聊返回待人工复核的注销账号名单。
- **配置复制**：`/exportcfg` 导出、`/copycfg` 跨群复制配置（单事务原子写入，失败全量回滚）。

### 举报、申诉与通知

- 开启 `/reportmode on` 后，成员回复消息发 `/report` 或 `@admin` 即可举报；管理员在私聊待办中心集中裁决积压的申诉与举报。
- 每次自动禁言/封禁都会私信通知群主与管理员，附被删原消息摘要和「↩️ 撤销此处罚」按钮，误判一眼能看出来、一键能解除；群主也能从日志频道撤销处罚。
- 成员被处罚后可点「🛡️ 申诉」按钮申诉，裁决结果会同步更新群内处罚提示卡片；成员私聊 `/me` 可查看自己的处罚、到期时间与申诉进度。

### 私聊管理面板

管理员不用在群里敲一串命令：私聊 `/setbot` 直达可视化面板，覆盖「我的管理群组」「群组总览」「入群验证设置」「反垃圾与内容治理」「防广告与内容锁」「欢迎语/群规/日志」等页面，权限实时核验，设置项点按钮、发文字即可完成（随时 `/cancel` 取消）。面板单条防刷屏，打开新面板自动删除旧菜单。启动时还会按私聊、群成员、群管理员三套作用域自动注册 Telegram `/` 命令菜单。

另有「🩺 权限与投递自检」，一键核验 Bot 在本群的删消息、限制成员、邀请审批与日志频道发布权限。

## 使用

把 Bot 拉进群并授予管理员权限（至少需要删消息与限制成员），然后私聊 Bot 发送 `/setbot` 打开管理面板，按群开启需要的验证与反广告功能即可。群内常用命令：

| 类别 | 命令 |
| --- | --- |
| 成员执法 | `/mute` `/ban` `/tempban` `/unmute` `/unban` `/kick` `/info` |
| 警告 | `/warn` `/unwarn` `/warns` |
| 发言与内容 | `/lockall` `/unlockall` `/slowmode` `/files` `/cleanup` `/purge` `/bansticker` |
| 验证 | `/verification` `/reverify`（别名 `/verify`）`/preview` |
| 治理与社区 | `/governance` `/rule` `/community` `/rules` `/notes` `/zombies` `/nightmode` |
| 举报与配置 | `/reportmode` `/report` `/exportcfg` `/copycfg` `/trust` `/untrust` `/dryrun` |
| 面板与自查 | `/setbot` `/start` `/help` `/me` |

普通成员误触管理命令会被静默忽略，不刷屏；缺少对应子权限的管理员会收到 15 秒自毁的具体指引。

## 部署

### 构建

需要 Go 1.27.4 或更新的兼容版本：

```bash
go test ./...
go build ./cmd/rezeguardbot
./rezeguardbot -version
```

支持 Long Polling 与 Webhook 两种接收模式（Webhook 默认监听 `:8080`，可用 `-listen` 修改），也有 Docker 单进程镜像与 Compose 部署。VPS 上可用 `scripts/upgrade.sh` 安全升级（支持 `main` 或精确 SHA，自动备份配置/MySQL/Redis，升级前执行 `-check` 预检）。

### 配置

- `-config` 指定配置文件（兼容旧格式 `config.json`），默认读取当前目录，也可用环境变量 `REZE_CONFIG`；Webhook 密钥从旧配置或 `REZE_WEBHOOK_SECRET` 读取。
- MySQL 连接读取 `REZE_MYSQL_DSN`，或沿用旧 Java 版的 `SPRING_DATASOURCE_*`。Go 版会在已有库上增加所需表及迁移标记；隔离空库可导入 `config/bot.sql`，已有库沿用原库及数据卷。
- Redis 默认连接 `redis:6379`，可用 `REZE_REDIS_URL` 指定；入群审批（CAS）使用 `REZE_CAS_API_KEY`。
- `-check` 可在正式启动前检查配置与存储连通性。
- Compose 保留原容器服务名、MySQL 与 Redis 数据卷名及宿主配置路径；从 Java 版切换时让 Go 与 Java 分时使用同一个 Bot，仅重建 Bot 服务。MySQL 凭据由部署方通过环境变量注入。
- `scripts/go-smoke.py` 可用隔离 MySQL、Redis 和模拟 Telegram/CAS 验收两种接收模式，参数见 `--help`（烟测会新建测试数据库）。

## 更新日志

每个版本的详细变更见 [CHANGELOG.md](CHANGELOG.md) 与 [Releases](https://github.com/kurumiZafkiel12/RezeGuardBot/releases)。

## 许可证

GPL-3.0，见 [LICENSE](LICENSE)。
