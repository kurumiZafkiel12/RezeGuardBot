package bot

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"
	"regexp"
	"strconv"
	"strings"
	"time"
	"unicode"
	"unicode/utf16"

	"github.com/kurumiZafkiel12/RezeGuardBot/internal/storage"
	"github.com/mymmrac/telego"
	"golang.org/x/text/unicode/norm"
)

var stickerSet = regexp.MustCompile("^[a-zA-Z0-9_]{1,128}$")
var dangerousSuffix = map[string]bool{
	"apk": true, "exe": true, "bat": true, "scr": true, "cmd": true, "com": true, "msi": true, "ps1": true,
	"vbs": true, "vbe": true, "jse": true, "wsf": true, "lnk": true, "hta": true, "reg": true, "pif": true, "cpl": true,
}

func fileSuffix(name string) string {
	name = strings.Map(func(r rune) rune {
		if unicode.Is(unicode.Cf, r) {
			return -1
		}
		return unicode.ToLower(r)
	}, norm.NFKC.String(name))
	name = strings.TrimRightFunc(name, func(r rune) bool { return r == '.' || unicode.IsSpace(r) })
	i := strings.LastIndexByte(name, '.')
	if i < 0 || !dangerousSuffix[name[i+1:]] {
		return ""
	}
	return name[i+1:]
}

func serviceMessage(msg *telego.Message) bool {
	return len(msg.NewChatMembers) > 0 || msg.LeftChatMember != nil || msg.NewChatTitle != "" ||
		len(msg.NewChatPhoto) > 0 || msg.DeleteChatPhoto || msg.PinnedMessage != nil ||
		msg.GroupChatCreated || msg.SupergroupChatCreated || msg.ChannelChatCreated ||
		msg.MessageAutoDeleteTimerChanged != nil ||
		msg.VideoChatScheduled != nil || msg.VideoChatStarted != nil ||
		msg.VideoChatEnded != nil || msg.VideoChatParticipantsInvited != nil ||
		msg.ForumTopicCreated != nil || msg.ForumTopicClosed != nil ||
		msg.ForumTopicReopened != nil || msg.ForumTopicEdited != nil ||
		msg.GeneralForumTopicHidden != nil || msg.GeneralForumTopicUnhidden != nil
}

func (s *Service) enforceControls(ctx context.Context, msg *telego.Message, edited bool) (bool, error) {
	group, user := msg.Chat.ID, msg.From.ID
	controls, err := s.Store.Controls(ctx, group)
	if err != nil {
		return false, err
	}
	if serviceMessage(msg) {
		if controls.Cleanup {
			return true, s.deleteFor(ctx, msg, "GO_SERVICE_CLEANUP", "清理系统消息")
		}
		return true, nil
	}
	var pack, suffix string
	if msg.Sticker != nil && stickerSet.MatchString(msg.Sticker.SetName) {
		pack = strings.ToLower(msg.Sticker.SetName)
	}
	if msg.Document != nil {
		suffix = fileSuffix(msg.Document.FileName)
	}
	if pack == "" && (suffix == "" || controls.Files == "off") && (edited || controls.Slow == 0) {
		return false, nil
	}
	if dry, err := s.Store.DryRun(ctx, group); err != nil || dry {
		return false, err
	}
	if trusted, err := s.Store.Trusted(ctx, group, user); err != nil || trusted {
		return false, err
	}
	who, err := s.member(ctx, group, user)
	if err != nil {
		return false, err
	}
	if who.MemberStatus() != telego.MemberStatusMember {
		return false, nil
	}
	if suffix != "" && controls.Files != "off" {
		reason := "高危附件 ." + suffix
		if err := s.deleteFor(ctx, msg, "GO_FILE_DELETE", reason); err != nil {
			return true, err
		}
		if controls.Files == "ban" {
			return true, s.applyMessageSanction(ctx, msg, "ban", 0, reason)
		}
		return true, nil
	}
	if pack != "" {
		blocked, err := s.Store.BlockedSticker(ctx, group, pack)
		if err != nil {
			return false, err
		}
		if blocked {
			return true, s.deleteFor(ctx, msg, "GO_STICKER_DELETE", "屏蔽贴纸包 "+pack)
		}
	}
	if !edited && controls.Slow > 0 {
		marker := fmt.Sprintf("m:%d", msg.MessageID)
		if msg.MediaGroupID != "" {
			marker = "a:" + msg.MediaGroupID
		}
		blocked, err := s.Sessions.Slow(ctx, fmt.Sprintf("reze:slow:%d:%d:live:%d", group, user, controls.Revision), marker, time.Duration(controls.Slow)*time.Second)
		if err != nil {
			return false, err
		}
		if blocked {
			return true, s.deleteFor(ctx, msg, "GO_SLOW_DELETE", "慢速模式")
		}
	}
	return false, nil
}

