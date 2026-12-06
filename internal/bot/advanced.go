package bot

import (
	"context"
	"encoding/json"
	"fmt"
	"html"
	"math/rand/v2"
	"regexp"
	"strconv"
	"strings"
	"time"
	"unicode/utf8"

	"github.com/kurumiZafkiel12/RezeGuardBot/internal/storage"
	"github.com/mymmrac/telego"
)

// High-risk built-in Chinese spam/scam/money-laundering phrases (normalized at runtime via normalizeRules/compactRule).
var builtinAdPhrases = []string{
	"日赚", "日结兼职", "在家兼职", "刷单返利", "高薪日结", "稳定出金",
	"代付代收", "跑分上分", "收u出u", "承兑代付", "灰产项目", "偏门暴利",
	"博彩娱乐", "棋牌代理", "外围空降", "同城约炮", "裸聊视频", "办证刻章",
	"代开发票", "查档定位", "社工库", "接码平台", "引流协议", "飞机号批发",
	"小额收款", "大额收款", "无压金", "无押金", "免押金", "车队收款",
	"白资回款", "走账代收", "卡商对接", "盘口直招", "无前期费用", "保底日结",
}

var (
	intentGuide   = regexp.MustCompile(`(?i)(私聊我|私我|私信|加我|联系我|滴滴|点我头像|看我简介|进群领|免费领|加v|加微|vx|whatsapp|telegram|@[a-z][a-z0-9_]{3,})`)
	intentBenefit = regexp.MustCompile(`(?i)(日赚|返利|佣金|高薪|兼职|福利|返现|稳赚|提现|代付|代收|收u|出u|回u|黑u|白资|收款|回款|下发|走账|押金|压金|无套路|无前期|日薪|月入|套现|下款|放码|收码|优惠券|免费资源)`)
)

func detectAdvancedAd(msg *telego.Message, body string) (bool, string) {
	if msg == nil {
		return false, ""
	}
	hasURLButton := false
	if msg.ReplyMarkup != nil {
		for _, row := range msg.ReplyMarkup.InlineKeyboard {
			for _, btn := range row {
				if btn.URL != "" {
					hasURLButton = true
					break
				}
			}
			if hasURLButton {
				break
			}
		}
	}
	if hasURLButton {
		return true, "带外链按钮广告"
	}
	entities := msg.Entities
	if msg.Text == "" {
		entities = msg.CaptionEntities
	}
	customEmojiCount := 0
	for _, e := range entities {
		if e.Type == telego.EntityTypeCustomEmoji {
			customEmojiCount++
		}
	}
	normalized := normalizeRules(body)
	compact := compactRule(normalized)
	hasLinks := len(messageLinks(msg, body)) > 0
	hasAdSignal := hasLinks || intentGuide.MatchString(normalized) || intentBenefit.MatchString(normalized)
	if !hasAdSignal && normalized != "" {
		for _, phrase := range builtinAdPhrases {
			p := normalizeRules(phrase)
			cp := compactRule(p)
			if strings.Contains(normalized, p) || (utf8.RuneCountInString(cp) >= 2 && strings.Contains(compact, cp)) {
				hasAdSignal = true
				break
			}
		}
	}
	if msg.ViaBot != nil && hasAdSignal {
		return true, "第三方内联 Bot 广告"
	}
	if msg.Story != nil && hasAdSignal {
		return true, "Story 转发广告"
	}
	if msg.ExternalReply != nil && hasAdSignal {
		return true, "外部跨群引用广告"
	}
	if customEmojiCount >= 12 || (customEmojiCount >= 8 && (hasLinks || intentGuide.MatchString(normalized) || intentBenefit.MatchString(normalized))) {
		return true, "密集自定义表情广告"
	}
	if normalized == "" {
		return false, ""
	}
	for _, phrase := range builtinAdPhrases {
		p := normalizeRules(phrase)
		cp := compactRule(p)
		if strings.Contains(normalized, p) || (utf8.RuneCountInString(cp) >= 2 && strings.Contains(compact, cp)) {
			return true, "内置高危广告词(" + phrase + ")"
		}
	}
	if intentGuide.MatchString(normalized) && intentBenefit.MatchString(normalized) {
		return true, "纯文本诱导引流广告"
	}
	return false, ""
}

func hasMedia(msg *telego.Message) bool {
	return len(msg.Photo) > 0 || msg.Video != nil || msg.Animation != nil || msg.Document != nil || msg.VideoNote != nil
}

