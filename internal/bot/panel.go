package bot

import (
	"context"
	"fmt"
	"html"
	"strconv"
	"strings"
	"sync"
	"time"
	"unicode"
	"unicode/utf8"

	"github.com/kurumiZafkiel12/RezeGuardBot/internal/storage"
	"github.com/mymmrac/telego"
)

type panelWizard struct {
	Group   int64
	Action  string
	Expires time.Time
}

func adminCommandMenu() []telego.BotCommand {
	return []telego.BotCommand{
		{Command: "setbot", Description: "打开本群私聊可视化管理面板"},
		{Command: "reverify", Description: "手动要求成员二次验证（期间禁言，24h未过自动踢出）"},
		{Command: "info", Description: "查看成员违规与入群画像"},
		{Command: "warn", Description: "警告成员（满阈值自动处罚）"},
		{Command: "unwarn", Description: "撤销 1 次警告"},
		{Command: "warns", Description: "查看成员当前警告次数"},
		{Command: "purge", Description: "回复消息批量清屏（最多 100 条）"},
		{Command: "mute", Description: "禁言成员（可加时长如 10m / 1d）"},
		{Command: "dmute", Description: "删消息并禁言成员"},
		{Command: "ban", Description: "封禁成员"},
		{Command: "dban", Description: "删消息并封禁成员"},
		{Command: "tempban", Description: "临时封禁成员（如 /tempban 1d）"},
		{Command: "kick", Description: "移出成员"},
		{Command: "unmute", Description: "解除禁言"},
		{Command: "unban", Description: "解除封禁"},
		{Command: "trust", Description: "加入信任白名单"},
		{Command: "untrust", Description: "移出信任白名单"},
		{Command: "nightmode", Description: "夜间定时静默（on [23-7] / off）"},
		{Command: "lockall", Description: "开启全员禁言"},
		{Command: "unlockall", Description: "解除全员禁言"},
		{Command: "zombies", Description: "扫描群内疑似已注销账号"},
		{Command: "copycfg", Description: "从另一群复制配置（/copycfg 源群ID）"},
		{Command: "help", Description: "查看管理员指令速查"},
	}
}

func (s *Service) RegisterCommands(ctx context.Context) {
	privateCmds := []telego.BotCommand{
		{Command: "start", Description: "打开蕾塞控制台与群组管理"},
		{Command: "me", Description: "自查我的处罚与申诉进度"},
		{Command: "preview", Description: "体验四种入群验证方式"},
		{Command: "help", Description: "查看使用帮助与常用指令"},
		{Command: "cancel", Description: "取消当前设置输入向导"},
	}
	groupCmds := []telego.BotCommand{
		{Command: "rules", Description: "查看本群群规"},
		{Command: "notes", Description: "查看本群资料标签列表"},
		{Command: "report", Description: "回复违规消息举报给管理员"},
	}
	adminCmds := adminCommandMenu()
	for _, item := range []struct {
		scope telego.BotCommandScope
		cmds  []telego.BotCommand
	}{
		{&telego.BotCommandScopeAllPrivateChats{Type: telego.ScopeTypeAllPrivateChats}, privateCmds},
		{&telego.BotCommandScopeAllGroupChats{Type: telego.ScopeTypeAllGroupChats}, groupCmds},
		{&telego.BotCommandScopeAllChatAdministrators{Type: telego.ScopeTypeAllChatAdministrators}, adminCmds},
	} {
		if err := s.API.SetMyCommands(ctx, &telego.SetMyCommandsParams{Commands: item.cmds, Scope: item.scope}); err != nil {
			s.Log.Warn("failed to register bot commands", "telegram_code", code(err))
		}
	}
}

func (s *Service) setWizard(user, group int64, action string) {
	s.wizardMu.Lock()
	defer s.wizardMu.Unlock()
	if s.wizards == nil {
		s.wizards = make(map[int64]panelWizard)
	}
	now := time.Now()
	for k, w := range s.wizards {
		if !now.Before(w.Expires) {
			delete(s.wizards, k)
		}
	}
	s.wizards[user] = panelWizard{Group: group, Action: action, Expires: now.Add(5 * time.Minute)}
}

func (s *Service) clearWizard(user int64) bool {
	s.wizardMu.Lock()
	defer s.wizardMu.Unlock()
	_, ok := s.wizards[user]
	delete(s.wizards, user)
	return ok
}

func (s *Service) takeWizard(user int64) (panelWizard, bool) {
	s.wizardMu.Lock()
	defer s.wizardMu.Unlock()
	w, ok := s.wizards[user]
	if !ok {
		return panelWizard{}, false
	}
	delete(s.wizards, user)
	if !time.Now().Before(w.Expires) {
		return panelWizard{}, false
	}
	return w, true
}

func (s *Service) handlePrivateWizard(ctx context.Context, msg *telego.Message) (bool, error) {
	w, ok := s.takeWizard(msg.From.ID)
	if !ok {
		return false, nil
	}
	user := msg.From.ID
	gid := w.Group
	if !s.Config.AllowsGroup(strconv.FormatInt(gid, 10)) {
		return true, s.sendText(ctx, user, "这个群现在还没启用哦。")
	}
	member, err := s.member(ctx, gid, user)
	if err != nil || !isGroupAdmin(member) {
		return true, s.sendText(ctx, user, "你现在不是这个群的管理员，拉环可不能交给你～")
	}
	input := strings.TrimSpace(msg.Text)
	if input == "" {
		input = strings.TrimSpace(msg.Caption)
	}

	replyText := ""
	backPage := "content"
	switch w.Action {
	case "drytest":
		backPage = "spam"
		if input == "" {
			return true, s.sendText(ctx, user, "发一段要测试的文本给我吧，空白可没法演练哦。")
		}
		report, err := s.dryTestSample(ctx, gid, input)
		if err != nil {
			return true, err
		}
		replyText = report

	case "welcome":
		if !permitted(member, "/files") {
			return true, s.sendText(ctx, user, "需要本群「删除消息」管理员权限。")
		}
		if input == "" || utf8.RuneCountInString(input) > 1000 {
			return true, s.sendText(ctx, user, "欢迎语不能为空且最多 1000 字，请重新在面板点击设置。")
		}
		comm, err := s.Store.Community(ctx, gid)
		if err != nil {
			return true, err
		}
		ttl := comm.TTL
		if ttl < 5 || ttl > 3600 {
			ttl = 60
		}
		if err := s.Store.SetCommunity(ctx, gid, "welcome", input, ttl); err != nil {
			return true, err
		}
		_ = s.Store.AuditAction(ctx, gid, user, "GO_SETTINGS", "panel welcome updated")
		replyText = fmt.Sprintf("✅ 欢迎语收好啦～新人进群后 %d 秒自动清场，也会自动删掉上一条。", ttl)

	case "rules":
		if !permitted(member, "/files") {
			return true, s.sendText(ctx, user, "需要本群「删除消息」管理员权限。")
		}
		if input == "" || utf8.RuneCountInString(input) > 3000 {
			return true, s.sendText(ctx, user, "群规不能为空且最多 3000 字。")
		}
		if err := s.Store.SetCommunity(ctx, gid, "rules", input, 0); err != nil {
			return true, err
		}
		_ = s.Store.AuditAction(ctx, gid, user, "GO_SETTINGS", "panel rules updated")
		replyText = "✅ 群规记下来了，群里发 <code>/rules</code> 就能看到。"

	case "rule_add":
		if !permitted(member, "/rule") {
			return true, s.sendText(ctx, user, "需要本群「删除消息」管理员权限。")
		}
		val := normalizeRules(input)
		length := utf8.RuneCountInString(val)
		if length < 2 || length > 100 {
			return true, s.sendText(ctx, user, "规则长度须在 2–100 字之间。")
		}
		kind := "phrase"
		if localAccount.FindString(val) == val {
			kind = "account"
		} else if domainName.MatchString(val) {
			kind = "domain"
		}
		if err := s.Store.SetTextRule(ctx, gid, storage.TextRule{Kind: kind, Value: val}, "add"); err != nil {
			return true, err
		}
		_ = s.Store.AuditAction(ctx, gid, user, "GO_SETTINGS", "panel rule add "+kind)
		replyText = fmt.Sprintf("✅ 规则装填完毕（类型：%s，内容：<code>%s</code>），敢碰就炸飞它～", kind, html.EscapeString(val))

	case "domains":
		backPage = "spam"
		if !permitted(member, "/govern") {
			return true, s.sendText(ctx, user, "需要本群「删除消息」管理员权限。")
		}
		domains := strings.FieldsFunc(strings.ToLower(input), func(r rune) bool { return r == ',' || unicode.IsSpace(r) })
		for _, name := range domains {
			if len(name) > 253 || !domainName.MatchString(name) {
				return true, s.sendText(ctx, user, "包含无效域名："+name)
			}
		}
		joined := strings.Join(domains, ",")
		if len(joined) > 2048 {
			return true, s.sendText(ctx, user, "域名列表过长。")
		}
		if err := s.Store.SetContentOption(ctx, gid, "domains", joined); err != nil {
			return true, err
		}
		_ = s.Store.AuditAction(ctx, gid, user, "GO_SETTINGS", "panel domains updated")
		replyText = fmt.Sprintf("✅ 外链白名单更新完成（共 %d 个域名）。", len(domains))

	case "logchannel":
		if !permitted(member, "/logchannel") {
			return true, s.sendText(ctx, user, "仅群主可绑定日志频道。")
		}
		var channelID int64
		if origin, ok := msg.ForwardOrigin.(*telego.MessageOriginChannel); ok && origin != nil {
			channelID = origin.Chat.ID
		} else {
			parsed, err := strconv.ParseInt(input, 10, 64)
			if err != nil || parsed >= 0 {
				return true, s.sendText(ctx, user, "请发送负数频道 ID（如 -100xxxxxxxxxx），或直接转发一条该频道的消息。")
			}
			channelID = parsed
		}
		c, err := s.API.GetChat(ctx, &telego.GetChatParams{ChatID: chat(channelID)})
		if err != nil || c == nil || c.Type != telego.ChatTypeChannel {
			return true, s.sendText(ctx, user, "无法访问该频道，请确认机器人已加入频道。")
		}
		belongs, err := s.member(ctx, channelID, user)
		if err != nil || !canPost(belongs) {
			return true, s.sendText(ctx, user, "需要目标频道的发布权限。")
		}
		botMember, err := s.member(ctx, channelID, s.SelfID)
		if err != nil || !canPost(botMember) {
			return true, s.sendText(ctx, user, "请先授予 Bot 目标频道的发布权限。")
		}
		if err := s.Store.SetLogChannel(ctx, gid, channelID); err != nil {
			return true, err
		}
		_ = s.Store.AuditAction(ctx, gid, user, "GO_SETTINGS", "panel logchannel bound")
		replyText = fmt.Sprintf("✅ 日志频道 <code>%d</code> 绑定好了，以后风吹草动都会记下来。", channelID)
	}

	markup := &telego.InlineKeyboardMarkup{InlineKeyboard: [][]telego.InlineKeyboardButton{
		{{Text: "⬅️ 返回设置面板", CallbackData: fmt.Sprintf("pm:g:%d:%s", gid, backPage)}, {Text: "🗑️ 关闭", CallbackData: "pm:close"}},
	}}
	return true, s.sendPanelMessage(ctx, user, replyText, markup)
}

