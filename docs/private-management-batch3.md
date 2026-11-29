# 第三批：规则、防刷屏和定时消息的有限纵向改进

## 工作范围和保留项

仓库 `C:/hermes/RezeGuardBot`。保留前两批所有未提交改动，未 reset/stash、未提交/push，未写 AI-Workspace。未启动 Bot、未访问 Telegram/MySQL、未读取真实配置或索取密钥。

实际统一页面：规则主菜单、添加规则输入提示、查找删除输入提示及返回/删除成功提示；防刷屏主页、开关、时间和条数选择；定时消息开关结果页。共用 ManagementMenu 的转义群名/群 ID，中文状态及原 callback 导航。未声称所有历史页面完成。

## 实证修复与 RED/GREEN

`PrivateManagementBatch3Test` 使用真实 BotHelper 回调分发、真实页面 handler、SendContent 和内存会话；仅 Telegram/数据库边界 mock。新增规则保存失败用例直接执行真实 AddAutoReplyRule 和 ReplyLegal。

1. 非法 flood callback（0、负数、超长数、HTML、空值、21）原来进入数据库更新：6 个 RED（NeverWantedButInvoked），修复后 6 GREEN。新值仅接受原菜单的 2/3/4/5/6/7/8/9/10/12/15/20，旧 callback 名称不变。
2. 防刷屏 7 条页面路径原群名未转义、没有中文状态/保存失败反馈：7 RED，修复后通过。保存后读回数据库状态，不把失败显示成新阈值。
3. 定时开关更新失败原来把缓存 crontabFlag 写成空串且无反馈：1 RED，修复后保留读回状态并显示保存失败。
4. 规则菜单往返原来没有转义统一身份；查找删除的 backToAutoReply 没清删除输入模式：纵向流程 RED 后 GREEN。修复仅在该返回回调清理删除状态，保留原 callback。
5. 新规则数据库更新返回 false 时原来没有任何回复：1 RED（WantedButNotInvoked），现在明确“保存失败、规则尚未添加”，带返回按钮并发布新活动菜单消息 ID，不发送成功预览。
6. 防刷屏已有配置为空、单值、缺末值时原来抛数组越界，非数值仍可写入：3 异常和 1 断言失败的 RED；现在提示配置无效并拒绝写入，不猜测默认配置或修复真实数据库。

`ReplyLegalTest`：15 个执行，其中 9 个新增非法输入原本被接受（RED），其余为原有正则拒绝及有效输入兼容性基线。修复后全部 GREEN：
- 保留正则编译校验；拒绝空正则和尾部空条件。
- 定时操作检查受支持的任务名、非空正文、非负 int 秒数（拒绝非数值/溢出）。
- del 必须有 x/y 两个时间值，符合实际 KeywordsFormat 消费格式；welcome/intoGroupBan 时间做非负 int 检查。
- 不宣称已处理正则复杂度/ReDoS、全部旧语法组合或全部时区校验。

## 最终离线验证

```bash
bash C:/Users/kurumizafkiel/AppData/Local/hermes/cache/scratch/reze-tools/test.sh -o test
git diff --check
```

实际结果：**109 tests，0 failures，0 errors，0 skipped，BUILD SUCCESS**；diff --check 无输出、通过。新增两个测试类分别 20 和 15 个执行。

最终完整日志：`C:/Users/kurumizafkiel/AppData/Local/hermes/cache/scratch/reze-batch3-full.log`。
Surefire 明细：`target/surefire-reports/`。

测试日志仍有既有 MySQL Maven 坐标迁移 warning、弃用/unchecked 编译提示及故障注入产生的 WARN 堆栈；不能称为零告警。前两批及公开验证路由测试均保留并通过。

## 边界及待验收

- 尚未统一规则文件导出、搜索结果列表、无效规则输入回复的旧 UI，以及全部夜间定时/其他设置页。
- 尚未完善规则新增成功后的预览失败、数据库异常（区别于返回 false）、调度器失败后的事务恢复、规则删除数据库失败与缓存回滚。这些不能由当前测试证明正确。
- 当前旧规则添加仍受 settingtimestamp 分支控制；未改变 15 分钟机制。损坏的历史 flood 配置只拒绝编辑并提示维护者，未提供自动修复，也未改群内运行时消费者。
- 本批没有更改验证模式、90 秒旧验证、高防/MySQL 恢复/观察模式、媒体说明文字审核，没有图片 AI。
- 真实验收仅应在用户通过 Netcatty 部署后，以 AyuGram 测试群和 Bot 私聊执行：规则添加/返回/查找删除返回，防刷屏开关/阈值保存/返回，定时消息开关；核对群名含特殊字符、群 ID、持久化读回状态、旧菜单失效与撤权拒绝。尚未执行在线验收。