func messageSnippet(msg *telego.Message) string {
	if msg == nil {
		return ""
	}
	raw := strings.TrimSpace(msg.Text)
	if raw == "" {
		raw = strings.TrimSpace(msg.Caption)
	}
	if raw != "" {
		return clipLabel(strings.Join(strings.Fields(raw), " "), 220)
	}
	switch {
	case len(msg.Photo) > 0:
		return "[图片]"
	case msg.Video != nil:
		return "[视频]"
	case msg.Document != nil:
		if msg.Document.FileName != "" {
			return "[文件: " + clipLabel(msg.Document.FileName, 60) + "]"
		}
		return "[文件]"
	case msg.Sticker != nil:
		return "[贴纸]"
	case msg.Animation != nil:
		return "[GIF/动画]"
	case msg.Audio != nil || msg.Voice != nil:
		return "[音频/语音]"
	default:
		return "[非文本消息]"
	}
}

func (s *Service) deleteFor(ctx context.Context, msg *telego.Message, action, reason string) error {
	err := s.API.DeleteMessage(ctx, &telego.DeleteMessageParams{ChatID: chat(msg.Chat.ID), MessageID: msg.MessageID})
	if err != nil {
		return err
	}
	if err := s.Store.AuditAction(ctx, msg.Chat.ID, msg.From.ID, action, reason); err != nil {
		return err
	}
	if action == "GO_SERVICE_CLEANUP" {
		return nil
	}
	name := "成员"
	if msg.From != nil && strings.TrimSpace(msg.From.FirstName) != "" {
		name = msg.From.FirstName
	}
	snippet := messageSnippet(msg)
	warnTag := ""
	if action != "GO_SLOW_DELETE" && action != "GO_NEWBIE_GUARD" && msg.From != nil {
		if guard, gErr := s.Store.AdvancedGuard(ctx, msg.Chat.ID); gErr == nil {
			shouldWarn := guard.AutoWarn || (action == "GO_BUILTIN_AD" && guard.BuiltinAction == "warn")
			if shouldWarn {
				if count, wErr := s.Store.AddWarn(ctx, msg.Chat.ID, msg.From.ID); wErr == nil {
					if count >= guard.WarnLimit {
						var until int64
						if guard.WarnAction == "mute" {
							until = time.Now().Add(time.Hour).Unix()
						}
						fullReason := fmt.Sprintf("%s（警告满 %d/%d）", reason, count, guard.WarnLimit)
						if err := s.applyMessageSanction(ctx, msg, guard.WarnAction, until, fullReason); err == nil {
							_ = s.Store.ResetWarn(ctx, msg.Chat.ID, msg.From.ID)
							return nil
						}
					}
					warnTag = fmt.Sprintf(" · 警告 %d/%d", count, guard.WarnLimit)
				}
			}
		}
	}
	_ = s.sendTimed(ctx, &telego.SendMessageParams{
		ChatID: chat(msg.Chat.ID),
		Text:   fmt.Sprintf("💣 已清理 %s 的消息（原因：%s%s）。", name, reason, warnTag),
	}, 15, false)
	if action != "GO_SLOW_DELETE" && msg.From != nil {
		s.notifyAdminsOfDelete(ctx, msg.Chat.ID, msg.From.ID, name, reason, warnTag, snippet)
	}
	return nil
}