func (s *Service) enforceAdvanced(ctx context.Context, msg *telego.Message, body string, edited bool) (bool, error) {
	group, user := msg.Chat.ID, msg.From.ID
	guard, err := s.Store.AdvancedGuard(ctx, group)
	if err != nil {
		return false, err
	}
	if !guard.BuiltinAds && !guard.LockForward && !guard.LockMedia && !guard.LockLink && guard.NewbieMinutes <= 0 {
		return false, nil
	}
	if dry, err := s.Store.DryRun(ctx, group); err != nil || dry {
		return false, err
	}
	if trusted, err := s.Store.Trusted(ctx, group, user); err != nil || trusted {
		return false, err
	}
	member, err := s.member(ctx, group, user)
	if err != nil || member.MemberStatus() != telego.MemberStatusMember {
		return false, err
	}

	isForward := msg.ForwardOrigin != nil
	isMedia := hasMedia(msg)
	hasLink := len(messageLinks(msg, body)) > 0

	if guard.LockForward && isForward {
		return true, s.deleteFor(ctx, msg, "GO_LOCK_FORWARD", "内容锁：禁止转发")
	}
	if guard.LockMedia && isMedia {
		return true, s.deleteFor(ctx, msg, "GO_LOCK_MEDIA", "内容锁：禁止媒体")
	}
	if guard.LockLink && hasLink {
		return true, s.deleteFor(ctx, msg, "GO_LOCK_LINK", "内容锁：禁止外链")
	}
	if guard.NewbieMinutes > 0 && (isForward || isMedia || hasLink) {
		joinedAt, err := s.Store.MemberJoinedAt(ctx, group, user)
		if err != nil {
			return false, err
		}
		if joinedAt > 0 && time.Now().Unix()-joinedAt < int64(guard.NewbieMinutes)*60 {
			return true, s.deleteFor(ctx, msg, "GO_NEWBIE_GUARD", fmt.Sprintf("新人冷启动保护(%d分钟)", guard.NewbieMinutes))
		}
	}
	if guard.BuiltinAds {
		if matched, reason := detectAdvancedAd(msg, body); matched {
			switch guard.BuiltinAction {
			case "mute":
				_ = s.API.DeleteMessage(ctx, &telego.DeleteMessageParams{ChatID: chat(group), MessageID: msg.MessageID})
				return true, s.applyMessageSanction(ctx, msg, "mute", time.Now().Add(time.Hour).Unix(), reason)
			case "ban":
				_ = s.API.DeleteMessage(ctx, &telego.DeleteMessageParams{ChatID: chat(group), MessageID: msg.MessageID})
				return true, s.applyMessageSanction(ctx, msg, "ban", 0, reason)
			default:
				_ = s.deleteFor(ctx, msg, "GO_BUILTIN_AD", reason)
			}
			return true, nil
		}
	}
	return false, nil
}