func (s *Service) startMenuContent() (string, *telego.InlineKeyboardMarkup) {
	text := "<b>💣 RezeGuardBot</b>\n\n" +
		"欢迎来到二道咖啡馆——哦不，是群管控制台。拉环我已经扣在手上了，广告号和捣乱的家伙别想溜过去。\n\n" +
		"• 管理员点过本私聊后，会自动收到 <b>🛡️ 申诉</b> 与 <b>📣 举报</b> 裁决卡片。\n" +
		"• 群内发送 <code>/setbot</code> 可直达该群设置面板，也可以在下方查看「我的管理群组」或「我的状态」。"
	rows := [][]telego.InlineKeyboardButton{
		{{Text: "⚙️ 我的管理群组", CallbackData: "pm:groups:0"}, {Text: "👤 我的状态", CallbackData: "pm:me"}},
	}
	if s.Username != "" {
		rows = append(rows, []telego.InlineKeyboardButton{
			{Text: "➕ 拉蕾塞进群（最小管理权限）", URL: fmt.Sprintf("https://t.me/%s?startgroup=true&admin=restrict_members+delete_messages+invite_users", s.Username)},
		})
	}
	rows = append(rows, []telego.InlineKeyboardButton{
		{Text: "🧪 体验验证方式", CallbackData: "pv:menu"},
		{Text: "📖 使用帮助", CallbackData: "pm:help"},
	}, []telego.InlineKeyboardButton{
		{Text: "🗑️ 关闭面板", CallbackData: "pm:close"},
	})
	return text, &telego.InlineKeyboardMarkup{InlineKeyboard: rows}
}

func (s *Service) sendPanelMessage(ctx context.Context, user int64, text string, markup *telego.InlineKeyboardMarkup) error {
	s.panelMu.Lock()
	oldID := 0
	if s.lastPanel != nil {
		oldID = s.lastPanel[user]
	}
	s.panelMu.Unlock()
	if oldID > 0 {
		_ = s.API.DeleteMessage(ctx, &telego.DeleteMessageParams{ChatID: chat(user), MessageID: oldID})
	}
	sent, err := s.API.SendMessage(ctx, &telego.SendMessageParams{
		ChatID: chat(user), Text: text, ParseMode: telego.ModeHTML, ReplyMarkup: markup,
	})
	if err != nil {
		return err
	}
	if sent != nil && sent.MessageID > 0 {
		s.panelMu.Lock()
		if s.lastPanel == nil {
			s.lastPanel = make(map[int64]int)
		}
		s.lastPanel[user] = sent.MessageID
		s.panelMu.Unlock()
	}
	return nil
}

func (s *Service) sendStartMenu(ctx context.Context, user int64) error {
	s.clearWizard(user)
	text, markup := s.startMenuContent()
	return s.sendPanelMessage(ctx, user, text, markup)
}

func (s *Service) sendMemberSelfCheck(ctx context.Context, user int64) error {
	text, markup, err := s.renderMemberSelfCheck(ctx, user)
	if err != nil {
		return err
	}
	return s.sendPanelMessage(ctx, user, text, markup)
}

func (s *Service) renderMemberSelfCheck(ctx context.Context, user int64) (string, *telego.InlineKeyboardMarkup, error) {
	cases, err := s.Store.UserCases(ctx, user, 6)
	if err != nil {
		return "", nil, err
	}
	var lines []string
	lines = append(lines, "<b>👤 我的状态与申诉进度</b>\n")
	var rows [][]telego.InlineKeyboardButton
	if len(cases) == 0 {
		lines = append(lines, "✨ 干干净净，没有任何处罚记录哦～继续乖乖聊天吧。")
	} else {
		for _, c := range cases {
			until := "永久"
			if c.Until > 0 {
				until = time.Unix(c.Until, 0).UTC().Format("01-02 15:04 UTC")
			}
			lines = append(lines, fmt.Sprintf("• 案件 <code>#%d</code> · 群 <code>%d</code>\n  类型：%s（%s）· 状态：<b>%s</b>\n  原因：%s",
				c.ID, c.Group, caseKindLabel(c.Kind), until, caseStateLabel(c.State), html.EscapeString(c.Reason)))
			if c.State == "open" && s.Username != "" {
				rows = append(rows, []telego.InlineKeyboardButton{
					{Text: fmt.Sprintf("🛡️ 申诉案件 #%d", c.ID), URL: fmt.Sprintf("https://t.me/%s?start=appeal_%d", s.Username, c.ID)},
				})
			}
		}
	}
	rows = append(rows, []telego.InlineKeyboardButton{
		{Text: "🔄 刷新", CallbackData: "pm:me"},
		{Text: "🏠 返回主页", CallbackData: "pm:home"},
	})
	return strings.Join(lines, "\n"), &telego.InlineKeyboardMarkup{InlineKeyboard: rows}, nil
}

func (s *Service) sendPrivateHelp(ctx context.Context, user int64) error {
	text, markup := helpContent(true)
	return s.sendPanelMessage(ctx, user, text, markup)
}

func (s *Service) sendGroupHelp(ctx context.Context, group int64) error {
	text, _ := helpContent(false)
	return s.sendTimed(ctx, &telego.SendMessageParams{
		ChatID: chat(group), Text: text, ParseMode: telego.ModeHTML,
	}, 45, false)
}

func helpContent(private bool) (string, *telego.InlineKeyboardMarkup) {
	if private {
		text := "<b>📖 蕾塞的使用说明书</b>\n\n" +
			"<b>1. 可视化面板（推荐）</b>\n" +
			"• 拉我进超级群给最小权限，群内发 <code>/setbot</code> 就能按钮式配置验证（含混合随机）、欢迎语、群规、超强防广告、内容锁、夜间模式、待办中心、规则试跑与权限自检。\n\n" +
			"<b>2. 群内常用指令</b>\n" +
			"• 执法：<code>/reverify</code> <code>/warn</code> <code>/unwarn</code> <code>/purge</code> <code>/mute</code> <code>/dmute</code> <code>/ban</code> <code>/dban</code> <code>/kick</code> <code>/tempban</code> <code>/unmute</code> <code>/unban</code>\n" +
			"• 群控：<code>/lockall</code> <code>/unlockall</code> <code>/nightmode</code> <code>/trust</code> <code>/untrust</code> <code>/info</code>\n" +
			"• 同步：<code>/exportcfg</code> <code>/copycfg 源群ID</code> <code>/notes</code> <code>/rules</code> <code>/zombies</code>"
		markup := &telego.InlineKeyboardMarkup{InlineKeyboard: [][]telego.InlineKeyboardButton{
			{{Text: "⚙️ 我的管理群组", CallbackData: "pm:groups:0"}, {Text: "🏠 返回主页", CallbackData: "pm:home"}},
		}}
		return text, markup
	}
	text := "<b>💣 RezeGuardBot 群管速查</b>\n\n" +
		"<b>⚙️ 可视化面板</b>\n" +
		"• <code>/setbot</code> — 打开私聊管理面板（待办中心/混合验证/欢迎语/防广告/规则试跑/自检）\n\n" +
		"<b>⚖️ 快捷执法（回复消息或加用户 ID）</b>\n" +
		"• <code>/reverify</code>（或 <code>/verify</code>）— 手动要求成员 24 小时内私聊验证，期间禁言、超时自动踢出\n" +
		"• <code>/warn [原因]</code> / <code>/unwarn</code> / <code>/warns</code> — 警告阶梯\n" +
		"• <code>/purge [1-100]</code> — 批量清屏\n" +
		"• <code>/mute [时长]</code> / <code>/dmute [时长]</code> / <code>/ban</code> / <code>/dban</code> / <code>/tempban 时长</code> / <code>/kick</code>\n" +
		"• <code>/unmute</code> / <code>/unban</code> / <code>/trust</code> / <code>/untrust</code> / <code>/info</code>\n\n" +
		"<b>🛠️ 治理与同步</b>\n" +
		"• <code>/nightmode on [23-7]|off</code> / <code>/lockall</code> / <code>/unlockall</code> / <code>/bansticker</code>\n" +
		"• <code>/exportcfg</code> / <code>/copycfg 源群ID</code> / <code>/notes</code> / <code>/rules</code> / <code>/zombies</code>"
	return text, nil
}