func moderationTarget(msg *telego.Message, args []string) (int64, []string) {
	if msg.ReplyToMessage != nil && msg.ReplyToMessage.From != nil && msg.ReplyToMessage.SenderChat == nil {
		return msg.ReplyToMessage.From.ID, args
	}
	if len(args) > 0 {
		id, err := strconv.ParseInt(args[0], 10, 64)
		if err == nil && id > 0 {
			return id, args[1:]
		}
	}
	for _, e := range msg.Entities {
		if e.Type == telego.EntityTypeTextMention && e.User != nil && e.User.ID > 0 {
			units := utf16.Encode([]rune(msg.Text))
			end := e.Offset + e.Length
			if end >= 0 && end <= len(units) {
				return e.User.ID, strings.Fields(string(utf16.Decode(units[end:])))
			}
			return e.User.ID, nil
		}
	}
	return 0, args
}

func missingTargetHint(args []string) string {
	if len(args) > 0 {
		return "💡 无法仅凭纯文本昵称定位成员；请直接「回复」该成员的消息发送指令，或输入纯数字用户 ID（也可输入 @ 从列表点选成员）。"
	}
	return "💡 请直接「回复」目标消息发送指令，或指定纯数字用户 ID。"
}

func missingPermissionHint(command string) string {
	switch command {
	case "/logchannel", "/governance":
		return "⚠️ 仅群主可执行该指令。"
	case "/slowmode", "/files", "/bansticker", "/unbansticker", "/cleanup", "/reportmode", "/govern", "/rule", "/purge":
		return "⚠️ 你当前缺少本群「删除消息」管理员权限。"
	case "/dmute", "/dban":
		return "⚠️ 执行该指令需同时具备本群「删除消息」与「限制成员」管理员权限。"
	default:
		return "⚠️ 你当前缺少本群「限制成员」管理员权限，无法执行该指令。"
	}
}

func parseModerationDuration(input string) (time.Duration, bool) {
	if n, err := strconv.Atoi(input); err == nil && n >= 1 && n <= 366*24*60 {
		return time.Duration(n) * time.Minute, true
	}
	if n, ok := strings.CutSuffix(input, "d"); ok {
		days, err := strconv.Atoi(n)
		if err != nil || days < 1 || days > 366 {
			return 0, false
		}
		return time.Duration(days) * 24 * time.Hour, true
	}
	d, err := time.ParseDuration(input)
	return d, err == nil && d >= time.Minute && d <= 366*24*time.Hour
}