func (s *Service) handleWarnCommand(ctx context.Context, msg *telego.Message, cmd string, args []string) error {
	group := msg.Chat.ID
	reply := func(t string) error { return s.sendText(ctx, group, t) }
	user, rest := moderationTarget(msg, args)
	if user == 0 {
		return reply("请回复目标消息，或指定用户 ID。")
	}
	if user == s.SelfID || (cmd == "/warn" && user == msg.From.ID) {
		return reply("不能对该成员执行警告。")
	}
	guard, err := s.Store.AdvancedGuard(ctx, group)
	if err != nil {
		return err
	}
	if cmd == "/warns" {
		count, err := s.Store.Warns(ctx, group, user)
		if err != nil {
			return err
		}
		return reply(fmt.Sprintf("成员 %d 当前警告：%d / %d。", user, count, guard.WarnLimit))
	}
	defer s.lock(group, user)()
	current, err := s.member(ctx, group, user)
	if err != nil {
		return err
	}
	if isGroupAdmin(current) {
		return reply("不能对本群管理员执行警告。")
	}
	if cmd == "/unwarn" {
		count, err := s.Store.DecWarn(ctx, group, user)
		if err != nil {
			return err
		}
		_ = s.Store.AuditAction(ctx, group, user, "GO_UNWARN", fmt.Sprintf("剩余 %d/%d", count, guard.WarnLimit))
		return reply(fmt.Sprintf("已撤销 1 次警告，成员 %d 当前警告：%d / %d。", user, count, guard.WarnLimit))
	}
	count, err := s.Store.AddWarn(ctx, group, user)
	if err != nil {
		return err
	}
	reason := strings.TrimSpace(strings.Join(rest, " "))
	if reason == "" {
		reason = "管理员警告"
	}
	_ = s.Store.AuditAction(ctx, group, user, "GO_WARN", fmt.Sprintf("%d/%d · %s", count, guard.WarnLimit, reason))
	if count < guard.WarnLimit {
		return reply(fmt.Sprintf("⚠️ 已警告成员 %d（%d / %d）：%s", user, count, guard.WarnLimit, reason))
	}
	var until int64
	if guard.WarnAction == "mute" {
		until = time.Now().Add(time.Hour).Unix()
	}
	c := storage.Case{
		Group: group, User: user, Created: time.Now().Unix(), Until: until,
		Source: fmt.Sprintf("warn:%d:%d", msg.MessageID, user), Kind: guard.WarnAction,
		Name: current.MemberUser().FirstName, Reason: fmt.Sprintf("警告累计满 %d 次（%s）", guard.WarnLimit, reason),
	}
	if err := s.applySanction(ctx, c); err != nil {
		return err
	}
	final, cancel := context.WithTimeout(context.WithoutCancel(ctx), 4*time.Second)
	defer cancel()
	if err := s.Store.ResetWarn(final, group, user); err != nil {
		s.Log.Warn("warn reset failed after sanction", "group", group, "user", user)
	}
	return nil
}

func (s *Service) handlePurgeCommand(ctx context.Context, msg *telego.Message, args []string) error {
	group := msg.Chat.ID
	var startID, endID int
	endID = msg.MessageID
	if msg.ReplyToMessage != nil {
		startID = msg.ReplyToMessage.MessageID
	} else if len(args) == 1 {
		n, err := strconv.Atoi(args[0])
		if err != nil || n < 1 || n > 100 {
			return s.sendText(ctx, group, "用法：回复起始消息发送 /purge，或 /purge <1-100>。")
		}
		startID = max(1, endID-n)
	} else {
		return s.sendText(ctx, group, "用法：回复起始消息发送 /purge，或 /purge <1-100>。")
	}
	if endID-startID+1 > 100 {
		startID = endID - 99
	}
	ids := make([]int, 0, endID-startID+1)
	for id := startID; id <= endID; id++ {
		ids = append(ids, id)
	}
	deleted := 0
	for i := 0; i < len(ids); i += 50 {
		batch := ids[i:min(i+50, len(ids))]
		if err := s.API.DeleteMessages(ctx, &telego.DeleteMessagesParams{ChatID: chat(group), MessageIDs: batch}); err == nil {
			deleted += len(batch)
		}
	}
	_ = s.Store.AuditAction(ctx, group, msg.From.ID, "GO_PURGE", fmt.Sprintf("批量清屏 %d 条", deleted))
	return s.sendTimed(ctx, &telego.SendMessageParams{
		ChatID: chat(group),
		Text:   fmt.Sprintf("🧹 已尝试清理 %d 条消息。", deleted),
	}, 5, false)
}

func (s *Service) handleNightModeCommand(ctx context.Context, msg *telego.Message, args []string) error {
	group := msg.Chat.ID
	reply := func(t string) error { return s.sendText(ctx, group, t) }
	if len(args) == 0 {
		return reply("用法：/nightmode on [起始小时-结束小时，如 23-7] 或 /nightmode off（北京时间 UTC+8）")
	}
	guard, err := s.Store.AdvancedGuard(ctx, group)
	if err != nil {
		return err
	}
	switch args[0] {
	case "off":
		guard.NightEnabled = false
	case "on":
		guard.NightEnabled = true
		if len(args) >= 2 {
			startStr, endStr, ok := strings.Cut(args[1], "-")
			if !ok {
				return reply("时段格式错误，例如：/nightmode on 23-7")
			}
			sh, err1 := strconv.Atoi(startStr)
			eh, err2 := strconv.Atoi(endStr)
			if err1 != nil || err2 != nil || sh < 0 || sh > 23 || eh < 0 || eh > 23 || sh == eh {
				return reply("小时需在 0–23 之间且起止不能相同。")
			}
			guard.NightStart, guard.NightEnd = sh, eh
		}
	default:
		return reply("用法：/nightmode on [23-7] 或 /nightmode off")
	}
	if err := s.Store.SaveAdvancedGuard(ctx, group, guard); err != nil {
		return err
	}
	_ = s.Store.AuditAction(ctx, group, msg.From.ID, "GO_SETTINGS", fmt.Sprintf("nightmode=%t %02d-%02d", guard.NightEnabled, guard.NightStart, guard.NightEnd))
	if !guard.NightEnabled {
		return reply("🌙 已关闭夜间静默模式。")
	}
	return reply(fmt.Sprintf("🌙 已开启夜间静默模式：%02d:00–%02d:00（北京时间 UTC+8）。", guard.NightStart, guard.NightEnd))
}