func (s *Service) handleSetBot(ctx context.Context, msg *telego.Message) error {
	group := msg.Chat.ID
	if err := s.Store.UpsertGroup(ctx, group, msg.Chat.Title); err != nil {
		return err
	}
	text := fmt.Sprintf("💣 <b>%s</b> 的控制台已经就绪啦。\n点下面按钮去私聊，验证、欢迎语、防广告、待办中心和权限自检都在那儿（本提示 30 秒后自动清理）。",
		html.EscapeString(groupDisplayName(msg.Chat.Title, group)))
	var markup *telego.InlineKeyboardMarkup
	if s.Username != "" {
		markup = keyboard(telego.InlineKeyboardButton{
			Text: "⚙️ 打开私聊管理面板",
			URL:  fmt.Sprintf("https://t.me/%s?start=manage_%d", s.Username, group),
		})
	}
	return s.sendTimed(ctx, &telego.SendMessageParams{
		ChatID: chat(group), Text: text, ParseMode: telego.ModeHTML, ReplyMarkup: markup,
	}, 30, false)
}

func (s *Service) openGroupPanel(ctx context.Context, user int64, rawGroup string) error {
	s.clearWizard(user)
	group, err := strconv.ParseInt(strings.TrimSpace(rawGroup), 10, 64)
	if err != nil || group >= 0 || !s.Config.AllowsGroup(strconv.FormatInt(group, 10)) {
		return s.sendText(ctx, user, "群组链接无效或当前群未启用。")
	}
	member, err := s.member(ctx, group, user)
	if err != nil || !isGroupAdmin(member) {
		return s.sendText(ctx, user, "你当前不是该群管理员，无法打开管理面板。")
	}
	text, markup, err := s.renderGroupPanel(ctx, group, "home")
	if err != nil {
		return err
	}
	return s.sendPanelMessage(ctx, user, text, markup)
}

func (s *Service) panelCallback(ctx context.Context, q *telego.CallbackQuery) error {
	if q.Message == nil || q.Message.GetChat().Type != telego.ChatTypePrivate || q.Message.GetChat().ID != q.From.ID {
		return nil
	}
	user := q.From.ID
	msgID := q.Message.GetMessageID()
	data := strings.TrimPrefix(q.Data, "pm:")
	alert := ""
	var text string
	var markup *telego.InlineKeyboardMarkup
	var err error

	switch {
	case data == "close":
		s.clearWizard(user)
		_ = s.API.DeleteMessage(ctx, &telego.DeleteMessageParams{ChatID: chat(user), MessageID: msgID})
		s.panelMu.Lock()
		if s.lastPanel != nil && s.lastPanel[user] == msgID {
			delete(s.lastPanel, user)
		}
		s.panelMu.Unlock()
		return s.API.AnswerCallbackQuery(ctx, &telego.AnswerCallbackQueryParams{CallbackQueryID: q.ID})
	case data == "home":
		s.clearWizard(user)
		text, markup = s.startMenuContent()
	case data == "help":
		s.clearWizard(user)
		text, markup = helpContent(true)
	case data == "me":
		s.clearWizard(user)
		text, markup, err = s.renderMemberSelfCheck(ctx, user)
	case data == "groups" || strings.HasPrefix(data, "groups:"):
		s.clearWizard(user)
		pageNum := 0
		if raw, ok := strings.CutPrefix(data, "groups:"); ok {
			if n, pErr := strconv.Atoi(raw); pErr == nil && n >= 0 {
				pageNum = n
			}
		}
		text, markup, err = s.renderGroupList(ctx, user, pageNum)
	case strings.HasPrefix(data, "g:"):
		parts := strings.Split(data, ":")
		if len(parts) < 3 {
			return nil
		}
		gid, parseErr := strconv.ParseInt(parts[1], 10, 64)
		if parseErr != nil || gid >= 0 || !s.Config.AllowsGroup(strconv.FormatInt(gid, 10)) {
			alert = "该群未启用或链接已失效。"
			break
		}
		member, mErr := s.member(ctx, gid, user)
		if mErr != nil || !isGroupAdmin(member) {
			alert = "你当前不是该群管理员。"
			break
		}
		page := parts[2]
		if len(parts) >= 4 && parts[2] == "wiz" {
			return s.startPanelWizard(ctx, q, gid, user, member, parts[3])
		}
		if len(parts) >= 4 && parts[2] == "open_appeal" {
			return s.openTodoAppealCard(ctx, q, gid, user, member, parts[3])
		}
		if len(parts) >= 4 && parts[2] == "open_report" {
			return s.openTodoReportCard(ctx, q, gid, user, member, parts[3])
		}
		if len(parts) >= 4 && parts[2] == "approve_entry" {
			alert, err = s.approveTodoEntry(ctx, gid, user, member, parts[3])
			if err != nil {
				return err
			}
			page = "todo"
		}
		if len(parts) >= 4 && parts[2] == "set" {
			page, alert, err = s.applyPanelAction(ctx, gid, user, member, parts[3:])
			if err != nil {
				return err
			}
		}
		text, markup, err = s.renderGroupPanel(ctx, gid, page)
	default:
		return nil
	}
	if err != nil {
		return err
	}
	if text != "" {
		_, editErr := s.API.EditMessageText(ctx, &telego.EditMessageTextParams{
			ChatID: chat(user), MessageID: msgID, Text: text, ParseMode: telego.ModeHTML, ReplyMarkup: markup,
		})
		if editErr != nil && !strings.Contains(strings.ToLower(editErr.Error()), "message is not modified") {
			s.Log.Warn("panel edit failed", "user", user, "telegram_code", code(editErr))
		}
	}
	return s.API.AnswerCallbackQuery(ctx, &telego.AnswerCallbackQueryParams{
		CallbackQueryID: q.ID, Text: alert, ShowAlert: alert != "",
	})
}

func (s *Service) openTodoAppealCard(ctx context.Context, q *telego.CallbackQuery, gid, user int64, member telego.ChatMember, rawID string) error {
	if !canDecide(member) {
		return s.API.AnswerCallbackQuery(ctx, &telego.AnswerCallbackQueryParams{CallbackQueryID: q.ID, Text: "裁决申诉需要「限制成员」权限。", ShowAlert: true})
	}
	id, err := strconv.ParseInt(rawID, 10, 64)
	if err != nil || id <= 0 {
		return nil
	}
	c, err := s.Store.Case(ctx, id)
	if err != nil || c.Group != gid || c.State != "appealed" {
		return s.API.AnswerCallbackQuery(ctx, &telego.AnswerCallbackQueryParams{CallbackQueryID: q.ID, Text: "该申诉已处理或已失效。", ShowAlert: true})
	}
	g, _ := s.Store.Group(ctx, gid)
	body := fmt.Sprintf("🛡️ 待办申诉 #%d\n群：%s（%d）\n成员：%s（%d）\n原因：%s",
		c.ID, groupDisplayName(g.Name, gid), c.Group, c.Name, c.User, c.Reason)
	sent, err := s.API.SendMessage(ctx, &telego.SendMessageParams{
		ChatID: chat(user), Text: body,
		ReplyMarkup: keyboard(
			telego.InlineKeyboardButton{Text: "✅ 同意解禁", CallbackData: fmt.Sprintf("ry:%d", c.ID)},
			telego.InlineKeyboardButton{Text: "❌ 拒绝申诉", CallbackData: fmt.Sprintf("rn:%d", c.ID)},
		),
	})
	if err != nil || sent == nil {
		return err
	}
	if err := s.Store.RegisterNoticeCard(ctx, c.ID, user, "appeal", sent.MessageID); err != nil {
		return err
	}
	return s.API.AnswerCallbackQuery(ctx, &telego.AnswerCallbackQueryParams{CallbackQueryID: q.ID, Text: "已弹出申诉裁决卡片。"})
}