func (s *Service) command(ctx context.Context, msg *telego.Message) (bool, error) {
	fields := strings.Fields(msg.Text)
	if len(fields) == 0 {
		return false, nil
	}
	command, owner, _ := strings.Cut(strings.ToLower(fields[0]), "@")
	if owner != "" && !strings.EqualFold(owner, s.Username) {
		return false, nil
	}
	switch command {
	case "/start", "/setbot", "/help", "/warn", "/unwarn", "/warns", "/purge", "/nightmode", "/exportcfg", "/copycfg", "/reverify", "/verify",
		"/mute", "/dmute", "/ban", "/dban", "/kick", "/unmute", "/unban", "/tempban",
		"/lockall", "/unlockall", "/slowmode", "/bansticker", "/unbansticker", "/files", "/info", "/logchannel", "/govern", "/governance", "/cleanup", "/reportmode", "/verification", "/rule", "/trust", "/untrust", "/dryrun":
	default:
		return false, nil
	}
	group, actor := msg.Chat.ID, msg.From.ID
	reply := func(t string) (bool, error) { return true, s.sendText(ctx, group, t) }
	admin, err := s.member(ctx, group, actor)
	if err != nil {
		return true, err
	}
	if !isGroupAdmin(admin) {
		return false, nil
	}
	if !permitted(admin, command) {
		return true, s.sendTimed(ctx, &telego.SendMessageParams{
			ChatID: chat(group),
			Text:   missingPermissionHint(command),
		}, 15, false)
	}
	args := fields[1:]
	switch command {
	case "/start", "/setbot":
		_ = s.API.DeleteMessage(ctx, &telego.DeleteMessageParams{ChatID: chat(group), MessageID: msg.MessageID})
		return true, s.handleSetBot(ctx, msg)
	case "/help":
		_ = s.API.DeleteMessage(ctx, &telego.DeleteMessageParams{ChatID: chat(group), MessageID: msg.MessageID})
		return true, s.sendGroupHelp(ctx, group)
	case "/reverify", "/verify":
		return true, s.handleManualVerifyCommand(ctx, msg, args)
	case "/warn", "/unwarn", "/warns":
		return true, s.handleWarnCommand(ctx, msg, command, args)
	case "/purge":
		return true, s.handlePurgeCommand(ctx, msg, args)
	case "/nightmode":
		return true, s.handleNightModeCommand(ctx, msg, args)
	case "/exportcfg":
		return true, s.handleExportCfg(ctx, msg)
	case "/copycfg":
		return true, s.handleCopyCfg(ctx, msg, args)
	case "/governance":
		if len(args) > 0 && args[0] == "channel" {
			return true, s.configureLog(ctx, msg, args[1:])
		}
		return true, s.configureContent(ctx, msg, admin, args)
	case "/rule":
		return true, s.ruleCommand(ctx, msg, args)
	case "/cleanup", "/reportmode":
		if len(args) != 1 || args[0] != "on" && args[0] != "off" {
			return reply("请使用 on 或 off。")
		}
		option := "cleanup"
		if command == "/reportmode" {
			option = "reports"
		}
		value := "close"
		if args[0] == "on" {
			value = "open"
		}
		if err := s.Store.SetGroupOption(ctx, group, msg.Chat.Title, option, value); err != nil {
			return true, err
		}
	case "/verification":
		if len(args) != 1 {
			return reply("用法：/verification compute|emoji|joinChannel|highDefense|hybrid|off")
		}
		switch args[0] {
		case "joinChannel":
			if _, err := s.linkedChannel(ctx, group); err != nil {
				return reply("需要可访问的关联公开频道。")
			}
		case "compute", "emoji", "highDefense", "hybrid", "off":
		default:
			return reply("未知验证方式。")
		}
		if err := s.Store.SetGroupOption(ctx, group, msg.Chat.Title, "verification", args[0]); err != nil {
			return true, err
		}
	case "/govern":
		return true, s.configureContent(ctx, msg, admin, args)
	case "/logchannel":
		return true, s.configureLog(ctx, msg, args)
	case "/slowmode":
		if len(args) != 1 {
			return reply("用法：/slowmode 0–3600")
		}
		seconds, err := strconv.Atoi(args[0])
		if err != nil || seconds < 0 || seconds > 3600 {
			return reply("慢速模式范围为 0–3600 秒。")
		}
		err = s.Store.SetControls(ctx, group, "", seconds)
		if err != nil {
			return true, err
		}
	case "/files":
		if len(args) != 1 || (args[0] != "off" && args[0] != "delete" && args[0] != "ban") {
			return reply("用法：/files off|delete|ban")
		}
		if args[0] == "ban" && !canDecide(admin) {
			return reply("启用自动封禁需要「限制成员」权限。")
		}
		if err := s.Store.SetControls(ctx, group, args[0], 0); err != nil {
			return true, err
		}
	case "/bansticker", "/unbansticker":
		target := msg.ReplyToMessage
		if target == nil || target.Sticker == nil || !stickerSet.MatchString(target.Sticker.SetName) {
			return reply("请回复一条属于贴纸包的贴纸。")
		}
		if err := s.Store.SetSticker(ctx, group, strings.ToLower(target.Sticker.SetName), command == "/bansticker"); err != nil {
			return true, err
		}
	case "/lockall", "/unlockall":
		return true, s.changeChatLock(ctx, group, actor, command == "/lockall")
	case "/dryrun":
		if len(args) != 1 || (args[0] != "on" && args[0] != "off") {
			return reply("用法：/dryrun on|off")
		}
		if err := s.Store.SetDryRun(ctx, group, args[0] == "on"); err != nil {
			return true, err
		}
	case "/trust", "/untrust":
		user, _ := moderationTarget(msg, args)
		if user == 0 {
			return true, s.sendTimed(ctx, &telego.SendMessageParams{
				ChatID: chat(group),
				Text:   missingTargetHint(args),
			}, 15, false)
		}
		if err := s.Store.SetTrusted(ctx, group, user, command == "/trust"); err != nil {
			return true, err
		}
	default:
		user, rest := moderationTarget(msg, args)
		if user == 0 {
			return true, s.sendTimed(ctx, &telego.SendMessageParams{
				ChatID: chat(group),
				Text:   missingTargetHint(args),
			}, 15, false)
		}
		if command == "/info" {
			p, err := s.Store.Profile(ctx, group, user)
			if err != nil {
				return true, err
			}
			return reply(fmt.Sprintf("成员 %d\n入群：%s\n信任：%t · 跨群黑名单：%t\n违规 %d · 刷屏 %d\n%s",
				user, p.Joined, p.Trusted, p.Banned, p.Violations, p.Flood, strings.Join(p.Audit, "\n")))
		}
		if user == s.SelfID || user == actor {
			return reply("不能对该成员执行处罚。")
		}
		return true, s.memberCommand(ctx, msg, command, user, rest)
	}
	if err := s.Store.AuditAction(ctx, group, actor, "GO_SETTINGS", command+" "+strings.Join(args, " ")); err != nil {
		return true, err
	}
	return reply("已更新群管设置。")
}

