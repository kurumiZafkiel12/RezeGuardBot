# RezeGuardBot 蕾塞群管机器人(v2.0)

> 💥 把垃圾消息,炸得干干净净。

基于 Spring Boot + TelegramBots 的多功能 Telegram 群管理机器人,聚焦两大方向:**AI 审核升级** 与 **反垃圾/入群验证强化**。

> 命名由来:蕾塞——电锯人中的原子弹恶魔;本 bot 专职炸广告、炸博彩、炸垃圾消息。

## 一、AI 审核升级

### 1. 多供应商可配置(OpenAI 兼容)
- `config.json` 核心字段:

| 字段 | 说明 | 默认值 |
|---|---|---|
| `openAIApiHost` | 文本审核 API 地址(OpenAI 兼容,客户端自动追加 `v1/chat/completions`) | `https://api.deepseek.com/` |
| `openAIModel` | 文本审核模型(原版已有) | `deepseek-v4-flash` |
| `openAIApiKey` | key 数组,多 key 自动轮换(原版已有) | — |
| `aiMaxInputLen` | 送审文本最大长度 | `500`(原版硬编码 200) |
| `aiPromptFile` | 外置审核规则提示词文件路径(可选)。文件只放"规则"部分,JSON 输出契约由程序固定拼接,不怕改坏 | 内置 |
| `visionApiUrl` | **图片审核完整端点 URL**(OpenAI 兼容 chat/completions,支持 GLM /v4 这类非 v1 路径) | `https://open.bigmodel.cn/api/paas/v4/chat/completions` |
| `visionApiKey` | 视觉模型 key 数组(留空则复用 `openAIApiKey`) | — |
| `visionModel` | 视觉模型 | `glm-4v-flash`(免费) |

- 环境变量同名大写可覆盖(`OPENAI_API_HOST`/`VISION_MODEL` 等)。
- `thinking` 字段仅对 DeepSeek 发送,GLM/Ollama 不会再收到未知字段。

### 2. 多模态图片审核(替代 Google Vision)
- 媒体消息(照片/文件/贴纸/视频/圆视频/**GIF 动图**)的缩略图直接发给视觉模型判定,**不再需要 GCP 绑卡**。
- caption 一并送审;输出与文本链同一契约 `{spamChance, spamReason}`,处罚逻辑(删消息+spoiler 原因+计数)完全一致。
- 模型调用失败按 fail-open 处理(放行 + 日志),限流器控制并发。
- `google-cloud-vision` 依赖与 `googleServiceAccount` 配置已不再被使用,可留空。

### 3. 审核闭环补齐
- **管理员豁免**:管理员发言不再触发 AI 审核(关键词规则仍然生效)。
- **限流**:全局并发 4 路 + 每用户 1 秒冷却,群多时不会打爆模型供应商。
- **审计日志**:`auditlog` 表记录所有处罚动作(AI 删消息/违规上限/刷屏处罚/申诉),保留 30 天每日自动清理。
- **申诉按钮**:AI 处罚通知自带 `🛡️申请人工申诉` 按钮 → 群内生成管理员裁决消息 → 管理员点同意即解禁**并清零违规计数**(修复了原版申诉解禁后计数不清零的 bug)。

## 二、反垃圾强化

### 1. 刷屏阶梯禁言()
- 原"只删消息"升级为按 `botrecord.floodCount` 递增:
  - 第 1 次:删消息 + 警告
  - 第 2 次:删消息 + 禁言 10 分钟
  - 第 3 次:删消息 + 禁言 1 小时
  - 第 4 次起:删消息 + 永久禁言
- 通知会显示"累计第 N 次触发,本次处罚:xxx"。

### 2. Anti-Raid 防轰炸
- 开关:`群设置 → 🛡️深度防护设置 → 🚨Anti-Raid`,参数默认 `60,5`(秒,人数)。
- 触发后:自动创建**审批制邀请链接**、告警提示管理员、30 分钟内新成员直接限制发言等待审批;管理员点 `🔓解除Anti-Raid` 一键恢复。

### 3. 跨群联动封禁 + CAS 公库
- 开关:`🛡️深度防护设置 → 🔗跨群联动封禁`。
- 开启后:本群 AI 违规≥5 永禁 / 刷屏阶梯永禁 会写入 `globalban` 表;其他开启此开关的群在**入群时前置检查**,命中自动封禁。
- `🧨CAS公库检查`:入群时查询 [api.cas.chat](https://cas.chat) 公共广告号黑名单(带内存缓存),命中自动封禁。

## 三、入群验证强化

### 1. emoji 点击验证(新模式,渐进式)
- 验证模式新增 `emoji`:私聊发 3×3 表情键盘,点击唯一正确表情即通过;点错两次或超时才禁言。
- **渐进式策略**:入群**不再立即禁言**;验证前发言会被删消息并升级禁言。计算型/关注频道型保持原有立即禁言逻辑。
- 按钮回调只携带"会话+位置索引",不携带答案,无法抓包绕过。

### 2. 技术债修复
- `CaptchaManager` 原 O(n) 全表遍历反查改为 O(1) 二级索引。
- 多群并发验证以最新会话为准,不再互相随机覆盖。

## 四、部署

### 全新部署
1. 导入 `config/bot.sql`(已包含全部新表/新列)
2. `config.json` 参考上表补齐 AI 字段(视觉模型推荐免费的 `glm-4v-flash`,到 [智谱开放平台](https://open.bigmodel.cn) 领 key)
3. `docker-compose up -d`

### 存量升级
执行 `config/migration_v2.0.sql`(幂等,可重复执行),再替换 jar/镜像。

### 本机开发(Windows 便携版方案,本项目实际使用)
```
.tools/jdk-17.0.21.1+2/bin/java    # JDK 17
.tools/apache-maven-3.9.9/bin/mvn  # Maven
.tools/mysql-8.0.37-winx64         # MySQL(免安装)
.tools/Redis-x64-5.0.14.1          # Redis(免安装)
```
初始化 MySQL:
```
.tools/mysql-8.0.37-winx64/bin/mysqld --initialize-insecure --datadir=... --console
.tools/mysql-8.0.37-winx64/bin/mysqld --datadir=...
mysql -uroot -e "CREATE DATABASE bot; USE bot; SOURCE config/bot.sql;"
```
启动 bot(需能直连 api.telegram.org,不通则加 `-Dhttps.proxyHost=... -Dhttps.proxyPort=...`):
```
mvn package -DskipTests
java -jar target/reze-guard-bot-*.jar   # config.json 放运行目录
```

## 五、配置文件完整示例(新增部分)
```json
{
  "botConfig": { "mode": "longPolling", "name": "your_bot", "token": "123:ABC", "path": "" },
  "groupLimit": { "status": "close", "whiteList": ["", ""] },
  "openAIApiKey": ["sk-xxx"],
  "openAIModel": "deepseek-chat",
  "openAIApiHost": "https://api.deepseek.com/",
  "aiMaxInputLen": 500,
  "aiPromptFile": "",
  "visionApiUrl": "https://open.bigmodel.cn/api/paas/v4/chat/completions",
  "visionApiKey": ["your-zhipu-key"],
  "visionModel": "glm-4v-flash",
  "api-server": "",
  "googleServiceAccount": { }
}
```

## 六、后续 TODO(P2)
- 验证状态落库,bot 重启后恢复验证中的会话
- 群级 AI 阈值(当前 spamChance>=6 全局硬编码)
- 关键字规则匹配支持繁简中文自动互转
- 语音消息转写审核(多模态模型可直接听)
- Web 管理面板(审计日志可视化)