func (s *Service) approveTodoEntry(ctx context.Context, gid, user int64, member telego.ChatMember, rawID string) (string, error) {
	if !canDecide(member) {
		return "批准入群申请需要「限制成员」管理员权限。", nil
	}
	id, err := strconv.ParseInt(rawID, 10, 64)
	if err != nil || id <= 0 {
		return "无效申请编号。", nil
	}
	e, err := s.Store.Entry(ctx, id)
	if err != nil || e.Group != gid || e.State == "done" {
		return "该入群申请已处理或已失效。", nil
	}
	defer s.lock(e.Group, e.User)()
	if err := s.API.ApproveChatJoinRequest(ctx, &telego.ApproveChatJoinRequestParams{ChatID: chat(e.Group), UserID: e.User}); err != nil {
		return "Telegram 批准入群失败，可能申请已过期或已被处理。", nil
	}
	if err := s.Store.SetEntry(ctx, e, "done", 0, e.Prompt); err != nil {
		return "", err
	}
	_ = s.Store.AuditAction(ctx, e.Group, user, "GO_ENTRY_ADMIN_APPROVED", fmt.Sprintf("user=%d entry=%d", e.User, e.ID))
	return "✅ 已直接批准该成员入群。", nil
}

func (s *Service) openTodoReportCard(ctx context.Context, q *telego.CallbackQuery, gid, user int64, member telego.ChatMember, rawID string) error {
	if !canDecide(member) && !permitted(member, "/files") {
		return s.API.AnswerCallbackQuery(ctx, &telego.AnswerCallbackQueryParams{CallbackQueryID: q.ID, Text: "处理举报需要「删除消息」或「限制成员」权限。", ShowAlert: true})
	}
	id, err := strconv.ParseInt(rawID, 10, 64)
	if err != nil || id <= 0 {
		return nil
	}
	r, err := s.Store.Report(ctx, id)
	if err != nil || r.Group != gid || r.State != "pending" {
		return s.API.AnswerCallbackQuery(ctx, &telego.AnswerCallbackQueryParams{CallbackQueryID: q.ID, Text: "该举报已处理或已失效。", ShowAlert: true})
	}
	link := ""
	if r.Group < -1000000000000 {
		link = fmt.Sprintf("\nhttps://t.me/c/%d/%d", -r.Group-1000000000000, r.Message)
	}
	body := fmt.Sprintf("📣 待办举报 #%d · 群 %d · 消息 %d · 目标 %d%s", r.ID, r.Group, r.Message, r.Target, link)
	sent, err := s.API.SendMessage(ctx, &telego.SendMessageParams{
		ChatID: chat(user), Text: body,
		ReplyMarkup: keyboard(
			telego.InlineKeyboardButton{Text: "删消息", CallbackData: fmt.Sprintf("rr:%d:delete", r.ID)},
			telego.InlineKeyboardButton{Text: "禁言 1h", CallbackData: fmt.Sprintf("rr:%d:mute", r.ID)},
			telego.InlineKeyboardButton{Text: "封禁", CallbackData: fmt.Sprintf("rr:%d:ban", r.ID)},
			telego.InlineKeyboardButton{Text: "忽略", CallbackData: fmt.Sprintf("rr:%d:dismiss", r.ID)},
		),
	})
	if err != nil || sent == nil {
		return err
	}
	if err := s.Store.RegisterNoticeCard(ctx, r.ID, user, "report", sent.MessageID); err != nil {
		return err
	}
	return s.API.AnswerCallbackQuery(ctx, &telego.AnswerCallbackQueryParams{CallbackQueryID: q.ID, Text: "已弹出举报裁决卡片。"})
}

func (s *Service) startPanelWizard(ctx context.Context, q *telego.CallbackQuery, gid, user int64, member telego.ChatMember, action string) error {
	var prompt string
	switch action {
	case "drytest":
		prompt = "🔬 <b>规则试跑演练</b>\n\n发一段你想测试的广告/消息给我，我只分析命中结果、绝不真的拉环处罚～\n发送 <code>/cancel</code> 取消。"
	case "welcome":
		if !permitted(member, "/files") {
			return s.API.AnswerCallbackQuery(ctx, &telego.AnswerCallbackQueryParams{CallbackQueryID: q.ID, Text: "需要「删除消息」权限。", ShowAlert: true})
		}
		prompt = "👋 <b>设置入群欢迎语</b>\n\n请直接发送欢迎语内容（最多 1000 字），支持变量 <code>{user}</code> 和 <code>{group}</code>。\n发送 <code>/cancel</code> 取消。"
	case "rules":
		if !permitted(member, "/files") {
			return s.API.AnswerCallbackQuery(ctx, &telego.AnswerCallbackQueryParams{CallbackQueryID: q.ID, Text: "需要「删除消息」权限。", ShowAlert: true})
		}
		prompt = "📜 <b>设置本群群规</b>\n\n请直接发送群规文本（最多 3000 字）。\n发送 <code>/cancel</code> 取消。"
	case "rule_add":
		if !permitted(member, "/rule") {
			return s.API.AnswerCallbackQuery(ctx, &telego.AnswerCallbackQueryParams{CallbackQueryID: q.ID, Text: "需要「删除消息」权限。", ShowAlert: true})
		}
		prompt = "➕ <b>添加本地拦截规则</b>\n\n请直接发送要拦截的关键词、域名（如 <code>evil.com</code>）或 <code>@账号</code>，系统会自动识别类型。\n发送 <code>/cancel</code> 取消。"
	case "domains":
		if !permitted(member, "/govern") {
			return s.API.AnswerCallbackQuery(ctx, &telego.AnswerCallbackQueryParams{CallbackQueryID: q.ID, Text: "需要「删除消息」权限。", ShowAlert: true})
		}
		prompt = "🌐 <b>设置外链白名单域名</b>\n\n请直接发送允许放行的域名（多个用空格或逗号分隔，如 <code>github.com t.me</code>）。\n发送 <code>/cancel</code> 取消。"
	case "logchannel":
		if !permitted(member, "/logchannel") {
			return s.API.AnswerCallbackQuery(ctx, &telego.AnswerCallbackQueryParams{CallbackQueryID: q.ID, Text: "仅群主可绑定日志频道。", ShowAlert: true})
		}
		prompt = "📢 <b>绑定群管日志频道</b>\n\n请先将机器人加入目标频道并授予发布权限，然后直接发送频道 ID（如 <code>-100xxxxxxxxxx</code>）或转发一条该频道的消息。\n发送 <code>/cancel</code> 取消。"
	default:
		return nil
	}
	s.setWizard(user, gid, action)
	_, _ = s.API.SendMessage(ctx, &telego.SendMessageParams{
		ChatID: chat(user), Text: prompt, ParseMode: telego.ModeHTML,
	})
	return s.API.AnswerCallbackQuery(ctx, &telego.AnswerCallbackQueryParams{CallbackQueryID: q.ID})
}

func (s *Service) renderGroupList(ctx context.Context, user int64, page int) (string, *telego.InlineKeyboardMarkup, error) {
	items, err := s.Store.Groups(ctx)
	if err != nil {
		return "", nil, err
	}
	var allowed []storage.GroupItem
	for _, g := range items {
		if s.Config.AllowsGroup(strconv.FormatInt(g.ID, 10)) {
			allowed = append(allowed, g)
		}
	}

	// Bounded concurrent permission check (max 6 goroutines) so large group lists stay fast.
	results := make([]bool, len(allowed))
	sem := make(chan struct{}, 6)
	var wg sync.WaitGroup
	for i, g := range allowed {
		wg.Add(1)
		sem <- struct{}{}
		go func(idx int, gid int64) {
			defer wg.Done()
			defer func() { <-sem }()
			call, cancel := context.WithTimeout(ctx, 4*time.Second)
			defer cancel()
			m, mErr := s.member(call, gid, user)
			if mErr == nil && isGroupAdmin(m) {
				results[idx] = true
			}
		}(i, g.ID)
	}
	wg.Wait()

	var managed []storage.GroupItem
	for i, ok := range results {
		if ok {
			managed = append(managed, allowed[i])
		}
	}

	const perPage = 8
	total := len(managed)
	totalPages := (total + perPage - 1) / perPage
	if totalPages == 0 {
		totalPages = 1
	}
	if page >= totalPages {
		page = totalPages - 1
	}
	if page < 0 {
		page = 0
	}

	var rows [][]telego.InlineKeyboardButton
	if total > 0 {
		start := page * perPage
		end := min(start+perPage, total)
		for i := start; i < end; i++ {
			g := managed[i]
			call, cancel := context.WithTimeout(ctx, 3*time.Second)
			if info, infoErr := s.API.GetChat(call, &telego.GetChatParams{ChatID: chat(g.ID)}); infoErr == nil && info != nil && strings.TrimSpace(info.Title) != "" && info.Title != g.Name {
				g.Name = info.Title
				_ = s.Store.UpsertGroup(call, g.ID, info.Title)
			}
			cancel()
			rows = append(rows, []telego.InlineKeyboardButton{
				{Text: "👥 " + groupDisplayName(g.Name, g.ID), CallbackData: fmt.Sprintf("pm:g:%d:home", g.ID)},
			})
		}
	}

	if totalPages > 1 {
		var nav []telego.InlineKeyboardButton
		if page > 0 {
			nav = append(nav, telego.InlineKeyboardButton{Text: "⬅️ 上一页", CallbackData: fmt.Sprintf("pm:groups:%d", page-1)})
		}
		if page+1 < totalPages {
			nav = append(nav, telego.InlineKeyboardButton{Text: "下一页 ➡️", CallbackData: fmt.Sprintf("pm:groups:%d", page+1)})
		}
		if len(nav) > 0 {
			rows = append(rows, nav)
		}
	}

	var text string
	if total == 0 {
		text = "<b>⚙️ 我的管理群组</b>\n\n暂时还没看到你管理的群呢。\n先把我拉进超级群设为管理员，在群里发一次 <code>/setbot</code> 就会出现在这里啦。"
	} else {
		text = fmt.Sprintf("<b>⚙️ 我的管理群组</b>（共 %d 个 · 第 %d/%d 页）\n\n挑一个群来配置吧：", total, page+1, totalPages)
	}
	rows = append(rows, []telego.InlineKeyboardButton{
		{Text: "🔄 刷新列表", CallbackData: fmt.Sprintf("pm:groups:%d", page)},
		{Text: "🏠 返回主页", CallbackData: "pm:home"},
	})
	return text, &telego.InlineKeyboardMarkup{InlineKeyboard: rows}, nil
}