func permitted(member telego.ChatMember, command string) bool {
	switch m := member.(type) {
	case *telego.ChatMemberOwner:
		return true
	case *telego.ChatMemberAdministrator:
		switch command {
		case "/logchannel", "/governance":
			return false
		case "/info", "/start", "/setbot", "/help", "/warns", "/exportcfg":
			return true
		case "/slowmode", "/files", "/bansticker", "/unbansticker", "/cleanup", "/reportmode", "/govern", "/rule", "/purge":
			return m.CanDeleteMessages
		case "/dmute", "/dban":
			return m.CanDeleteMessages && m.CanRestrictMembers
		default:
			return m.CanRestrictMembers
		}
	}
	return false
}

func (s *Service) memberCommand(ctx context.Context, msg *telego.Message, command string, user int64, args []string) error {
	group := msg.Chat.ID
	reply := func(t string) error { return s.sendText(ctx, group, t) }
	var until int64
	if command == "/tempban" || command == "/mute" || command == "/dmute" {
		if len(args) == 0 && command == "/tempban" {
			return reply("请指定封禁时长，例如 20m。")
		}
		if len(args) > 0 {
			d, ok := parseModerationDuration(args[0])
			if !ok {
				return reply("时长需在 1 分钟和 366 天之间。")
			}
			until = time.Now().Add(d).Unix()
		}
	}
	defer s.lock(group, user)()
	current, err := s.member(ctx, group, user)
	if err != nil {
		return err
	}
	switch current.MemberStatus() {
	case telego.MemberStatusAdministrator, telego.MemberStatusCreator:
		return reply("不能处罚本群管理员。")
	}
	switch command {
	case "/unban", "/unmute":
		mute := command == "/unmute"
		if mute && current.MemberStatus() != telego.MemberStatusRestricted || !mute && current.MemberStatus() != telego.MemberStatusBanned {
			return reply("成员当前没有对应的限制。")
		}
		if mute {
			err = s.mute(ctx, group, user, 0, true)
		} else {
			err = s.API.UnbanChatMember(ctx, &telego.UnbanChatMemberParams{ChatID: chat(group), UserID: user, OnlyIfBanned: true})
		}
		if err != nil {
			return err
		}
		if err := s.Store.Supersede(ctx, group, user, time.Now().Unix()); err != nil {
			return err
		}
		if err := s.Store.AuditAction(ctx, group, user, "GO_MANUAL_RELEASE", command); err != nil {
			return err
		}
		return reply("已恢复成员权限。")
	case "/kick":
		if current.MemberStatus() != telego.MemberStatusMember {
			return reply("成员已受限制或已离群。")
		}
		if err := s.API.BanChatMember(ctx, &telego.BanChatMemberParams{ChatID: chat(group), UserID: user, UntilDate: time.Now().Add(time.Minute).Unix()}); err != nil {
			return err
		}
		if err := s.API.UnbanChatMember(ctx, &telego.UnbanChatMemberParams{ChatID: chat(group), UserID: user, OnlyIfBanned: true}); err != nil {
			return err
		}
		return s.Store.AuditAction(ctx, group, user, "GO_KICK", "管理员移出成员")
	}
	// Avoid narrowing or replacing an existing restriction on a delayed or duplicate command.
	if current.MemberStatus() != telego.MemberStatusMember {
		return reply("成员已受限制或已离群，本次未追加处罚。")
	}
	kind := "ban"
	if command == "/mute" || command == "/dmute" {
		kind = "mute"
	}
	c := storage.Case{Group: group, User: user, Kind: kind, Until: until, Created: time.Now().Unix(),
		Source: fmt.Sprintf("command:%d", msg.MessageID), Name: current.MemberUser().FirstName, Reason: "管理员执行 " + command}
	if err := s.applySanction(ctx, c); err != nil {
		return err
	}
	if (command == "/dban" || command == "/dmute") && msg.ReplyToMessage != nil {
		_ = s.API.DeleteMessage(ctx, &telego.DeleteMessageParams{ChatID: chat(group), MessageID: msg.ReplyToMessage.MessageID})
	}
	return nil
}

