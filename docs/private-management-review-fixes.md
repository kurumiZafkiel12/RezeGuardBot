# 独立审查修复证据

本轮在现有三批未提交改动上增量修复；不提交、不推送、不部署、不连接 Telegram 或真实数据库。

## 阻塞项

- 防刷屏开启：`AntiFlood.change` 在写入 `open` 前验证完整正整数二元配置，与时间/条数页面共用验证。`5`、`5,`、零值、非数字不得写库；损坏配置仍允许关闭。
  - RED：`PrivateManagementBatch3Test` 27 项中 5 项失败，真实 callback 调用 `updateSelectiveByChatId`，违反 never 断言。
  - GREEN：同一组 27 项通过。
- 规则：`KeywordsFormat` 会消费所有 `&&` 段，包含首段。校验也必须检查所有段的 `del=` / `welcome=` / `intoGroupBan=` / `crontab=`，不能只校验后续段或最后一段。
  - RED：6 个输入经真实 `AddAutoReplyRule.addNewRule` 到达写库调用，包括 `x===del=x=2`、首段 welcome 非数字/溢出、首段 crontab、中间损坏 crontab。
  - GREEN：输入在写库前拒绝；合法首段 del/welcome 继续兼容，普通文本和非保留前缀等号消息继续兼容。保留现有消费语义，未将首段擅自改为纯文本。

## 用户确认行为

- 1A：保留 90 秒初始期限及最多 15/30/60 秒三次重试；耗尽保留验证会话。补充 WARN，仅记录 chatId/userId/messageId、重试次数及会话保留，不记录消息正文、答案或异常文本/堆栈。
  - RED：false 返回和 Telegram 异常两路均缺少日志（期望 1，实际 0）。GREEN：两路均有单条安全日志，会话仍在。
- 2A：新菜单成功发送并激活后，尽力用空 keyboard 清理旧设置消息。清理异常不回滚新菜单、不恢复旧菜单权限。
  - RED：真实 `BotHelper.handleCallbackQuery` 两路均未发清理请求（期望 1，实际 0）。GREEN：清理成功/异常均尝试指定旧消息，旧按钮不能执行、新按钮可执行。

## 验证及边界

命令：`bash C:/Users/kurumizafkiel/AppData/Local/hermes/cache/scratch/reze-tools/test.sh -o test`

上一轮结果：125 项通过。本轮基线 `0fc0e22`，保留三个批次的未提交改动；独立补测发现两项门禁的剩余边界及列表返回问题。

| 补测范围 | 修复前证据 | 最终行为 |
| --- | --- | --- |
| 防刷屏开启 | `1,5`、`21,5`、`5,21`、`999999999,5` 均触发不应发生的写库 | 两项均须来自原菜单 2–10、12、15、20；与阈值编辑按钮共用同一判定。不写默认值，关闭仍允许。 |
| 规则首段 | 首段缺按钮目标、缺标题、相对 photo/video 均到达写库 | 首段也按实际按钮行/列/分隔符、媒体规则校验；合法按钮、媒体、普通文本、del/welcome、旧定时格式有兼容用例。 |
| 群列表与迟到回调 | 返回列表失败后旧活动 ID 仍为 7；成功切群后没有清理列表消息 | 设置权限与首页/列表导航分开记；先失效，成功渲染才登记。旧列表上的迟到翻页或选群不再替换新设置。仅清理已登记的旧设置/列表消息，不删除消息；新菜单发送失败也尽力清理。 |

增量 RED：两组定向测试合计 52 项，10 个断言失败；单独追加的新菜单发送失败用例预期清理 `[7]`，实际 `[]`。原始截断、首段 del/welcome/crontab 与日志缺失的 RED 由上面的前一轮记录提供，本轮开始时那些修复已在工作树中，未回退重造 RED。

最终完整离线执行：**135 tests，0 failures，0 errors，0 skipped，BUILD SUCCESS**。`target/surefire-reports/` 下的 `TEST-top.rezeguard.handleService.PrivateManagementBatch3Test.xml`（42 项）、`TEST-top.rezeguard.handleService.PrivateManagementFlowTest.xml`（10 项）、`TEST-top.rezeguard.utils.VerificationTimeoutTest.xml`（7 项）可逐例复审。列表回归走真实 `BotHelper` 和 `CommonCallBack.aiOption`，断言旧消息无写入、新消息仅写 B。超时测试逐次核对 90/15/30/60 秒调度、耗尽不通知及会话保留。`git diff --check` 通过。

测试调用真实 handler，网络/数据库边界为 mock，不代表真实 Telegram 集成测试。保留既有 Maven relocation / deprecated / unchecked 提示及预期异常分支日志。未修改观察模式、验证模式或持久化；申诉 DB 清零确认与旧 HTML 转义不扩范围。等待父代理独立复审。