func (s *Service) renderGroupPanel(ctx context.Context, gid int64, page string) (string, *telego.InlineKeyboardMarkup, error) {
	g, err := s.Store.Group(ctx, gid)
	if err != nil {
		return "", nil, err
	}
	controls, err := s.Store.Controls(ctx, gid)
	if err != nil {
		return "", nil, err
	}
	content, err := s.Store.ContentPolicy(ctx, gid)
	if err != nil {
		return "", nil, err
	}
	comm, err := s.Store.Community(ctx, gid)
	if err != nil {
		return "", nil, err
	}
	guard, err := s.Store.AdvancedGuard(ctx, gid)
	if err != nil {
		return "", nil, err
	}
	dry, err := s.Store.DryRun(ctx, gid)
	if err != nil {
		return "", nil, err
	}
	reports, err := s.Store.ReportEnabled(ctx, gid)
	if err != nil {
		return "", nil, err
	}
	logCh, err := s.Store.LogChannel(ctx, gid)
	if err != nil {
		return "", nil, err
	}
	rules, err := s.Store.TextRules(ctx, gid)
	if err != nil {
		return "", nil, err
	}

	title := html.EscapeString(groupDisplayName(g.Name, gid))
	btn := func(label, action string) telego.InlineKeyboardButton {
		return telego.InlineKeyboardButton{Text: label, CallbackData: fmt.Sprintf("pm:g:%d:%s", gid, action)}
	}

	switch page {
	case "todo":
		appeals, err := s.Store.PendingAppeals(ctx, gid, 8)
		if err != nil {
			return "", nil, err
		}
		reps, err := s.Store.PendingReports(ctx, gid, 8)
		if err != nil {
			return "", nil, err
		}
		entries, err := s.Store.PendingEntries(ctx, gid, 8)
		if err != nil {
			return "", nil, err
		}
		var lines []string
		lines = append(lines, fmt.Sprintf("<b>📋 待办中心 · %s</b>\n", title))
		var rows [][]telego.InlineKeyboardButton
		if len(appeals) == 0 && len(reps) == 0 && len(entries) == 0 {
			lines = append(lines, "✨ 太清净啦～当前没有积压的申诉、举报或入群申请，喝杯咖啡休息会儿吧。")
		} else {
			if len(entries) > 0 {
				lines = append(lines, fmt.Sprintf("<b>🚪 待审批入群申请（%d 条）</b>", len(entries)))
				for _, e := range entries {
					name := strings.TrimSpace(e.First + " " + e.Last)
					if name == "" {
						name = fmt.Sprintf("用户 %d", e.User)
					}
					lines = append(lines, fmt.Sprintf("• #%d · %s（<code>%d</code>）", e.ID, html.EscapeString(name), e.User))
					rows = append(rows, []telego.InlineKeyboardButton{
						btn(fmt.Sprintf("✅ 直接批准入群 #%d · %s", e.ID, clipLabel(name, 12)), fmt.Sprintf("approve_entry:%d", e.ID)),
					})
				}
			}
			if len(appeals) > 0 {
				lines = append(lines, fmt.Sprintf("<b>🛡️ 待裁决申诉（%d 条）</b>", len(appeals)))
				for _, c := range appeals {
					lines = append(lines, fmt.Sprintf("• #%d · %s（<code>%d</code>）· %s", c.ID, html.EscapeString(c.Name), c.User, html.EscapeString(clipLabel(c.Reason, 24))))
					rows = append(rows, []telego.InlineKeyboardButton{
						btn(fmt.Sprintf("🛡️ 裁决申诉 #%d · %s", c.ID, clipLabel(c.Name, 12)), fmt.Sprintf("open_appeal:%d", c.ID)),
					})
				}
			}
			if len(reps) > 0 {
				lines = append(lines, fmt.Sprintf("\n<b>📣 待处理举报（%d 条）</b>", len(reps)))
				for _, r := range reps {
					lines = append(lines, fmt.Sprintf("• #%d · 消息 %d · 目标 <code>%d</code>", r.ID, r.Message, r.Target))
					rows = append(rows, []telego.InlineKeyboardButton{
						btn(fmt.Sprintf("📣 处理举报 #%d · 消息 %d", r.ID, r.Message), fmt.Sprintf("open_report:%d", r.ID)),
					})
				}
			}
		}
		rows = append(rows, []telego.InlineKeyboardButton{
			btn("🔄 刷新待办", "todo"),
			btn("⬅️ 返回群总览", "home"),
		})
		return strings.Join(lines, "\n"), &telego.InlineKeyboardMarkup{InlineKeyboard: rows}, nil

	case "selfcheck":
		report, err := s.selfCheckReport(ctx, gid)
		if err != nil {
			return "", nil, err
		}
		rows := [][]telego.InlineKeyboardButton{
			{btn("🔄 重新自检", "selfcheck"), btn("⬅️ 返回群总览", "home")},
		}
		return report, &telego.InlineKeyboardMarkup{InlineKeyboard: rows}, nil

	case "hybrid":
		pool := parseHybridModes(guard.HybridModes)
		has := func(m string) bool {
			for _, x := range pool {
				if x == m {
					return true
				}
			}
			return false
		}
		text := fmt.Sprintf("<b>🎲 混合验证方式池 · %s</b>\n\n"+
			"勾选你想加入随机池的验证方式（至少保留 1 项）。启用「🎲 混合验证」后，每位新成员入群都会从中随机抽一种出题～\n\n"+
			"• 当前已选：<b>%s</b>",
			title, hybridPoolLabel(pool))
		rows := [][]telego.InlineKeyboardButton{
			{btn("🧮 算术验证："+onOffBadge(has("compute")), "set:hybrid:compute"), btn("😀 渐进表情："+onOffBadge(has("emoji")), "set:hybrid:emoji")},
			{btn("📢 关注频道："+onOffBadge(has("joinChannel")), "set:hybrid:joinChannel"), btn("🛡 高防图片："+onOffBadge(has("highDefense")), "set:hybrid:highDefense")},
			{btn("✅ 启用混合验证", "set:verify:hybrid"), btn("⬅️ 返回验证设置", "verify")},
		}
		return text, &telego.InlineKeyboardMarkup{InlineKeyboard: rows}, nil

	case "verify":
		active := "off"
		if g.Verify {
			active = g.Mode
		}
		mark := func(mode, label string) string {
			if active == mode {
				return "✅ " + label
			}
			return label
		}
		pool := parseHybridModes(guard.HybridModes)
		locLabel := "💬 群内直接出题"
		if guard.VerifyInDM {
			locLabel = "📩 群内跳转按钮 → 私聊出题（仅本人有效）"
		}
		text := fmt.Sprintf("<b>🔐 入群验证设置 · %s</b>\n\n"+
			"• 当前模式：<b>%s</b>\n"+
			"• 出题位置：<b>%s</b>\n"+
			"• 混合验证池：<b>%s</b>\n"+
			"• 开启「📩 私聊跳转验证」后，算术/表情/关注频道均改为在群内发一条跳转按钮（仅目标用户本人有效），点进私聊作答，通过或超时自动清理。\n"+
			"• 门外入群审批：<b>%s</b>（配合需审批邀请链接生效）",
			title, verifyModeLabel(g.Verify, g.Mode), locLabel, hybridPoolLabel(pool), onOffText(comm.Entry))
		rows := [][]telego.InlineKeyboardButton{
			{btn(mark("compute", "🧮 算术验证"), "set:verify:compute"), btn(mark("emoji", "😀 渐进表情"), "set:verify:emoji")},
			{btn(mark("joinChannel", "📢 关注频道"), "set:verify:joinChannel"), btn(mark("highDefense", "🛡 高防图片"), "set:verify:highDefense")},
			{btn(mark("hybrid", "🎲 混合随机"), "set:verify:hybrid"), btn("⚙️ 配置混合池", "hybrid")},
			{btn("📩 私聊跳转验证："+onOffBadge(guard.VerifyInDM), "set:verify:dm"), btn("🚪 门外审批："+onOffBadge(comm.Entry), "set:toggle:entry")},
			{btn(mark("off", "❌ 关闭验证"), "set:verify:off"), btn("⬅️ 返回群总览", "home")},
		}
		return text, &telego.InlineKeyboardMarkup{InlineKeyboard: rows}, nil

	case "guard":
		newbieLabel := "关闭"
		if guard.NewbieMinutes > 0 {
			newbieLabel = fmt.Sprintf("%d 分钟", guard.NewbieMinutes)
		}
		nightLabel := "❌ 关闭"
		if guard.NightEnabled {
			nightLabel = fmt.Sprintf("✅ %02d:00–%02d:00 (UTC+8)", guard.NightStart, guard.NightEnd)
		}
		text := fmt.Sprintf("<b>🔒 超强防广告 · 内容锁 · 夜间模式 · %s</b>\n\n"+
			"• 内置反混淆防广告（同音/形近/大写金额/拆字/诱导引流/按钮）：<b>%s</b>（处罚：<b>%s</b>）\n"+
			"• 内容锁：禁转发 <b>%s</b> · 禁媒体 <b>%s</b> · 禁外链 <b>%s</b>\n"+
			"• 新人冷启动保护（禁转发/媒体/外链）：<b>%s</b>\n"+
			"• 警告阶梯：删消息自动警告 <b>%s</b> · 满 <b>%d</b> 次自动 <b>%s</b>（附申诉按钮）\n"+
			"• 夜间定时静默：<b>%s</b>（不误解手动全员禁言）",
			title, onOffText(guard.BuiltinAds), builtinActionLabel(guard.BuiltinAction),
			onOffBadge(guard.LockForward), onOffBadge(guard.LockMedia), onOffBadge(guard.LockLink),
			newbieLabel, onOffBadge(guard.AutoWarn), guard.WarnLimit, warnActionLabel(guard.WarnAction), nightLabel)
		rows := [][]telego.InlineKeyboardButton{
			{btn("🛡️ 内置超强防广告："+onOffBadge(guard.BuiltinAds), "set:guard:builtin"), btn("⚖️ 广告处罚："+builtinActionLabel(guard.BuiltinAction), "set:guard:builtin_act")},
			{btn("🚫 禁转发："+onOffBadge(guard.LockForward), "set:guard:fwd"), btn("🖼️ 禁媒体："+onOffBadge(guard.LockMedia), "set:guard:media")},
			{btn("🔗 禁外链："+onOffBadge(guard.LockLink), "set:guard:link"), btn("🐣 新人保护："+newbieLabel, "set:guard:newbie")},
			{btn(fmt.Sprintf("⚠️ 警告阈值：%d 次", guard.WarnLimit), "set:guard:warnlim"), btn("⚖️ 满警告："+warnActionLabel(guard.WarnAction), "set:guard:warnact")},
			{btn("⚠️ 删消息自动警告："+onOffBadge(guard.AutoWarn), "set:guard:autowarn"), btn("🌙 夜间静默："+onOffBadge(guard.NightEnabled), "set:guard:night")},
			{btn("⬅️ 返回群总览", "home")},
		}
		return text, &telego.InlineKeyboardMarkup{InlineKeyboard: rows}, nil

	case "spam":
		text := fmt.Sprintf("<b>🛡️ 反垃圾与内容治理 · %s</b>\n\n"+
			"• 拉人链 / 短链 / 风险外链拦截：<b>%s</b>\n"+
			"• 跨账号矩阵重复广告：<b>%s</b>（联动防轰炸：<b>%s</b>）\n"+
			"• 非目标语系刷屏拦截：<b>%s</b>\n"+
			"• 成员 Bio 广告抽检：<b>%s</b>\n"+
			"• 高危可执行附件（.apk/.exe 等）：<b>%s</b>\n"+
			"• 试运行模式（仅观察不处罚）：<b>%s</b>",
			title, onOffText(content.Links), onOffText(content.Matrix), onOffText(content.MatrixRaid),
			onOffText(content.Scripts), onOffText(comm.Bio), fileModeLabel(controls.Files), dryRunText(dry))
		rows := [][]telego.InlineKeyboardButton{
			{btn("🔗 风险/拉人链："+onOffBadge(content.Links), "set:toggle:links"), btn("🔁 矩阵广告："+onOffBadge(content.Matrix), "set:toggle:matrix")},
			{btn("🚨 矩阵防轰炸："+onOffBadge(content.MatrixRaid), "set:toggle:matrixraid"), btn("🌐 外语刷屏："+onOffBadge(content.Scripts), "set:toggle:scripts")},
			{btn("🧬 Bio 抽检："+onOffBadge(comm.Bio), "set:toggle:bio"), btn("📎 高危附件："+fileModeLabel(controls.Files), "set:cycle:files")},
			{btn("🧪 试运行："+dryRunBadge(dry), "set:toggle:dryrun"), btn("🌐 白名单域名", "wiz:domains")},
			{btn("🔬 规则试跑演练", "wiz:drytest"), btn("⬅️ 返回群总览", "home")},
		}
		return text, &telego.InlineKeyboardMarkup{InlineKeyboard: rows}, nil

	case "content":
		welcomeStatus := "❌ 未开启"
		if comm.Welcome != "" {
			welcomeStatus = fmt.Sprintf("✅ 已开启（%d 秒自毁）", comm.TTL)
		}
		rulesStatus := "❌ 未设置"
		if comm.Rules != "" {
			rulesStatus = fmt.Sprintf("✅ 已设置（%d 字）", utf8.RuneCountInString(comm.Rules))
		}
		logLabel := "❌ 未绑定"
		if logCh != 0 {
			logLabel = fmt.Sprintf("<code>%d</code>", logCh)
		}
		slowLabel := "关闭"
		if controls.Slow > 0 {
			slowLabel = fmt.Sprintf("%d 秒", controls.Slow)
		}
		text := fmt.Sprintf("<b>💬 欢迎语 · 群规 · 关键词 · 日志 · %s</b>\n\n"+
			"• 入群欢迎语：<b>%s</b>\n"+
			"• 群规：<b>%s</b>\n"+
			"• 本地拦截规则：<b>%d 条</b>\n"+
			"• 日志频道：%s\n"+
			"• 慢速模式：<b>%s</b>\n"+
			"• 清理全类系统消息：<b>%s</b> · 成员举报：<b>%s</b>",
			title, welcomeStatus, rulesStatus, len(rules.Rules), logLabel, slowLabel,
			onOffBadge(controls.Cleanup), onOffBadge(reports))
		rows := [][]telego.InlineKeyboardButton{
			{btn("👋 设置欢迎语", "wiz:welcome"), btn("❌ 关闭欢迎语", "set:clear:welcome")},
			{btn("⏱ 欢迎语自毁："+fmt.Sprintf("%ds", comm.TTL), "set:cycle:wttl"), btn("⏱ 慢速模式："+slowLabel, "set:cycle:slow")},
			{btn("📜 设置群规", "wiz:rules"), btn("❌ 清空群规", "set:clear:rules")},
			{btn("➕ 添加关键词/域名", "wiz:rule_add"), btn("📋 管理规则列表", "rules_list")},
			{btn("📢 绑定日志频道", "wiz:logchannel"), btn("❌ 解绑日志", "set:clear:log")},
			{btn("🧹 清理消息："+onOffBadge(controls.Cleanup), "set:toggle:cleanup"), btn("📣 举报："+onOffBadge(reports), "set:toggle:reports")},
			{btn("🔒 全员禁言", "set:chatlock:on"), btn("🔓 解除全员禁言", "set:chatlock:off")},
			{btn("⬅️ 返回群总览", "home")},
		}
		return text, &telego.InlineKeyboardMarkup{InlineKeyboard: rows}, nil

	case "rules_list":
		var lines []string
		lines = append(lines, fmt.Sprintf("<b>📋 本地拦截规则 · %s</b>（共 %d 条）\n", title, len(rules.Rules)))
		var rows [][]telego.InlineKeyboardButton
		if len(rules.Rules) == 0 {
			lines = append(lines, "暂无规则，点下方按钮可以随时加关键词、域名或 @账号。")
		} else {
			for i, r := range rules.Rules {
				lines = append(lines, fmt.Sprintf("• <code>#%d</code> [%s] %s", r.ID, html.EscapeString(r.Kind), html.EscapeString(r.Value)))
				if i < 12 {
					rows = append(rows, []telego.InlineKeyboardButton{
						btn(fmt.Sprintf("🗑️ 删除 #%d · %s", r.ID, clipLabel(r.Value, 18)), fmt.Sprintf("set:delrule:%d", r.ID)),
					})
				}
			}
		}
		rows = append(rows, []telego.InlineKeyboardButton{
			btn("➕ 添加规则", "wiz:rule_add"),
			btn("⬅️ 返回内容设置", "content"),
		})
		return strings.Join(lines, "\n"), &telego.InlineKeyboardMarkup{InlineKeyboard: rows}, nil

	default:
		appeals, _ := s.Store.PendingAppeals(ctx, gid, 10)
		reps, _ := s.Store.PendingReports(ctx, gid, 10)
		todoCount := len(appeals) + len(reps)
		todoBtn := "📋 待办中心"
		if todoCount > 0 {
			todoBtn = fmt.Sprintf("📋 待办中心 (%d)", todoCount)
		}
		logLabel := "未绑定"
		if logCh != 0 {
			logLabel = fmt.Sprintf("<code>%d</code>", logCh)
		}
		welcomeBadge := "❌"
		if comm.Welcome != "" {
			welcomeBadge = "✅"
		}
		text := fmt.Sprintf("<b>💣 群组控制台 · %s</b>\n<code>ID: %d</code>\n\n"+
			"• 入群验证：<b>%s</b> · 门外审批：<b>%s</b>\n"+
			"• 超强防广告：<b>%s</b> · 内容锁(转/媒/链)：<b>%s/%s/%s</b>\n"+
			"• 反垃圾：外链 <b>%s</b> · 矩阵 <b>%s</b> · 外语 <b>%s</b> · Bio <b>%s</b>\n"+
			"• 欢迎语 <b>%s</b> · 清理 <b>%s</b> · 举报 <b>%s</b> · 夜间 <b>%s</b>\n"+
			"• 试运行：<b>%s</b> · 日志频道：%s · 规则 <b>%d</b> 条",
			title, gid,
			verifyModeLabel(g.Verify, g.Mode), onOffBadge(comm.Entry),
			onOffBadge(guard.BuiltinAds), onOffBadge(guard.LockForward), onOffBadge(guard.LockMedia), onOffBadge(guard.LockLink),
			onOffBadge(content.Links), onOffBadge(content.Matrix), onOffBadge(content.Scripts), onOffBadge(comm.Bio),
			welcomeBadge, onOffBadge(controls.Cleanup), onOffBadge(reports), onOffBadge(guard.NightEnabled),
			dryRunText(dry), logLabel, len(rules.Rules))
		rows := [][]telego.InlineKeyboardButton{
			{btn(todoBtn, "todo"), btn("🩺 权限自检", "selfcheck")},
			{btn("🔐 入群验证", "verify"), btn("🔒 防广告与内容锁", "guard")},
			{btn("🛡️ 反垃圾治理", "spam"), btn("💬 欢迎语/群规/日志", "content")},
			{btn("🔄 刷新状态", "home"), {Text: "⬅️ 切换群组", CallbackData: "pm:groups:0"}},
			{{Text: "🏠 返回主页", CallbackData: "pm:home"}, {Text: "🗑️ 关闭面板", CallbackData: "pm:close"}},
		}
		return text, &telego.InlineKeyboardMarkup{InlineKeyboard: rows}, nil
	}
}