func (s *Service) applyMessageSanction(ctx context.Context, msg *telego.Message, kind string, until int64, reason string) error {
	group, user := msg.Chat.ID, msg.From.ID
	defer s.lock(group, user)()
	current, err := s.member(ctx, group, user)
	if err != nil || current.MemberStatus() != telego.MemberStatusMember {
		return err
	}
	c := storage.Case{Group: group, User: user, Kind: kind, Until: until, Created: time.Now().Unix(),
		Source: fmt.Sprintf("ad:%d", msg.MessageID), Name: msg.From.FirstName, Reason: reason}
	return s.applySanctionWithSnippet(ctx, c, messageSnippet(msg))
}

func (s *Service) applySanction(ctx context.Context, c storage.Case) error {
	return s.applySanctionWithSnippet(ctx, c, "")
}

func (s *Service) applySanctionWithSnippet(ctx context.Context, c storage.Case, snippet string) error {
	c, err := s.Store.ReserveSanction(ctx, c)
	if err != nil || c.State != "applying" {
		return err
	}
	if c.Until > 0 && c.Until-time.Now().Unix() < 30 {
		return errors.New("temporary sanction expired before confirmation")
	}
	switch c.Kind {
	case "mute":
		err = s.mute(ctx, c.Group, c.User, c.Until, false)
	case "ban":
		err = s.API.BanChatMember(ctx, &telego.BanChatMemberParams{ChatID: chat(c.Group), UserID: c.User, UntilDate: c.Until})
	default:
		return errors.New("unknown sanction")
	}
	if err != nil {
		return err
	}
	final, cancel := context.WithTimeout(context.WithoutCancel(ctx), 4*time.Second)
	defer cancel()
	if err := s.Store.ConfirmSanction(final, c, penaltyNotice(c)); err != nil {
		return err
	}
	s.notifyAdminsOfSanction(final, c, snippet)
	return nil
}

func penaltyNotice(c storage.Case) string {
	label := "封禁"
	if c.Kind == "mute" {
		label = "禁言"
	}
	if c.Until > 0 {
		span := c.Until - c.Created
		if span == 3600 {
			label += " 1 小时"
		} else {
			label += "至 " + time.Unix(c.Until, 0).UTC().Format("2006-01-02 15:04:05 UTC")
		}
	}
	return fmt.Sprintf("%s 因%s已被%s。", c.Name, c.Reason, label)
}

func (s *Service) changeChatLock(ctx context.Context, group, actor int64, locked bool) error {
	_, notice, err := s.applyChatLock(ctx, group, actor, locked, "manual")
	if err != nil {
		return err
	}
	if notice != "" {
		return s.sendText(ctx, group, notice)
	}
	return nil
}