func inNightWindow(hour, start, end int) bool {
	if start < end {
		return hour >= start && hour < end
	}
	return hour >= start || hour < end
}

func (s *Service) nightJobs(ctx context.Context, now int64) {
	cst := time.FixedZone("CST", 8*3600)
	hour := time.Unix(now, 0).In(cst).Hour()
	var afterID int64 = -1 << 62
	const pageSize = 100
	for {
		groups, err := s.Store.NightGroups(ctx, afterID, pageSize)
		if err != nil || len(groups) == 0 {
			return
		}
		for _, ng := range groups {
			afterID = ng.GroupID
			if !s.Config.AllowsGroup(strconv.FormatInt(ng.GroupID, 10)) {
				continue
			}
			shouldLock := ng.NightEnabled && inNightWindow(hour, ng.NightStart, ng.NightEnd)
			if shouldLock && !ng.NightActive {
				call, cancel := context.WithTimeout(ctx, 6*time.Second)
				applied, _, err := s.applyChatLock(call, ng.GroupID, s.SelfID, true, "night")
				if err == nil && applied {
					if err := s.Store.SetNightActive(call, ng.GroupID, true); err != nil {
						s.Log.Warn("night mode active state save failed", "group", ng.GroupID)
					}
					_ = s.sendText(call, ng.GroupID, "🌙 夜深啦，拉环扣好——群内已进入夜间静默时段，明早见～")
				}
				cancel()
			} else if !shouldLock && (ng.NightActive || ng.HasNightLock) {
				call, cancel := context.WithTimeout(ctx, 6*time.Second)
				applied, notice, err := s.applyChatLock(call, ng.GroupID, s.SelfID, false, "night")
				if err == nil && applied {
					if err := s.Store.SetNightActive(call, ng.GroupID, false); err != nil {
						s.Log.Warn("night mode inactive state save failed", "group", ng.GroupID)
					}
					_ = s.sendText(call, ng.GroupID, "☀️ 早上好呀～夜间静默解除，可以继续聊天了。")
				} else if err == nil && (notice == "没有可恢复的群权限快照。" || strings.Contains(notice, "手动全员禁言") || strings.Contains(notice, "同步清理")) {
					_ = s.Store.SetNightActive(call, ng.GroupID, false)
				}
				cancel()
			}
		}
		if len(groups) < pageSize {
			return
		}
	}
}

var validHybridModes = []string{"compute", "emoji", "joinChannel", "highDefense"}

func parseHybridModes(raw string) []string {
	seen := map[string]bool{}
	var out []string
	for _, part := range strings.Split(raw, ",") {
		p := strings.TrimSpace(part)
		for _, valid := range validHybridModes {
			if p == valid && !seen[p] {
				seen[p] = true
				out = append(out, p)
			}
		}
	}
	if len(out) == 0 {
		return []string{"compute", "emoji"}
	}
	return out
}

func toggleHybridMode(raw, mode string) string {
	current := parseHybridModes(raw)
	var next []string
	removed := false
	for _, m := range current {
		if m == mode {
			removed = true
			continue
		}
		next = append(next, m)
	}
	if !removed {
		next = append(next, mode)
	}
	if len(next) == 0 {
		next = []string{mode}
	}
	return strings.Join(next, ",")
}

func pickHybridMode(modes []string) string {
	if len(modes) == 0 {
		return "compute"
	}
	return modes[rand.IntN(len(modes))]
}