func (s *Service) applyPanelAction(ctx context.Context, gid, actor int64, member telego.ChatMember, args []string) (string, string, error) {
	if len(args) < 2 {
		return "home", "", nil
	}
	kind, val := args[0], args[1]
	g, err := s.Store.Group(ctx, gid)
	if err != nil {
		return "home", "", err
	}
	switch kind {
	case "verify":
		if !permitted(member, "/verification") {
			return "verify", "需要本群「限制成员」管理员权限。", nil
		}
		switch val {
		case "dm":
			guard, err := s.Store.AdvancedGuard(ctx, gid)
			if err != nil {
				return "verify", "", err
			}
			guard.VerifyInDM = !guard.VerifyInDM
			if err := s.Store.SaveAdvancedGuard(ctx, gid, guard); err != nil {
				return "verify", "", err
			}
			_ = s.Store.AuditAction(ctx, gid, actor, "GO_SETTINGS", fmt.Sprintf("panel verify_in_dm=%t", guard.VerifyInDM))
			return "verify", "", nil
		case "joinChannel":
			if _, err := s.linkedChannel(ctx, gid); err != nil {
				return "verify", "当前群未绑定可访问的公开关联频道。", nil
			}
		case "compute", "emoji", "highDefense", "hybrid", "off":
		default:
			return "verify", "未知验证方式。", nil
		}
		if err := s.Store.SetGroupOption(ctx, gid, g.Name, "verification", val); err != nil {
			return "verify", "", err
		}
		_ = s.Store.AuditAction(ctx, gid, actor, "GO_SETTINGS", "panel verification="+val)
		return "verify", "", nil

	case "hybrid":
		if !permitted(member, "/verification") {
			return "hybrid", "需要本群「限制成员」管理员权限。", nil
		}
		guard, err := s.Store.AdvancedGuard(ctx, gid)
		if err != nil {
			return "hybrid", "", err
		}
		guard.HybridModes = toggleHybridMode(guard.HybridModes, val)
		if err := s.Store.SaveAdvancedGuard(ctx, gid, guard); err != nil {
			return "hybrid", "", err
		}
		_ = s.Store.AuditAction(ctx, gid, actor, "GO_SETTINGS", "panel hybrid="+guard.HybridModes)
		return "hybrid", "", nil

	case "guard":
		guard, err := s.Store.AdvancedGuard(ctx, gid)
		if err != nil {
			return "guard", "", err
		}
		switch val {
		case "builtin":
			if guard.BuiltinAction != "delete" && !canDecide(member) {
				return "guard", "当前广告处罚含禁言/封禁，需要「限制成员」权限。", nil
			}
			if !permitted(member, "/files") {
				return "guard", "需要本群「删除消息」管理员权限。", nil
			}
			guard.BuiltinAds = !guard.BuiltinAds
		case "builtin_act":
			if !canDecide(member) {
				return "guard", "调整自动禁言/封禁处罚需要「限制成员」权限。", nil
			}
			switch guard.BuiltinAction {
			case "delete":
				guard.BuiltinAction = "warn"
			case "warn":
				guard.BuiltinAction = "mute"
			case "mute":
				guard.BuiltinAction = "ban"
			default:
				guard.BuiltinAction = "delete"
			}
		case "fwd":
			if !permitted(member, "/files") {
				return "guard", "需要本群「删除消息」管理员权限。", nil
			}
			guard.LockForward = !guard.LockForward
		case "media":
			if !permitted(member, "/files") {
				return "guard", "需要本群「删除消息」管理员权限。", nil
			}
			guard.LockMedia = !guard.LockMedia
		case "link":
			if !permitted(member, "/files") {
				return "guard", "需要本群「删除消息」管理员权限。", nil
			}
			guard.LockLink = !guard.LockLink
		case "newbie":
			if !permitted(member, "/files") {
				return "guard", "需要本群「删除消息」管理员权限。", nil
			}
			switch guard.NewbieMinutes {
			case 0:
				guard.NewbieMinutes = 5
			case 5:
				guard.NewbieMinutes = 10
			case 10:
				guard.NewbieMinutes = 30
			default:
				guard.NewbieMinutes = 0
			}
		case "warnlim":
			if !canDecide(member) {
				return "guard", "需要本群「限制成员」管理员权限。", nil
			}
			if guard.WarnLimit == 3 {
				guard.WarnLimit = 5
			} else {
				guard.WarnLimit = 3
			}
		case "warnact":
			if !canDecide(member) {
				return "guard", "需要本群「限制成员」管理员权限。", nil
			}
			if guard.WarnAction == "mute" {
				guard.WarnAction = "ban"
			} else {
				guard.WarnAction = "mute"
			}
		case "autowarn":
			if !canDecide(member) {
				return "guard", "开启违规自动警告升级需要「限制成员」权限。", nil
			}
			guard.AutoWarn = !guard.AutoWarn
		case "night":
			if !canDecide(member) {
				return "guard", "需要本群「限制成员」管理员权限。", nil
			}
			guard.NightEnabled = !guard.NightEnabled
		default:
			return "guard", "", nil
		}
		if err := s.Store.SaveAdvancedGuard(ctx, gid, guard); err != nil {
			return "guard", "", err
		}
		_ = s.Store.AuditAction(ctx, gid, actor, "GO_SETTINGS", "panel guard "+val)
		return "guard", "", nil

	case "clear":
		switch val {
		case "welcome":
			if !permitted(member, "/files") {
				return "content", "需要「删除消息」权限。", nil
			}
			if err := s.Store.SetCommunity(ctx, gid, "welcome", nil, 60); err != nil {
				return "content", "", err
			}
			return "content", "已关闭入群欢迎语。", nil
		case "rules":
			if !permitted(member, "/files") {
				return "content", "需要「删除消息」权限。", nil
			}
			if err := s.Store.SetCommunity(ctx, gid, "rules", nil, 0); err != nil {
				return "content", "", err
			}
			return "content", "已清空群规。", nil
		case "log":
			if !permitted(member, "/logchannel") {
				return "content", "仅群主可解绑日志频道。", nil
			}
			if err := s.Store.SetLogChannel(ctx, gid, 0); err != nil {
				return "content", "", err
			}
			return "content", "已解绑日志频道。", nil
		}

	case "delrule":
		if !permitted(member, "/rule") {
			return "rules_list", "需要「删除消息」权限。", nil
		}
		id, err := strconv.ParseInt(val, 10, 64)
		if err != nil || id <= 0 {
			return "rules_list", "规则编号无效。", nil
		}
		if err := s.Store.SetTextRule(ctx, gid, storage.TextRule{ID: id}, "del"); err != nil {
			return "rules_list", "", err
		}
		return "rules_list", "", nil

	case "toggle":
		switch val {
		case "entry":
			a, ok := member.(*telego.ChatMemberAdministrator)
			if member.MemberStatus() != telego.MemberStatusCreator && (!ok || !a.CanInviteUsers) {
				return "verify", "需要本群「邀请用户」管理员权限。", nil
			}
			comm, err := s.Store.Community(ctx, gid)
			if err != nil {
				return "verify", "", err
			}
			if err := s.Store.SetCommunity(ctx, gid, "entry", !comm.Entry, 0); err != nil {
				return "verify", "", err
			}
			_ = s.Store.AuditAction(ctx, gid, actor, "GO_SETTINGS", fmt.Sprintf("panel entry=%t", !comm.Entry))
			return "verify", "", nil

		case "links", "matrix", "matrixraid", "scripts":
			if val == "matrix" || val == "matrixraid" {
				if !canDecide(member) || !permitted(member, "/govern") {
					return "spam", "需要本群「删除消息」和「限制成员」管理员权限。", nil
				}
			} else if !permitted(member, "/govern") {
				return "spam", "需要本群「删除消息」管理员权限。", nil
			}
			cp, err := s.Store.ContentPolicy(ctx, gid)
			if err != nil {
				return "spam", "", err
			}
			var next bool
			switch val {
			case "links":
				next = !cp.Links
			case "matrix":
				next = !cp.Matrix
			case "matrixraid":
				next = !cp.MatrixRaid
			case "scripts":
				next = !cp.Scripts
			}
			if err := s.Store.SetContentOption(ctx, gid, val, next); err != nil {
				return "spam", "", err
			}
			_ = s.Store.AuditAction(ctx, gid, actor, "GO_SETTINGS", fmt.Sprintf("panel %s=%t", val, next))
			return "spam", "", nil

		case "bio":
			if !canDecide(member) || !permitted(member, "/files") {
				return "spam", "需要本群「删除消息」和「限制成员」管理员权限。", nil
			}
			comm, err := s.Store.Community(ctx, gid)
			if err != nil {
				return "spam", "", err
			}
			if err := s.Store.SetCommunity(ctx, gid, "bio", !comm.Bio, 0); err != nil {
				return "spam", "", err
			}
			_ = s.Store.AuditAction(ctx, gid, actor, "GO_SETTINGS", fmt.Sprintf("panel bio=%t", !comm.Bio))
			return "spam", "", nil

		case "dryrun":
			if !permitted(member, "/dryrun") {
				return "spam", "需要本群「限制成员」管理员权限。", nil
			}
			dry, err := s.Store.DryRun(ctx, gid)
			if err != nil {
				return "spam", "", err
			}
			if err := s.Store.SetDryRun(ctx, gid, !dry); err != nil {
				return "spam", "", err
			}
			_ = s.Store.AuditAction(ctx, gid, actor, "GO_SETTINGS", fmt.Sprintf("panel dryrun=%t", !dry))
			return "spam", "", nil

		case "cleanup":
			if !permitted(member, "/cleanup") {
				return "content", "需要本群「删除消息」管理员权限。", nil
			}
			controls, err := s.Store.Controls(ctx, gid)
			if err != nil {
				return "content", "", err
			}
			next := "open"
			if controls.Cleanup {
				next = "close"
			}
			if err := s.Store.SetGroupOption(ctx, gid, g.Name, "cleanup", next); err != nil {
				return "content", "", err
			}
			_ = s.Store.AuditAction(ctx, gid, actor, "GO_SETTINGS", "panel cleanup="+next)
			return "content", "", nil

		case "reports":
			if !permitted(member, "/reportmode") {
				return "content", "需要本群「删除消息」管理员权限。", nil
			}
			enabled, err := s.Store.ReportEnabled(ctx, gid)
			if err != nil {
				return "content", "", err
			}
			next := "open"
			if enabled {
				next = "close"
			}
			if err := s.Store.SetGroupOption(ctx, gid, g.Name, "reports", next); err != nil {
				return "content", "", err
			}
			_ = s.Store.AuditAction(ctx, gid, actor, "GO_SETTINGS", "panel reports="+next)
			return "content", "", nil
		}

	case "cycle":
		switch val {
		case "files":
			if !permitted(member, "/files") {
				return "spam", "需要本群「删除消息」管理员权限。", nil
			}
			controls, err := s.Store.Controls(ctx, gid)
			if err != nil {
				return "spam", "", err
			}
			next := nextFileMode(controls.Files)
			if next == "ban" && !canDecide(member) {
				next = "off"
			}
			if err := s.Store.SetControls(ctx, gid, next, 0); err != nil {
				return "spam", "", err
			}
			_ = s.Store.AuditAction(ctx, gid, actor, "GO_SETTINGS", "panel files="+next)
			return "spam", "", nil
		case "wttl":
			if !permitted(member, "/files") {
				return "content", "需要本群「删除消息」管理员权限。", nil
			}
			comm, err := s.Store.Community(ctx, gid)
			if err != nil {
				return "content", "", err
			}
			next := 60
			switch comm.TTL {
			case 30:
				next = 60
			case 60:
				next = 180
			default:
				next = 30
			}
			var textVal any
			if comm.Welcome != "" {
				textVal = comm.Welcome
			}
			if err := s.Store.SetCommunity(ctx, gid, "welcome", textVal, next); err != nil {
				return "content", "", err
			}
			return "content", "", nil
		case "slow":
			if !permitted(member, "/slowmode") {
				return "content", "需要本群「删除消息」管理员权限。", nil
			}
			controls, err := s.Store.Controls(ctx, gid)
			if err != nil {
				return "content", "", err
			}
			next := 0
			switch controls.Slow {
			case 0:
				next = 5
			case 5:
				next = 15
			case 15:
				next = 30
			case 30:
				next = 60
			default:
				next = 0
			}
			if err := s.Store.SetControls(ctx, gid, "", next); err != nil {
				return "content", "", err
			}
			return "content", "", nil
		}

	case "chatlock":
		if !permitted(member, "/lockall") {
			return "content", "需要本群「限制成员」管理员权限。", nil
		}
		locked := val == "on"
		if err := s.changeChatLock(ctx, gid, actor, locked); err != nil {
			return "content", "", err
		}
		if locked {
			return "content", "已对本群执行全员禁言。", nil
		}
		return "content", "已恢复本群发言权限。", nil
	}
	return "home", "", nil
}