func (s *Service) applyChatLock(ctx context.Context, group, actor int64, locked bool, source string) (bool, string, error) {
	if source == "" {
		source = "manual"
	}
	s.groupLockMu.Lock()
	defer s.groupLockMu.Unlock()
	saved, err := s.Store.ReadChatLock(ctx, group)
	if err != nil && !errors.Is(err, sql.ErrNoRows) {
		return false, "", err
	}
	hasLock := err == nil
	if !locked && !hasLock {
		return false, "没有可恢复的群权限快照。", nil
	}
	if source == "night" {
		if locked && hasLock && !(saved.Source == "night" && saved.State == "pending") {
			return false, "群组当前已被锁定，夜间模式保持原状。", nil
		}
		if !locked && hasLock && saved.Source != "night" {
			return false, "当前为管理员手动全员禁言，夜间模式不会自动解除。", nil
		}
	}
	if locked && !hasLock {
		profile, err := s.API.GetChat(ctx, &telego.GetChatParams{ChatID: chat(group)})
		if err != nil {
			return false, "", err
		}
		if profile == nil || profile.Permissions == nil {
			return false, "无法取得当前群权限。", nil
		}
		snapshot, err := json.Marshal(profile.Permissions)
		if err != nil {
			return false, "", err
		}
		if err := s.Store.BeginChatLock(ctx, group, snapshot, source); err != nil {
			return false, "", err
		}
	}
	var permissions telego.ChatPermissions
	state := "locked"
	groupInfo, err := s.API.GetChat(ctx, &telego.GetChatParams{ChatID: chat(group)})
	if err != nil {
		return false, "", err
	}
	if groupInfo == nil || groupInfo.Permissions == nil {
		return false, "无法取得当前群权限。", nil
	}
	permissions = *groupInfo.Permissions
	if !locked {
		if hasSending(permissions) {
			if source == "night" && saved.Source == "night" {
				if err := s.Store.SetChatLock(ctx, group, "", "night"); err != nil {
					return false, "", err
				}
				return false, "夜间锁群快照已与当前群权限同步清理。", nil
			}
			return false, "群发言权限已在外部修改，请复核快照后处理。", nil
		}
		var previous telego.ChatPermissions
		if err := json.Unmarshal(saved.Permissions, &previous); err != nil {
			return false, "", err
		}
		replaceSending(&permissions, previous)
		state = ""
	} else {
		replaceSending(&permissions, sendPermissions(false))
	}
	if err := s.API.SetChatPermissions(ctx, &telego.SetChatPermissionsParams{
		ChatID: chat(group), Permissions: permissions, UseIndependentChatPermissions: true,
	}); err != nil {
		return false, "", err
	}
	if err := s.Store.SetChatLock(ctx, group, state, source); err != nil {
		return false, "", err
	}
	if locked && source == "manual" {
		_ = s.Store.SetNightActive(ctx, group, false)
	}
	if err := s.Store.AuditAction(ctx, group, actor, "GO_CHAT_LOCK", fmt.Sprintf("locked=%t source=%s", locked, source)); err != nil {
		return false, "", err
	}
	return true, "已更新群权限。", nil
}

func hasSending(p telego.ChatPermissions) bool {
	for _, flag := range []*bool{p.CanSendMessages, p.CanSendAudios, p.CanSendDocuments, p.CanSendPhotos, p.CanSendVideos,
		p.CanSendVideoNotes, p.CanSendVoiceNotes, p.CanSendPolls, p.CanSendOtherMessages, p.CanAddWebPagePreviews} {
		if flag != nil && *flag {
			return true
		}
	}
	return false
}
func replaceSending(target *telego.ChatPermissions, from telego.ChatPermissions) {
	target.CanSendMessages = from.CanSendMessages
	target.CanSendAudios = from.CanSendAudios
	target.CanSendDocuments = from.CanSendDocuments
	target.CanSendPhotos = from.CanSendPhotos
	target.CanSendVideos = from.CanSendVideos
	target.CanSendVideoNotes = from.CanSendVideoNotes
	target.CanSendVoiceNotes = from.CanSendVoiceNotes
	target.CanSendPolls = from.CanSendPolls
	target.CanSendOtherMessages = from.CanSendOtherMessages
	target.CanAddWebPagePreviews = from.CanAddWebPagePreviews
}