func (s *Service) dryTestSample(ctx context.Context, group int64, sample string) (string, error) {
	guard, err := s.Store.AdvancedGuard(ctx, group)
	if err != nil {
		return "", err
	}
	cp, err := s.Store.ContentPolicy(ctx, group)
	if err != nil {
		return "", err
	}
	rules, err := s.Store.TextRules(ctx, group)
	if err != nil {
		return "", err
	}
	dry, err := s.Store.DryRun(ctx, group)
	if err != nil {
		return "", err
	}

	fakeMsg := &telego.Message{Chat: telego.Chat{ID: group}, Text: sample}
	links := messageLinks(fakeMsg, sample)
	var hits []string

	if ok, reason := detectAdvancedAd(fakeMsg, sample); ok {
		state := "已开启 → " + builtinActionLabel(guard.BuiltinAction)
		if !guard.BuiltinAds {
			state = "未开启（若开启将执行：" + builtinActionLabel(guard.BuiltinAction) + "）"
		}
		hits = append(hits, fmt.Sprintf("• <b>内置超强防广告</b>：命中「%s」[%s]", html.EscapeString(reason), state))
	}
	if len(rules.Rules) > 0 {
		if r, matched, _ := firstRule(rules.Rules, sample, links); matched {
			mode := "正式删消息"
			if rules.Observe {
				mode = "仅观察记录"
			}
			hits = append(hits, fmt.Sprintf("• <b>本地文字规则</b>：命中 #%d [%s] <code>%s</code>（%s）", r.ID, html.EscapeString(r.Kind), html.EscapeString(r.Value), mode))
		}
	}
	if len(links) > 0 {
		blocked, err := s.blockedLinks(ctx, fakeMsg, links, cp.Domains)
		if err == nil && blocked {
			state := "未开启"
			if cp.Links {
				state = "已开启 → 删消息"
			}
			hits = append(hits, fmt.Sprintf("• <b>陌生外链拦截</b>：检测到未在白名单内的链接（%s）", state))
		}
	}
	if nonTargetScript(sample) {
		state := "未开启"
		if cp.Scripts {
			state = "已开启 → 删消息"
		}
		hits = append(hits, fmt.Sprintf("• <b>非目标语系拦截</b>：命中阿语/西里尔刷屏占比（%s）", state))
	}
	if act, reason, err := s.Store.AdMatch(ctx, group, sample, false); err == nil && act != "" {
		hits = append(hits, fmt.Sprintf("• <b>共享广告库</b>：命中「%s」→ %s", html.EscapeString(reason), act))
	}

	var b strings.Builder
	b.WriteString("<b>🔬 规则试跑报告（零副作用演练）</b>\n\n")
	if dry {
		b.WriteString("🟡 <i>提示：本群当前处于试运行模式，实际发言仅记录不处罚。</i>\n\n")
	}
	if len(hits) == 0 {
		b.WriteString("✅ <b>未命中任何拦截规则</b>，这条消息可以放心通过～")
	} else {
		b.WriteString("💣 <b>命中以下规则：</b>\n")
		b.WriteString(strings.Join(hits, "\n"))
	}
	return b.String(), nil
}

func (s *Service) selfCheckReport(ctx context.Context, group int64) (string, error) {
	botMember, err := s.member(ctx, group, s.SelfID)
	if err != nil {
		return "", err
	}
	logCh, err := s.Store.LogChannel(ctx, group)
	if err != nil {
		return "", err
	}
	var canDel, canRestrict, canInvite bool
	switch m := botMember.(type) {
	case *telego.ChatMemberOwner:
		canDel, canRestrict, canInvite = true, true, true
	case *telego.ChatMemberAdministrator:
		canDel, canRestrict, canInvite = m.CanDeleteMessages, m.CanRestrictMembers, m.CanInviteUsers
	}

	mark := func(ok bool, impact string) string {
		if ok {
			return "✅ 正常"
		}
		return "❌ 缺失（影响：" + impact + "）"
	}
	logStatus := "⚪ 未绑定（可在面板绑定）"
	if logCh != 0 {
		cm, err := s.member(ctx, logCh, s.SelfID)
		if err == nil && canPost(cm) {
			logStatus = fmt.Sprintf("✅ 正常（<code>%d</code>）", logCh)
		} else {
			logStatus = fmt.Sprintf("❌ 无法发消息到 <code>%d</code>（请授予 Bot 频道发布权限）", logCh)
		}
	}

	return fmt.Sprintf("<b>🩺 Bot 权限与投递自检</b>\n<code>群 ID: %d</code>\n\n"+
		"• 删除消息：%s\n"+
		"• 封禁 / 限制成员：%s\n"+
		"• 邀请 / 审批入群：%s\n"+
		"• 日志频道投递：%s\n\n"+
		"<i>全部绿灯就可以放心交给我看家啦～</i>",
		group,
		mark(canDel, "删广告、清屏、欢迎语自毁、服务消息清理"),
		mark(canRestrict, "入群验证禁言、防广告处罚、/mute /ban /lockall /nightmode"),
		mark(canInvite, "门外入群审批 (chat_join_request)"),
		logStatus), nil
}

