<div align="center">

<img src="docs/assets/reze.png" width="320" alt="Reze"/>

# RezeGuardBot 蕾塞群管机器人

💥 **把垃圾消息,炸得干干净净。**

`Apache-2.0` · `Java 17` · `Spring Boot 2.7` · `Telegram Bot API 6.9`

一个聚焦 **AI 审核** 与 **反垃圾/入群验证强化** 的多功能 Telegram 群管机器人

---

</div>

> 命名由来:蕾塞——《电锯人》中的原子弹恶魔。
> 本 bot 和她一样:平时温和,看到广告佬、博彩图、垃圾消息时——**轰**。

## 📋 目录

- [✨ 功能总览](#-功能总览)
- [🧠 AI 审核](#-ai-审核)
- [🛡️ 反垃圾强化](#️-反垃圾强化)
- [🧩 入群验证](#-入群验证)
- [🏗️ 架构](#️-架构)
- [🚀 快速开始](#-快速开始)
- [⚙️ 配置说明](#️-配置说明)
- [🎛️ 群内设置](#️-群内设置)
- [❓ FAQ](#-faq)
- [🗺️ 路线图](#️-路线图)
- [📄 License](#-license)

## ✨ 功能总览

| 模块 | 功能 | 一句话说明 |
|---|---|---|
| AI 审核 | 文字审核 | 任意 OpenAI 兼容大模型判定违规,删消息+匿名 spoiler 公示原因 |
| AI 审核 | 图片审核 | 多模态模型直接"看图",色情/博彩截图/二维码/引流图全拦,支持 GIF |
| AI 审核 | 信任机制 | 累计 5 次正常文字判定后免文字 AI 审核，图片继续送审 |
| AI 审核 | 申诉闭环 | 处罚通知自带申诉按钮,管理员裁决后解禁并清零计数 |
| 反垃圾 | 刷屏阶梯禁言 | 警告 → 禁言 10 分钟 → 1 小时 → 永久,逐级升级 |
| 反垃圾 | Anti-Raid | 短时集中进群自动切换审批制邀请链接,管理员一键解除 |
| 反垃圾 | 跨群联动封禁 | 一个群永禁,所有开启联动的群入群即拦 |
| 反垃圾 | CAS 公库检查 | 接入公共广告号黑名单,广告小号进群即封 |
| 入群验证 | emoji 点击验证 | 3×3 表情键盘点一点,防脚本绕过 |
| 入群验证 | 渐进式策略 | 入群不禁言,验证前发言才处罚,减少误伤 |
| 基础 | 关键字规则 | 正则删除/回复/定时消息/夜间禁媒体/词云统计 |
| 基础 | 处罚审计 | 全部处罚动作落库,30 天自动清理 |

## 🧠 AI 审核

### 文字审核

每条群消息(管理员豁免)先过本地正则关键字规则,未命中再送大模型判定。
模型返回 `{spamChance: 0-10, spamReason: "..."}` JSON,`≥6` 判违规。

- **多供应商**:默认 DeepSeek,也可接 GLM / Ollama / SiliconFlow 等任何 OpenAI 兼容端点,改配置即换
- **提示词可外置**:`aiPromptFile` 指向自定义规则文件,JSON 输出契约由程序固定拼接,改提示词不怕改坏
- **限流保护**:文字和图片各有 2 个并发名额，同一用户在同一群的 1 秒冷却分别计算
- **信任机制**:用户累计 5 次正常文字判定后免文字 AI 审核。图片继续审核，正常图片不增加文字信任计数

同一成员在同一群内短时连发的文字、图注和相册照片会合并送审，单批最多 10 条，聚合等待约 1.2–2.4 秒。包含图片的批次由图片模型综合判断。判定违规时尝试删除该批的各条消息，按批记一次违规。过大的媒体或获取不到的文件会记入审核状态。

### 图片审核

- 媒体消息(照片/文件/贴纸/视频/圆视频/**GIF 动图**)的缩略图直接发给视觉模型(如免费的 `glm-4v-flash`),**无需 Google Cloud Vision、无需绑卡**
- caption 文字一并送审;博彩截图里的"上分 contact"文字也能被读出来
- 模型返回与文字链同一套 JSON 契约,处罚逻辑(删消息 + spoiler 公示 + 计数)完全一致
- 视觉模型故障时按 fail-open 处理:放行 + 记日志,绝不误伤

## 🛡️ 反垃圾强化

### 刷屏阶梯禁言

同一用户在设定时间窗(默认 3 秒 5 条,群可调)内超量发言,按 `floodCount` 逐级处罚:

| 第 N 次触发 | 处罚 |
|---|---|
| 1 | 删除窗口内全部消息 + 警告 |
| 2 | 删除 + 禁言 **10 分钟** |
| 3 | 删除 + 禁言 **1 小时** |
| 4 及以上 | 删除 + **永久禁言** |

计数持久化在数据库,重启不清零;管理员不受影响。

### Anti-Raid 防轰炸

开关打开后,若出现「默认 60 秒内 5 人」短时集中进群:

1. 自动生成**审批制邀请链接**(新成员需管理员批准才能加入)
2. 群内告警,未来 30 分钟内新进群成员一律自动限制发言
3. 管理员点击「🔓解除Anti-Raid」一键恢复正常

### 跨群联动封禁 + CAS 公库

- **联动封禁**:开启后,本群产生的永久禁言(AI 违规满 5 次、阶梯禁言到顶)写入全库;其他开启联动的群在**入群事件前置检查**中命中即自动封禁并公示来源
- **CAS 公库**:入群时查询 [api.cas.chat](https://cas.chat) 公共反垃圾名单(带内存缓存),命中自动封禁——广告号惯犯在进群前就有案底

## 🧩 入群验证

群主或已授权的匿名管理员可以按群选择验证模式：

| 模式 | 形式 | 策略 |
|---|---|---|
| `compute` | 算术图片验证码,私聊回复答案 | 入群即禁言,答对/超时前不解 |
| `joinChannel` | 关注关联频道后点"完成验证" | 同上 |
| `emoji`(推荐) | 3×3 表情键盘,点击唯一正确表情 | **渐进式**:入群不禁言;验证前发言会被删除并升级禁言,两次点错或超时才永禁 |
| `highDefense` | 算术图片验证码，私聊回复图片 | 群内仅给出私聊验证入口，未验证首次发言时删消息并禁言 |

高防模式在「群组设置 → 进群验证」中选择「高防图片验证」。它需要超级群组，Bot 需要「删除消息」和「限制成员」权限。新成员入群时，群里只显示一个「去私信验证」入口。未验证首次发言会删消息并临时禁言 10 分钟。验证码和作答回执只在私聊显示。点击入口后，在私聊输入算术结果。只有一个待答验证码时可以直接发数字，同时验证多个群时请回复对应的图片。单张图片有效 2 分钟，每轮最多尝试 5 次，过期可从入口重新领取。

普通入群消息与成员状态事件会合并去重。验证和待解禁状态保存在 MySQL，Bot 启动时自动创建所需表。通过后若 Telegram 暂时无法解除 Bot 写入的限制，会继续重试。临时禁言到期后，如果成员仍未验证，再次发言会继续被拦截。

emoji 模式的按钮回调只携带"会话 + 位置索引",不携带答案,抓包也绕不过;同一用户在多个群同时验证互不干扰。

## 🏗️ 架构

| 层 | 技术 |
|---|---|
| 语言/框架 | Java 17 · Spring Boot 2.7.12 |
| Bot 库 | telegrambots 6.9.7.1(longPolling / webhook 双模式) |
| ORM | MyBatis + MySQL 8 |
| 缓存 | Ehcache(群配置/管理员/用户记录)+ Redis |
| 调度 | Quartz(定时消息/夜间模式)+ Spring TaskScheduler(延时删除/超时链) |
| AI | 任意 OpenAI 兼容端点(文本)+ OpenAI 兼容视觉模型(图片) |

```
Telegram Update
   │
   ├─ 群消息链 ─► 联系人/Bot消息/外群引用拦截 ─► 防flood ─► 渐进验证拦截
   │                                               ├─► 文字: 关键字规则 → AI 文本审核
   │                                               └─► 媒体: 多模态图片审核
   ├─ 事件链  ─► Anti-Raid 统计 ─► 联动封禁/CAS 检查 ─► 入群验证(四种模式)
   └─ 统计链  ─► 词云记录
处罚动作 ─► 删除/禁言/封禁 ─► auditlog 审计 ─► 申诉回调裁决
```

数据表:`groupinfo`(群级配置)· `botrecord`(用户信用:violation/normal/flood 计数)· `globalban`(联动封禁)· `auditlog`(审计日志)

## 🚀 快速开始

### 前置要求

- 通过 Telegram 的 @BotFather 创建机器人，准备 Token，并关闭 Privacy Mode。要从私聊菜单添加 Bot，请同时允许它加入群组。
- 准备文字和图片审核服务的 API 凭据。部署服务器需要能访问 Telegram Bot API 和所选的审核端点。
- Docker Compose 会启动 MySQL 和 Redis。手动部署 JAR 时需自行准备这两个服务。

### Docker 部署（推荐）

在 Linux VPS 上用有权安装软件并运行 Docker 的账户执行以下命令。脚本会检查 Docker、支持 `--wait` 的 Compose 插件、Git 和 Python 3，并同步 `dev` 源码，在 VPS 本地构建 Bot 镜像并启动服务。MySQL 首次初始化数据目录时会导入建表脚本。

```bash
bash <(curl -fsSL https://raw.githubusercontent.com/kurumiZafkiel12/RezeGuardBot/dev/start.sh)
```

在有交互终端时，如果配置文件不存在或 Token 为空，会先询问 Telegram Bot Token 和用户名，再依次询问文字与图片审核配置。用户名不带 `@`，可以留空，Bot 启动时会向 Telegram 获取实际用户名。两路审核的 API 地址、模型名和 Key 可以分别填写，服务商也可以不同。

| 脚本询问项 | `config.json` 字段 | 填法与回车行为 |
|---|---|---|
| ③ 文字审核 API 地址 | `openAIApiHost` | 填 OpenAI 兼容服务的基础地址，客户端会追加 `v1/chat/completions`。无已有值时回车使用 `https://api.deepseek.com/` |
| ④ 文字审核模型名 | `openAIModel` | 填文字服务支持的模型 ID。无已有值时回车使用 `deepseek-v4-flash` |
| ⑤ 文字审核 API Key | `openAIApiKey` | 使用文字端点对应的 Key。有已有 Key 时可回车保留 |
| ⑥ 图片审核 API 地址 | `visionApiUrl` | 填图片服务的完整 Chat Completions URL。无已有值时回车使用 `https://open.bigmodel.cn/api/paas/v4/chat/completions` |
| ⑦ 图片审核模型名 | `visionModel` | 填图片服务支持的视觉模型 ID。无已有值时回车使用 `glm-4v-flash` |
| ⑧ 图片审核 API Key | `visionApiKey` | 填图片端点对应的 Key。回车优先保留已有图片 Key，否则复用文字 Key。只有图片端点也接受文字 Key 时才适用 |

交互完成后，脚本将配置写入 `/home/rezeguardbotconf/config.json`，并构建、启动服务。部署目录为 `/opt/RezeGuardBot`，可从该目录查看 Bot 日志。

```bash
cd /opt/RezeGuardBot
docker compose logs -f reze-guard-bot
```

- 已有配置且 Token 非空时，脚本会保留配置并跳过问答。要更换供应商，编辑 `/home/rezeguardbotconf/config.json` 后重跑安装命令。脚本会等待 MySQL 和 Redis 启动，再重新创建 Bot 容器以读取最新配置。
- 无交互终端且 Token 为空时，脚本仅启动 MySQL 和 Redis。如果 Bot 容器已存在，脚本会将其停止。配置不存在时会生成模板，已有配置会保留。填写 Token 和两路模型配置后重跑安装命令。无法解析的配置会保留，脚本会报错退出。
- 重复执行通过 Git 快进更新。部署目录已有非 Git 文件、仓库有本地修改，或远端和分支不匹配时，脚本会提示处理后重试。MySQL 和 Redis 数据保存在 Compose 数据卷里。

### 手动部署(Jar)

```bash
mvn clean package -DskipTests
java -jar target/reze-guard-bot-2.0.0.jar \
  --spring.datasource.url="jdbc:mysql://127.0.0.1:3306/bot?useSSL=false&serverTimezone=GMT&allowPublicKeyRetrieval=true" \
  --spring.datasource.username=root --spring.datasource.password=你的密码 \
  --spring.redis.host=127.0.0.1
```

> ⚠️ `config.json` 必须放在**启动命令的工作目录**下。

### 存量升级

已部署旧版的数据库执行幂等迁移脚本:`mysql -uroot -p bot < config/migration_v2.0.sql`

## ⚙️ 配置说明

`config.json` 核心字段:

| 字段 | 必填 | 默认值 | 说明 |
|---|---|---|---|
| `botConfig.token` | ✅ | — | BotFather 下发的 bot token |
| `botConfig.mode` | ❌ | `longPolling` | `longPolling` 或 `webhook` |
| `botConfig.name` | ❌ | Telegram 返回的实际用户名 | Bot 启动时会根据 Token 从 Telegram 获取当前用户名 |
| `openAIApiKey` | ✅ | — | 文字审核 key **数组**,多 key 自动轮换 |
| `openAIModel` | ❌ | `deepseek-v4-flash` | 文字审核模型 |
| `openAIApiHost` | ❌ | `https://api.deepseek.com/` | 文字审核的 OpenAI 兼容基础地址，自动追加 `v1/chat/completions` |
| `aiMaxInputLen` | ❌ | `500` | 送审文本最大长度 |
| `aiPromptFile` | ❌ | 内置 | 外置审核规则文件路径,只写"规则"部分 |
| `visionApiUrl` | ❌ | 智谱 `/v4/chat/completions` | 图片审核**完整端点 URL**(兼容非 v1 路径的供应商) |
| `visionApiKey` | ❌ | 交互部署留空时复用文字 Key | 图片审核的 Key 数组，使用图片端点接受的凭据 |
| `visionModel` | ❌ | `glm-4v-flash` | 视觉模型(智谱免费档) |

同名大写环境变量可覆盖配置(`OPENAI_API_HOST` / `VISION_MODEL` / `AI_MAX_INPUT_LEN` / `AI_PROMPT_FILE`)。
`googleServiceAccount` 字段已不再使用,可留空。

### 在 VPS 更换或测试审核 API

```bash
cd /opt/RezeGuardBot
python3 scripts/configure-ai.py
```

选择「更换 API」或「测试现有 API」，再选文字或图片。Key 隐藏输入。文字填基础地址，图片填完整的 Chat Completions URL。测试发送合成文字或生成的测试图片，并检查审核 JSON。输入新 Key 会替换当前服务的 Key 数组。

测试通过并确认后才保存，随后只重建 Bot 容器。若容器设有 `OPENAI_API_HOST`、`DEEPSEEK_MODEL`、`VISION_API_URL` 或 `VISION_MODEL`，环境变量仍优先于文件配置。命令测试使用文件值或本次输入的值。

## 🎛️ 群内设置

私聊发送 `/start` 打开首页。点「添加到群组」可选择目标群，点「管理群组」可打开已绑定的群。群设置子页有返回入口。

首次设置时，群主将 Bot 设为管理员，并授予删除消息和限制成员权限，然后在群内发送 `/setbot`。群内 `/start` 会按当前身份、Bot 权限和绑定状态给出下一步。

```
📝规则设置 ── 关键字删除/回复规则(正则)、定时消息(crontab)
⚙️群组设置 ── 进群验证(四种模式) / 欢迎词 / 昵称违规检测 / 🛡️深度防护
🕐定时发送 ── cron 定时开关
🔮AI 开关  ── aiflag 总开关
🌊防刷屏   ── 开关 + 时间窗/条数调节
💎其他设置 ── 夜间模式 / @管理员举报 / 频道马甲拦截 / 消息清理
```

**🛡️深度防护设置**(二开核心):`🚨Anti-Raid防轰炸` · `🔗跨群联动封禁` · `🧨CAS公库检查` 三个独立开关。

管理命令:`/setbot` 绑定群设置 · `/ban` `/dban` `/unban` 封禁管理 · `/mute` `/unmute` 禁言管理 · `/rank` 每日词云 · 群内 `@admin` 一键召唤管理员。

在私聊打开群设置可查看「审核状态」，包括当前群开关、Bot 的删除权限、模型名，以及本次进程启动后记录的跳过、模型判定和删除结果。该页不显示 API Key 或聊天原文。

群主或匿名管理员可在群里发送 `/testverify`，从按钮进入私聊查看高防验证码预览。预览不创建验证会话，不会禁言、解禁或改动群设置。

## ❓ FAQ

<details>
<summary><b>AI 审核要花多少钱?</b></summary>

文字审核走 DeepSeek,百万 token 按元级计价;用户累计 5 次正常文字判定后免文字 AI 审核——500 人的群一天成本通常不到几分钱。图片审核可用智谱 `glm-4v-flash` 免费档,成本为零。
</details>

<details>
<summary><b>误判了怎么办?</b></summary>

每条 AI 处罚通知都带「🛡️申请人工申诉」按钮,点击后群内生成裁决消息,管理员点「同意」即解禁**并清零违规计数**(不清理会继续被永久禁言闸门拦截)。
</details>

<details>
<summary><b>还需要申请 Google Cloud Vision 吗?</b></summary>

不需要。图片审核已改为多模态模型直接读图,`visionApiUrl` 可指向任何 OpenAI 兼容视觉服务;旧的 `googleServiceAccount` 配置可以删掉。
</details>

<details>
<summary><b>管理员会被 AI 误伤吗?</b></summary>

不会。管理员发言豁免 AI 审核(关键词规则仍然生效);防刷屏、夜间禁媒体等同样对管理员豁免。
</details>

<details>
<summary><b>emoji 验证为什么入群不禁言?</b></summary>

渐进式策略:先假设来的是正常人,给台阶;一旦未验证就发言,立即删消息 + 升级禁言。把"拦错人"的代价从"所有人"降到"行为可疑的人"。
</details>

<details>
<summary><b>CAS 公库是什么?会不会误封?</b></summary>

[api.cas.chat](https://cas.chat) 是跨 bot 共享的滥用人黑名单,只查不改;担心误伤可以只开联动封禁、不开 CAS。
</details>

## 🗺️ 路线图

- [ ] 语音消息转写审核(多模态模型直接听)
- [ ] Web 管理面板(审计日志可视化 / 举报审核)
- [ ] 关键字规则繁简中文自动互转匹配
- [ ] 验证状态落库,bot 重启后恢复验证中的会话
- [ ] 群级 AI 阈值与处罚策略自定义

## 📄 License

[Apache-2.0](LICENSE)