func isGroupAdmin(m telego.ChatMember) bool {
	if m == nil {
		return false
	}
	st := m.MemberStatus()
	return st == telego.MemberStatusCreator || st == telego.MemberStatusAdministrator
}

func groupDisplayName(name string, id int64) string {
	if strings.TrimSpace(name) != "" {
		return strings.TrimSpace(name)
	}
	return fmt.Sprintf("群 %d", id)
}

func clipLabel(s string, max int) string {
	r := []rune(s)
	if len(r) > max {
		return string(r[:max]) + "…"
	}
	return s
}

func hybridPoolLabel(modes []string) string {
	names := make([]string, 0, len(modes))
	for _, m := range modes {
		switch m {
		case "compute":
			names = append(names, "算术")
		case "emoji":
			names = append(names, "表情")
		case "joinChannel":
			names = append(names, "关注频道")
		case "highDefense":
			names = append(names, "高防图片")
		}
	}
	return strings.Join(names, " / ")
}

func verifyModeLabel(enabled bool, mode string) string {
	if !enabled {
		return "❌ 已关闭"
	}
	switch mode {
	case "compute":
		return "✅ 算术验证"
	case "emoji":
		return "✅ 渐进表情"
	case "joinChannel":
		return "✅ 关注频道"
	case "highDefense":
		return "✅ 高防图片"
	case "hybrid":
		return "✅ 混合随机"
	default:
		return "⚠️ 未配置"
	}
}