func (s *Service) handleExportCfg(ctx context.Context, msg *telego.Message) error {
	group := msg.Chat.ID
	g, err := s.Store.Group(ctx, group)
	if err != nil {
		return err
	}
	controls, err := s.Store.Controls(ctx, group)
	if err != nil {
		return err
	}
	cp, err := s.Store.ContentPolicy(ctx, group)
	if err != nil {
		return err
	}
	comm, err := s.Store.Community(ctx, group)
	if err != nil {
		return err
	}
	guard, err := s.Store.AdvancedGuard(ctx, group)
	if err != nil {
		return err
	}
	rules, err := s.Store.TextRules(ctx, group)
	if err != nil {
		return err
	}
	payload := map[string]any{
		"groupId":  group,
		"verify":   g.Verify,
		"mode":     g.Mode,
		"controls": controls,
		"content":  cp,
		"community": map[string]any{
			"entry":   comm.Entry,
			"bio":     comm.Bio,
			"welcome": comm.Welcome != "",
			"ttl":     comm.TTL,
			"rules":   comm.Rules != "",
		},
		"guard":     guard,
		"ruleCount": len(rules.Rules),
	}
	raw, err := json.MarshalIndent(payload, "", "  ")
	if err != nil {
		return err
	}
	out := fmt.Sprintf("📦 群 %d 配置导出：\n%s", group, string(raw))
	if err := s.sendText(ctx, msg.From.ID, out); err == nil {
		return s.sendText(ctx, group, "📦 配置摘要已发送到你的私聊。")
	}
	return s.sendText(ctx, group, out)
}

func (s *Service) handleCopyCfg(ctx context.Context, msg *telego.Message, args []string) error {
	group := msg.Chat.ID
	reply := func(t string) error { return s.sendText(ctx, group, t) }
	if len(args) != 1 {
		return reply("用法：/copycfg <源群ID>")
	}
	src, err := strconv.ParseInt(args[0], 10, 64)
	if err != nil || src >= 0 || src == group || !s.Config.AllowsGroup(strconv.FormatInt(src, 10)) {
		return reply("源群 ID 无效或未启用。")
	}
	srcMember, err := s.member(ctx, src, msg.From.ID)
	if err != nil || !canDecide(srcMember) {
		return reply("你需要同时具备源群的「限制成员」管理员权限。")
	}
	g, err := s.Store.Group(ctx, src)
	if err != nil {
		return err
	}
	mode := "off"
	if g.Verify {
		mode = g.Mode
	}
	if mode == "joinChannel" {
		if _, err := s.linkedChannel(ctx, group); err != nil {
			mode = "compute"
		}
	}
	controls, err := s.Store.Controls(ctx, src)
	if err != nil {
		return err
	}
	cleanVal := "close"
	if controls.Cleanup {
		cleanVal = "open"
	}
	cp, err := s.Store.ContentPolicy(ctx, src)
	if err != nil {
		return err
	}
	guard, err := s.Store.AdvancedGuard(ctx, src)
	if err != nil {
		return err
	}
	rules, err := s.Store.TextRules(ctx, src)
	if err != nil {
		return err
	}
	copied, err := s.Store.CopyGroupConfig(ctx, group, storage.CopyConfigData{
		TargetName: msg.Chat.Title,
		VerifyMode: mode,
		Files:      controls.Files,
		Slow:       controls.Slow,
		Cleanup:    cleanVal,
		Content:    cp,
		Guard:      guard,
		Rules:      rules.Rules,
		Actor:      msg.From.ID,
		SourceID:   src,
	})
	if err != nil {
		return err
	}
	return reply(fmt.Sprintf("✅ 已从群 %d 原子复制验证、反垃圾、内容锁与夜间模式配置（新增 %d 条文字规则，源群共 %d 条）。", src, copied, len(rules.Rules)))
}
