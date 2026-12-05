package bot

import (
	"context"
	"fmt"
	"html"
	"strconv"
	"strings"

	"github.com/kurumiZafkiel12/RezeGuardBot/internal/config"
	"github.com/mymmrac/telego"
)

func (s *Service) RegisterCommands(ctx context.Context) {
	privateCmds := []telego.BotCommand{
		{Command: "start", Description: "打开主菜单与群组管理面板"},
		{Command: "preview", Description: "体验四种入群验证方式"},
		{Command: "help", Description: "查看使用帮助与常用指令"},
	}
	groupCmds := []telego.BotCommand{
		{Command: "rules", Description: "查看本群群规"},
		{Command: "notes", Description: "查看本群资料标签列表"},
		{Command: "report", Description: "回复违规消息举报给管理员"},
	}
	adminCmds := []telego.BotCommand{
		{Command: "setbot", Description: "打开本群私聊可视化管理面板"},
		{Command: "info", Description: "查看成员违规与入群画像"},
		{Command: "mute", Description: "禁言成员（可加时长如 10m / 1d）"},
		{Command: "dmute", Description: "删消息并禁言成员"},
		{Command: "ban", Description: "封禁成员"},
		{Command: "dban", Description: "删消息并封禁成员"},
		{Command: "kick", Description: "移出成员"},
		{Command: "unmute", Description: "解除禁言"},
		{Command: "unban", Description: "解除封禁"},
		{Command: "trust", Description: "加入信任白名单"},
		{Command: "untrust", Description: "移出信任白名单"},
		{Command: "lockall", Description: "开启全员禁言"},
		{Command: "unlockall", Description: "解除全员禁言"},
		{Command: "help", Description: "查看管理员指令速查"},
	}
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

func (s *Service) startMenuContent() (string, *telego.InlineKeyboardMarkup) {
	text := fmt.Sprintf("<b>🛡️ RezeGuardBot</b> <code>v%s</code>\n\n"+
		"专注纯群管与反垃圾：入群验证、防广告治理、举报日志与申诉裁决。\n\n"+
		"• 管理员点过本私聊后，会自动收到群内 <b>🛡️ 申诉</b> 与 <b>📣 举报</b> 卡片。\n"+
		"• 在群内发送 <code>/setbot</code> 可直达该群可视化设置面板。", html.EscapeString(config.Version))
	rows := [][]telego.InlineKeyboardButton{
		{{Text: "⚙️ 我的管理群组", CallbackData: "pm:groups"}},
	}
	if s.Username != "" {
		rows = append(rows, []telego.InlineKeyboardButton{
			{Text: "➕ 拉机器人进群（管理员）", URL: fmt.Sprintf("https://t.me/%s?startgroup=true&admin=restrict_members+delete_messages+invite_users+pin_messages", s.Username)},
		})
	}
	rows = append(rows, []telego.InlineKeyboardButton{
		{Text: "🧪 体验验证方式", CallbackData: "pv:menu"},
		{Text: "📖 使用帮助", CallbackData: "pm:help"},
	})
	return text, &telego.InlineKeyboardMarkup{InlineKeyboard: rows}
}

func (s *Service) sendStartMenu(ctx context.Context, user int64) error {
	text, markup := s.startMenuContent()
	_, err := s.API.SendMessage(ctx, &telego.SendMessageParams{
		ChatID: chat(user), Text: text, ParseMode: telego.ModeHTML, ReplyMarkup: markup,
	})
	return err
}

func (s *Service) sendPrivateHelp(ctx context.Context, user int64) error {
	text, markup := helpContent(true)
	_, err := s.API.SendMessage(ctx, &telego.SendMessageParams{
		ChatID: chat(user), Text: text, ParseMode: telego.ModeHTML, ReplyMarkup: markup,
	})
	return err
}

func (s *Service) sendGroupHelp(ctx context.Context, group int64) error {
	text, _ := helpContent(false)
	_, err := s.API.SendMessage(ctx, &telego.SendMessageParams{
		ChatID: chat(group), Text: text, ParseMode: telego.ModeHTML,
	})
	return err
}

func helpContent(private bool) (string, *telego.InlineKeyboardMarkup) {
	if private {
		text := "<b>📖 使用帮助</b>\n\n" +
			"<b>1. 快速上手</b>\n" +
			"• 点击「➕ 拉机器人进群（管理员）」将 Bot 拉入超级群。\n" +
			"• 在群内发送 <code>/setbot</code>，点击按钮即可在私聊可视化开关所有功能。\n\n" +
			"<b>2. 常用群内指令</b>\n" +
			"• 执法：<code>/mute</code> <code>/dmute</code> <code>/ban</code> <code>/dban</code> <code>/kick</code> <code>/tempban</code> <code>/unmute</code> <code>/unban</code>\n" +
			"• 群控：<code>/lockall</code> <code>/unlockall</code> <code>/slowmode</code> <code>/trust</code> <code>/untrust</code> <code>/info</code>\n" +
			"• 治理：<code>/logchannel</code> <code>/rule</code> <code>/rules</code> <code>/notes</code> <code>/report</code> <code>/zombies</code>"
		markup := &telego.InlineKeyboardMarkup{InlineKeyboard: [][]telego.InlineKeyboardButton{
			{{Text: "⚙️ 我的管理群组", CallbackData: "pm:groups"}, {Text: "🏠 返回主页", CallbackData: "pm:home"}},
		}}
		return text, markup
	}
	text := "<b>🛡️ RezeGuardBot 群管指令速查</b>\n\n" +
		"<b>⚙️ 可视化配置</b>\n" +
		"• <code>/setbot</code> — 打开私聊可视化管理面板\n\n" +
		"<b>⚖️ 快捷执法（回复消息或加用户 ID）</b>\n" +
		"• <code>/mute [时长]</code> / <code>/dmute [时长]</code> — 禁言（可删原消息）\n" +
		"• <code>/ban</code> / <code>/dban</code> / <code>/tempban 时长</code> / <code>/kick</code>\n" +
		"• <code>/unmute</code> / <code>/unban</code> / <code>/trust</code> / <code>/untrust</code> / <code>/info</code>\n\n" +
		"<b>🛠️ 进阶治理</b>\n" +
		"• <code>/lockall</code> / <code>/unlockall</code> / <code>/slowmode 秒数</code> / <code>/bansticker</code>\n" +
		"• <code>/logchannel 频道ID|off</code> / <code>/rule</code> / <code>/rules</code> / <code>/notes</code> / <code>/zombies</code>"
	return text, nil
}

func (s *Service) handleSetBot(ctx context.Context, msg *telego.Message) error {
	group := msg.Chat.ID
	if err := s.Store.UpsertGroup(ctx, group, msg.Chat.Title); err != nil {
		return err
	}
	text := fmt.Sprintf("⚙️ <b>%s</b> 管理面板已就绪。\n点击下方按钮前往私聊可视化配置入群验证、反垃圾治理与群务开关。",
		html.EscapeString(groupDisplayName(msg.Chat.Title, group)))
	var markup *telego.InlineKeyboardMarkup
	if s.Username != "" {
		markup = keyboard(telego.InlineKeyboardButton{
			Text: "⚙️ 打开私聊管理面板",
			URL:  fmt.Sprintf("https://t.me/%s?start=manage_%d", s.Username, group),
		})
	}
	_, err := s.API.SendMessage(ctx, &telego.SendMessageParams{
		ChatID: chat(group), Text: text, ParseMode: telego.ModeHTML, ReplyMarkup: markup,
	})
	return err
}

func (s *Service) openGroupPanel(ctx context.Context, user int64, rawGroup string) error {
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
	_, err = s.API.SendMessage(ctx, &telego.SendMessageParams{
		ChatID: chat(user), Text: text, ParseMode: telego.ModeHTML, ReplyMarkup: markup,
	})
	return err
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
	case data == "home":
		text, markup = s.startMenuContent()
	case data == "help":
		text, markup = helpContent(true)
	case data == "groups":
		text, markup, err = s.renderGroupList(ctx, user)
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

func (s *Service) renderGroupList(ctx context.Context, user int64) (string, *telego.InlineKeyboardMarkup, error) {
	items, err := s.Store.Groups(ctx)
	if err != nil {
		return "", nil, err
	}
	var rows [][]telego.InlineKeyboardButton
	for _, g := range items {
		if !s.Config.AllowsGroup(strconv.FormatInt(g.ID, 10)) {
			continue
		}
		m, err := s.member(ctx, g.ID, user)
		if err != nil || !isGroupAdmin(m) {
			continue
		}
		label := "👥 " + groupDisplayName(g.Name, g.ID)
		rows = append(rows, []telego.InlineKeyboardButton{
			{Text: label, CallbackData: fmt.Sprintf("pm:g:%d:home", g.ID)},
		})
		if len(rows) >= 20 {
			break
		}
	}
	var text string
	if len(rows) == 0 {
		text = "<b>⚙️ 我的管理群组</b>\n\n暂未发现你管理的群组。\n请先将机器人拉进超级群并设为管理员，然后在群里发送一次 <code>/setbot</code> 即可在此管理。"
	} else {
		text = fmt.Sprintf("<b>⚙️ 我的管理群组</b>（共 %d 个）\n\n请选择要配置的群组：", len(rows))
	}
	rows = append(rows, []telego.InlineKeyboardButton{
		{Text: "🔄 刷新列表", CallbackData: "pm:groups"},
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
		text := fmt.Sprintf("<b>🔐 入群验证设置 · %s</b>\n\n"+
			"• 当前模式：<b>%s</b>\n"+
			"• 普通模式（算术 / 表情 / 关注频道）：入群先临时禁言，90 秒内通过自动解禁；超时转永久禁言并附 <b>🛡️ 申诉</b> 按钮。\n"+
			"• 高防模式：入群禁言 10 分钟，私聊 6 位图片键盘 120 秒验证。\n"+
			"• 门外入群审批：<b>%s</b>（配合需审批邀请链接生效）",
			title, verifyModeLabel(g.Verify, g.Mode), onOffText(comm.Entry))
		rows := [][]telego.InlineKeyboardButton{
			{btn(mark("compute", "🧮 算术验证"), "set:verify:compute"), btn(mark("emoji", "😀 渐进表情"), "set:verify:emoji")},
			{btn(mark("joinChannel", "📢 关注频道"), "set:verify:joinChannel"), btn(mark("highDefense", "🛡 高防键盘"), "set:verify:highDefense")},
			{btn(mark("off", "❌ 关闭验证"), "set:verify:off"), btn("🚪 门外审批："+onOffBadge(comm.Entry), "set:toggle:entry")},
			{btn("⬅️ 返回群总览", "home")},
		}
		return text, &telego.InlineKeyboardMarkup{InlineKeyboard: rows}, nil

	case "spam":
		text := fmt.Sprintf("<b>🛡️ 反垃圾与内容治理 · %s</b>\n\n"+
			"• 陌生外链与拉人链拦截：<b>%s</b>\n"+
			"• 跨账号矩阵重复广告：<b>%s</b>（联动防轰炸：<b>%s</b>）\n"+
			"• 非目标语系刷屏拦截：<b>%s</b>\n"+
			"• 成员 Bio 广告抽检：<b>%s</b>\n"+
			"• 高危可执行附件（.apk/.exe 等）：<b>%s</b>\n"+
			"• 试运行模式（仅观察不处罚）：<b>%s</b>\n\n"+
			"<i>域名白名单与本地关键词请在群内使用 <code>/govern domains</code> 与 <code>/rule</code> 配置。</i>",
			title, onOffText(content.Links), onOffText(content.Matrix), onOffText(content.MatrixRaid),
			onOffText(content.Scripts), onOffText(comm.Bio), fileModeLabel(controls.Files), dryRunText(dry))
		rows := [][]telego.InlineKeyboardButton{
			{btn("🔗 陌生外链："+onOffBadge(content.Links), "set:toggle:links"), btn("🔁 矩阵广告："+onOffBadge(content.Matrix), "set:toggle:matrix")},
			{btn("🚨 矩阵防轰炸："+onOffBadge(content.MatrixRaid), "set:toggle:matrixraid"), btn("🌐 外语刷屏："+onOffBadge(content.Scripts), "set:toggle:scripts")},
			{btn("🧬 Bio 抽检："+onOffBadge(comm.Bio), "set:toggle:bio"), btn("📎 高危附件："+fileModeLabel(controls.Files), "set:cycle:files")},
			{btn("🧪 试运行："+dryRunBadge(dry), "set:toggle:dryrun")},
			{btn("⬅️ 返回群总览", "home")},
		}
		return text, &telego.InlineKeyboardMarkup{InlineKeyboard: rows}, nil

	case "ops":
		logLabel := "未绑定（群内发 /logchannel 绑定）"
		if logCh != 0 {
			logLabel = fmt.Sprintf("<code>%d</code>", logCh)
		}
		text := fmt.Sprintf("<b>🧹 群务与互动开关 · %s</b>\n\n"+
			"• 清理进退群/置顶等系统消息：<b>%s</b>\n"+
			"• 群友举报（/report 与 @admin）：<b>%s</b>\n"+
			"• 慢速模式：<b>%d 秒</b>\n"+
			"• 日志频道：%s\n"+
			"• 本地文字规则：<b>%d 条</b>\n\n"+
			"<i>欢迎语、群规与资料库请在群内用 <code>/community welcome</code>、<code>/rules set</code>、<code>/notes set</code> 配置。</i>",
			title, onOffText(controls.Cleanup), onOffText(reports), controls.Slow, logLabel, len(rules.Rules))
		rows := [][]telego.InlineKeyboardButton{
			{btn("🧹 清理系统消息："+onOffBadge(controls.Cleanup), "set:toggle:cleanup"), btn("📣 成员举报："+onOffBadge(reports), "set:toggle:reports")},
			{btn("🔒 全员禁言", "set:chatlock:on"), btn("🔓 解除全员禁言", "set:chatlock:off")},
			{btn("⬅️ 返回群总览", "home")},
		}
		return text, &telego.InlineKeyboardMarkup{InlineKeyboard: rows}, nil

	default:
		logLabel := "未绑定"
		if logCh != 0 {
			logLabel = fmt.Sprintf("<code>%d</code>", logCh)
		}
		text := fmt.Sprintf("<b>⚙️ 群组管理 · %s</b>\n<code>ID: %d</code>\n\n"+
			"• 入群验证：<b>%s</b> · 门外审批：<b>%s</b>\n"+
			"• 反垃圾：外链 <b>%s</b> · 矩阵 <b>%s</b> · 外语 <b>%s</b> · Bio <b>%s</b>\n"+
			"• 附件 / 清理 / 举报：<b>%s</b> · <b>%s</b> · <b>%s</b>\n"+
			"• 试运行：<b>%s</b>\n"+
			"• 日志频道：%s · 文字规则：<b>%d 条</b>",
			title, gid,
			verifyModeLabel(g.Verify, g.Mode), onOffBadge(comm.Entry),
			onOffBadge(content.Links), onOffBadge(content.Matrix), onOffBadge(content.Scripts), onOffBadge(comm.Bio),
			fileModeLabel(controls.Files), onOffBadge(controls.Cleanup), onOffBadge(reports),
			dryRunText(dry), logLabel, len(rules.Rules))
		rows := [][]telego.InlineKeyboardButton{
			{btn("🔐 入群验证", "verify"), btn("🛡️ 反垃圾治理", "spam")},
			{btn("🧹 群务与开关", "ops"), btn("🔄 刷新状态", "home")},
			{{Text: "⬅️ 切换群组", CallbackData: "pm:groups"}, {Text: "🏠 返回主页", CallbackData: "pm:home"}},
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
		case "joinChannel":
			if _, err := s.linkedChannel(ctx, gid); err != nil {
				return "verify", "当前群未绑定可访问的公开关联频道。", nil
			}
		case "compute", "emoji", "highDefense", "off":
		default:
			return "verify", "未知验证方式。", nil
		}
		if err := s.Store.SetGroupOption(ctx, gid, g.Name, "verification", val); err != nil {
			return "verify", "", err
		}
		_ = s.Store.AuditAction(ctx, gid, actor, "GO_SETTINGS", "panel verification="+val)
		return "verify", "", nil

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
			if !permitted(member, "/govern") {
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
			if next && (val == "matrix" || val == "matrixraid") && !canDecide(member) {
				return "spam", "启用自动处罚需要「限制成员」权限。", nil
			}
			if err := s.Store.SetContentOption(ctx, gid, val, next); err != nil {
				return "spam", "", err
			}
			_ = s.Store.AuditAction(ctx, gid, actor, "GO_SETTINGS", fmt.Sprintf("panel %s=%t", val, next))
			return "spam", "", nil

		case "bio":
			if !permitted(member, "/files") {
				return "spam", "需要本群「删除消息」管理员权限。", nil
			}
			comm, err := s.Store.Community(ctx, gid)
			if err != nil {
				return "spam", "", err
			}
			if !comm.Bio && !canDecide(member) {
				return "spam", "开启 Bio 自动封禁需要「限制成员」权限。", nil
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
				return "ops", "需要本群「删除消息」管理员权限。", nil
			}
			controls, err := s.Store.Controls(ctx, gid)
			if err != nil {
				return "ops", "", err
			}
			next := "open"
			if controls.Cleanup {
				next = "close"
			}
			if err := s.Store.SetGroupOption(ctx, gid, g.Name, "cleanup", next); err != nil {
				return "ops", "", err
			}
			_ = s.Store.AuditAction(ctx, gid, actor, "GO_SETTINGS", "panel cleanup="+next)
			return "ops", "", nil

		case "reports":
			if !permitted(member, "/reportmode") {
				return "ops", "需要本群「删除消息」管理员权限。", nil
			}
			enabled, err := s.Store.ReportEnabled(ctx, gid)
			if err != nil {
				return "ops", "", err
			}
			next := "open"
			if enabled {
				next = "close"
			}
			if err := s.Store.SetGroupOption(ctx, gid, g.Name, "reports", next); err != nil {
				return "ops", "", err
			}
			_ = s.Store.AuditAction(ctx, gid, actor, "GO_SETTINGS", "panel reports="+next)
			return "ops", "", nil
		}

	case "cycle":
		if val == "files" {
			if !permitted(member, "/files") {
				return "spam", "需要本群「删除消息」管理员权限。", nil
			}
			controls, err := s.Store.Controls(ctx, gid)
			if err != nil {
				return "spam", "", err
			}
			next := nextFileMode(controls.Files)
			if next == "ban" && !canDecide(member) {
				return "spam", "启用自动封禁需要「限制成员」权限。", nil
			}
			if err := s.Store.SetControls(ctx, gid, next, 0); err != nil {
				return "spam", "", err
			}
			_ = s.Store.AuditAction(ctx, gid, actor, "GO_SETTINGS", "panel files="+next)
			return "spam", "", nil
		}

	case "chatlock":
		if !permitted(member, "/lockall") {
			return "ops", "需要本群「限制成员」管理员权限。", nil
		}
		locked := val == "on"
		if err := s.changeChatLock(ctx, gid, actor, locked); err != nil {
			return "ops", "", err
		}
		if locked {
			return "ops", "已对本群执行全员禁言。", nil
		}
		return "ops", "已恢复本群发言权限。", nil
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
		return "✅ 高防键盘"
	default:
		return "⚠️ 未配置"
	}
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