func caseKindLabel(kind string) string {
	if kind == "ban" {
		return "封禁"
	}
	return "禁言"
}

func caseStateLabel(state string) string {
	switch state {
	case "open":
		return "生效中（可申诉）"
	case "appealed":
		return "申诉审核中"
	case "approved":
		return "申诉已通过"
	case "rejected":
		return "申诉已拒绝"
	case "expired":
		return "已到期"
	case "revoked":
		return "已撤销"
	case "superseded":
		return "已被新状态替代"
	default:
		return state
	}
}

func builtinActionLabel(mode string) string {
	switch mode {
	case "warn":
		return "删+记警告"
	case "mute":
		return "删+禁言1h"
	case "ban":
		return "删+封禁"
	default:
		return "仅删消息"
	}
}

func warnActionLabel(mode string) string {
	if mode == "ban" {
		return "封禁"
	}
	return "禁言1h"
}

func fileModeLabel(mode string) string {
	switch mode {
	case "delete":
		return "删消息"
	case "ban":
		return "删并封禁"
	default:
		return "关闭"
	}
}

func nextFileMode(mode string) string {
	switch mode {
	case "off", "":
		return "delete"
	case "delete":
		return "ban"
	default:
		return "off"
	}
}

func onOffBadge(v bool) string {
	if v {
		return "✅"
	}
	return "❌"
}

func onOffText(v bool) string {
	if v {
		return "✅ 已开启"
	}
	return "❌ 已关闭"
}

func dryRunBadge(v bool) string {
	if v {
		return "🟡 开"
	}
	return "🟢 关"
}

func dryRunText(v bool) string {
	if v {
		return "🟡 开启（仅记录不处罚）"
	}
	return "🟢 关闭（正常执法）"
}
