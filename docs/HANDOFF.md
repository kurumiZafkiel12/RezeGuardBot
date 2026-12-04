# WIP 交接：不可合并、不可部署

- 记录：Hermes / 2026-11-30 JST；本轮仅交接文档与远端状态同步，不修改业务。
- 接手实际源码：`d87f5ed488c3e33530b0296049d07e9a05121807`，分支 `feature/stability-callback-guards`；原开发基线 `0fc0e226749b0297e8c8ceb4dbfd61821839b711`。
- PR：https://github.com/kurumiZafkiel12/RezeGuardBot/pull/1 ，base `dev`。接手时已存在且非 draft；本轮转为 Draft WIP，禁止合并/部署。无需重复建 PR。

## 当前事实与旧交接的差异

接手实际工作树干净，三批源码及后续复审修复已提交且已推送为上述 d87f5ed；不是仍有 109 项测试的未提交状态。不得覆盖该提交或把其中业务修复算作本轮实施。

旧独立审查结论 FAILED，禁止据离线绿灯宣布可发布。两个原阻塞必须由后续独立复审明确关闭：
1. `AntiFlood.change()` 开启时 `5` / `5,` 曾写入 open，运行消费者 split 索引 1 崩溃。当前源码已见开启前 `validSetting` 门禁、关闭不受门禁限制；需复审其运行时/历史数据边界。
2. `ReplyLegal.validateRule("x===del=x=2")` 曾通过而 `KeywordsFormat` 解析首段操作异常，坏规则先落库。当前源码已见从第 0 段开始校验；需独立确认校验与消费一致及真实 handler 回归。

因此不能继续将“未修代码”当作当前已证实事实，也不能把现有修复与新增测试当作独立审查放行。本轮不出具新的审查通过结论。[后续修复记录](private-management-review-fixes.md) 为既有实现者记录，其 RED 历史未由本轮重造。

## 用户决定与实施分层

用户已明确 1A/2A，不再重复询问：
- 90 秒首次截止，失败按 15/30/60 秒最多三次重试；耗尽保留会话、允许验证并记录日志。
- 切群发新菜单、尽量移除旧按钮；清理失败也必须拒绝旧按钮。

旧交接时二者是“已决策但未完全实现”（耗尽日志/旧按钮清理待做）；当前 d87f5ed 已见 WARN 日志与 `clearOldKeyboard`，本轮离线执行也产生耗尽 WARN。实现已有补充，但真实 Telegram 端到端未验收，不能写成全部交付完成。

三批范围：申诉解禁失败/实时目标群权限/设置门禁/旧 emoji 超时；新菜单防迟到串群、发送失败注销与 ManagementMenu；规则/防刷屏/定时页面及输入校验。详见 [第二批](private-management-batch2.md)、[第三批](private-management-batch3.md)。

## 本轮验证

```bash
cd C:/hermes/RezeGuardBot
git status --short --branch
git fetch origin
bash C:/Users/kurumizafkiel/AppData/Local/hermes/cache/scratch/reze-tools/test.sh -o test
```

本轮真实执行 exit 0；2026-11-30T00:52:54+09:00 完成：135 tests、0 failures、0 errors、0 skipped，BUILD SUCCESS。测试网络/数据库边界为 mock；有既有 Maven relocation 和故障注入 WARN。覆盖率未知。未连接真实 Telegram、未启动 Bot、未部署，不宣称 CI 绿灯。

## 保留缺口与接手顺序

1. 先独立复审上述两个原阻塞与后续修复，再决定是否解除 draft；当前不可合并。
2. 申诉 DB 清计数 boolean 忽略、旧 HTML 页未全转义、调度失败事务/删除缓存回滚/settingtimestamp 边界仍待处理；旧 UI 未全面统一。
3. AyuGram 仅测试群与 RezeGuardBot 私聊验收；普通成员重新入群完成原 90 秒验证，从通过提示起等满 90 秒再发言。不得用高防模式替代。验收旧菜单失效、切群、撤权、保存失败与重试。
4. 图片 AI 不恢复；保留文字/媒体说明，私聊优先，不做 Web，不改观察范围与存储。撤回的大分析报告不恢复，真实 coverage 未知。
5. 部署不在本轮授权：以后由用户 Netcatty 在 `/opt/RezeGuardBot` 操作，配置 `/home/rezeguardbotconf`；先备份配置/MySQL/Redis，只重建 Bot，不索取或提交真实配置、备份、密钥。

共享交接入口：https://github.com/kurumiZafkiel12/AI-Workspace/tree/main/projects/rezeguardbot 。以最新报告与状态为准，保留旧报告作为历史，不冒充当前状态。
