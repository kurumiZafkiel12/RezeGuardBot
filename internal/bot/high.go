package bot

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"html"
	"math/rand/v2"
	"strconv"
	"time"

	"github.com/kurumiZafkiel12/RezeGuardBot/internal/storage"
	"github.com/mymmrac/telego"
)

const (
	highChallenge      = 120 * time.Second
	highRestriction    = 10 * time.Minute
	manualVerifyWindow = 24 * time.Hour
)

func isPrivateChallenge(v storage.Verification) bool {
	return v.Mode == "highDefense" || v.Mode == "manualVerify" || v.Entry > 0
}

func (s *Service) handleManualVerifyCommand(ctx context.Context, msg *telego.Message, args []string) error {
	group := msg.Chat.ID
	reply := func(t string) error { return s.sendText(ctx, group, t) }
	targetID, _ := moderationTarget(msg, args)
	if targetID == 0 {
		return s.sendTimed(ctx, &telego.SendMessageParams{
			ChatID: chat(group),
			Text:   missingTargetHint(args),
		}, 15, false)
	}
	if targetID == s.SelfID || targetID == msg.From.ID {
		return reply("不能对自己或 Bot 发起人工复核验证。")
	}
	current, err := s.member(ctx, group, targetID)
	if err != nil {
		return err
	}
	who := current.MemberUser()
	if who.IsBot {
		return reply("不能对 Bot 发起人工复核验证。")
	}
	if isGroupAdmin(current) {
		return reply("不能对本群管理员发起人工复核验证。")
	}
	if current.MemberStatus() != telego.MemberStatusMember {
		return reply("该成员当前不在正常发言状态（已受限制或已离群）。")
	}
	return s.startManualVerify(ctx, group, msg.From.ID, who)
}

func (s *Service) startManualVerify(ctx context.Context, group, actor int64, user telego.User) error {
	defer s.lock(group, user.ID)()
	now := time.Now().Unix()
	dl := deadline(manualVerifyWindow)
	muteUntil := deadline(manualVerifyWindow + 5*time.Minute)
	v, began, err := s.Store.Begin(ctx, storage.Verification{
		Group: group, User: user.ID, Joined: now, Deadline: dl,
		MuteUntil: muteUntil, Mode: "manualVerify", Name: user.FirstName,
	})
	if err != nil {
		return err
	}
	if !began {
		return s.sendText(ctx, group, "该成员已有进行中的验证任务。")
	}
	if err := s.mute(ctx, group, user.ID, muteUntil, false); err != nil {
		s.Log.Warn("manual-verify restriction not confirmed", "group", group, "session", v.ID, "telegram_code", code(err))
		return s.Store.FinishVerification(ctx, v.ID, "cancelled")
	}
	mention := fmt.Sprintf(`<a href="tg://user?id=%d">%s</a>`, v.User, html.EscapeString(v.Name))
	sent, err := s.API.SendMessage(ctx, &telego.SendMessageParams{
		ChatID:    chat(v.Group),
		Text:      fmt.Sprintf("💣 %s，管理员要求你进行人工复核验证。\n验证通过前将暂停一切发言权限，请在 <b>24 小时内</b>点击下方按钮前往私聊完成验证，超时将自动移出群组（仅本人有效）。", mention),
		ParseMode: telego.ModeHTML,
		ReplyMarkup: &telego.InlineKeyboardMarkup{InlineKeyboard: [][]telego.InlineKeyboardButton{
			{{Text: "🔐 前往私聊验证", URL: fmt.Sprintf("https://t.me/%s?start=verify_%d", s.Username, v.ID)}},
			{{Text: "👮 管理员直接通过", CallbackData: fmt.Sprintf("rva:%d", v.ID)}},
		}},
	})
	if err != nil || sent == nil || sent.MessageID == 0 {
		if current, lookupErr := s.member(ctx, group, user.ID); lookupErr == nil && ownsVerificationMute(v, current) {
			_ = s.mute(ctx, group, user.ID, 0, true)
		}
		_ = s.Store.FinishVerification(ctx, v.ID, "cancelled")
		return err
	}
	if err := s.Store.SaveEntry(ctx, v.ID, sent.MessageID); err != nil {
		return err
	}
	_ = s.Store.AuditAction(ctx, group, actor, "GO_MANUAL_VERIFY_START", fmt.Sprintf("user=%d session=%d", user.ID, v.ID))
	return nil
}

func (s *Service) timeoutManualVerify(ctx context.Context, v storage.Verification) error {
	cleanup := func() {
		if v.Entry > 0 {
			_ = s.API.DeleteMessage(ctx, &telego.DeleteMessageParams{ChatID: chat(v.Group), MessageID: v.Entry})
		}
		if v.Prompt > 0 {
			_ = s.API.DeleteMessage(ctx, &telego.DeleteMessageParams{ChatID: chat(v.User), MessageID: v.Prompt})
		}
	}
	current, err := s.member(ctx, v.Group, v.User)
	if err != nil {
		return err
	}
	inSession := current.MemberStatus() == telego.MemberStatusMember || owns(storage.Case{Kind: "mute", Until: v.MuteUntil}, current)
	if !inSession {
		if err := s.Store.FinishVerification(ctx, v.ID, "cancelled"); err != nil {
			return err
		}
		cleanup()
		return nil
	}
	if err := s.API.BanChatMember(ctx, &telego.BanChatMemberParams{ChatID: chat(v.Group), UserID: v.User, UntilDate: time.Now().Add(time.Minute).Unix()}); err != nil {
		s.Log.Warn("manual-verify timeout kick not confirmed", "group", v.Group, "session", v.ID, "telegram_code", code(err))
		return err
	}
	_ = s.API.UnbanChatMember(ctx, &telego.UnbanChatMemberParams{ChatID: chat(v.Group), UserID: v.User, OnlyIfBanned: true})
	final, cancel := context.WithTimeout(context.WithoutCancel(ctx), 4*time.Second)
	defer cancel()
	if err := s.Store.FinishVerification(final, v.ID, "expired"); err != nil {
		return err
	}
	cleanup()
	_ = s.Store.AuditAction(final, v.Group, v.User, "GO_MANUAL_VERIFY_KICK", fmt.Sprintf("24h 未验证自动移出 session=%d", v.ID))
	_ = s.sendText(final, v.Group, fmt.Sprintf("💣 %s 24 小时内未完成管理员人工复核验证，已自动移出群组。", v.Name))
	return nil
}

func (s *Service) joinPrivateJump(ctx context.Context, group, joined int64, user telego.User, mode string) error {
	muteUntil := deadline(ordinaryWindow + 2*time.Minute)
	v, began, err := s.Store.Begin(ctx, storage.Verification{
		Group: group, User: user.ID, Joined: joined, Deadline: deadline(ordinaryWindow),
		MuteUntil: muteUntil, Mode: mode, Name: user.FirstName,
	})
	if err != nil || !began {
		return err
	}
	if err := s.mute(ctx, group, user.ID, muteUntil, false); err != nil {
		s.Log.Warn("private-jump restriction not confirmed", "group", group, "mode", mode, "session", v.ID, "telegram_code", code(err))
		return s.Store.FinishVerification(ctx, v.ID, "cancelled")
	}
	return s.sendPrivateJumpEntry(ctx, v)
}

func (s *Service) sendPrivateJumpEntry(ctx context.Context, v storage.Verification) error {
	mention := fmt.Sprintf(`<a href="tg://user?id=%d">%s</a>`, v.User, html.EscapeString(v.Name))
	msg, err := s.API.SendMessage(ctx, &telego.SendMessageParams{
		ChatID:    chat(v.Group),
		Text:      fmt.Sprintf("💣 %s，欢迎～请点击下方按钮前往私聊完成验证（仅本人有效，通过或超时后自动清理）。", mention),
		ParseMode: telego.ModeHTML,
		ReplyMarkup: &telego.InlineKeyboardMarkup{InlineKeyboard: [][]telego.InlineKeyboardButton{
			{{Text: "📩 前往私聊验证", URL: fmt.Sprintf("https://t.me/%s?start=verify_%d", s.Username, v.ID)}},
			{{Text: "👮 管理员直接通过", CallbackData: fmt.Sprintf("rva:%d", v.ID)}},
		}},
	})
	if err != nil {
		s.Log.Warn("private-jump verification entry failed", "group", v.Group, "mode", v.Mode, "session", v.ID, "telegram_code", code(err))
		return err
	}
	if msg == nil || msg.MessageID == 0 {
		return errors.New("group entry message was not confirmed")
	}
	return s.Store.SaveEntry(ctx, v.ID, msg.MessageID)
}

func (s *Service) sendPrivateOrdinaryChallenge(ctx context.Context, v storage.Verification) error {
	var (
		prompt string
		markup *telego.InlineKeyboardMarkup
		answer int
	)
	remaining := int(v.Deadline - time.Now().Unix())
	if remaining < 1 {
		remaining = 1
	}
	switch v.Mode {
	case "compute":
		a, b := 2+rand.IntN(8), 2+rand.IntN(8)
		answer = a + b
		choices := []int{answer - 1, answer, answer + 2}
		rand.Shuffle(len(choices), func(i, j int) { choices[i], choices[j] = choices[j], choices[i] })
		buttons := make([]telego.InlineKeyboardButton, 0, len(choices))
		for _, choice := range choices {
			buttons = append(buttons, telego.InlineKeyboardButton{
				Text: strconv.Itoa(choice), CallbackData: fmt.Sprintf("rv:%d:%d", v.ID, choice),
			})
		}
		prompt = fmt.Sprintf("💣 入群私聊验证（剩余约 %d 秒）\n\n请计算并点选正确答案：%d + %d = ?", remaining, a, b)
		markup = keyboard(buttons...)
	case "emoji":
		answer = rand.IntN(len(verificationEmojis))
		prompt = fmt.Sprintf("💣 入群私聊验证（剩余约 %d 秒）\n\n请点选「%s」：", remaining, verificationEmojis[answer].Name)
		markup = emojiButtons(func(value int) string { return fmt.Sprintf("rv:%d:%d", v.ID, value) })
	case "joinChannel":
		channel, err := s.linkedChannel(ctx, v.Group)
		if err != nil {
			return s.sendText(ctx, v.User, "本群关联频道暂时不可用，请联系管理员。")
		}
		answer = 1000 + rand.IntN(8999)
		prompt = fmt.Sprintf("💣 入群私聊验证（剩余约 %d 秒）\n\n请先关注群关联频道，再点击下方按钮完成验证：", remaining)
		markup = keyboard(
			telego.InlineKeyboardButton{Text: "📢 关注频道", URL: "https://t.me/" + channel.Username},
			telego.InlineKeyboardButton{Text: "✅ 完成验证", CallbackData: fmt.Sprintf("rv:%d:%d", v.ID, answer)},
		)
	default:
		return s.sendText(ctx, v.User, "验证方式不受支持，请联系管理员。")
	}
	msg, err := s.API.SendMessage(ctx, &telego.SendMessageParams{
		ChatID: chat(v.User), Text: prompt, ReplyMarkup: markup,
	})
	if err != nil {
		return err
	}
	if msg == nil || msg.MessageID == 0 {
		return errors.New("private challenge message was not confirmed")
	}
	return s.Store.SaveChallenge(ctx, v.ID, msg.MessageID, answer, v.Deadline)
}

func (s *Service) joinHigh(ctx context.Context, group, joined int64, user telego.User) error {
	until := deadline(highRestriction)
	v, began, err := s.Store.Begin(ctx, storage.Verification{
		Group: group, User: user.ID, Joined: joined, Deadline: deadline(highChallenge),
		MuteUntil: until, Mode: "highDefense", Name: user.FirstName,
	})
	if err != nil || !began {
		return err
	}
	if err := s.mute(ctx, group, user.ID, until, false); err != nil {
		s.Log.Warn("high-defense restriction not confirmed", "group", group, "session", v.ID, "telegram_code", code(err))
		return s.Store.FinishVerification(ctx, v.ID, "cancelled")
	}
	return s.sendHighEntry(ctx, v)
}

func (s *Service) sendHighEntry(ctx context.Context, v storage.Verification) error {
	mention := fmt.Sprintf(`<a href="tg://user?id=%d">%s</a>`, v.User, html.EscapeString(v.Name))
	msg, err := s.API.SendMessage(ctx, &telego.SendMessageParams{
		ChatID:    chat(v.Group),
		Text:      fmt.Sprintf("💣 %s，欢迎～请在 120 秒内点击下方按钮前往私聊完成高防图片验证（仅本人有效，超时自动封禁）。", mention),
		ParseMode: telego.ModeHTML,
		ReplyMarkup: &telego.InlineKeyboardMarkup{InlineKeyboard: [][]telego.InlineKeyboardButton{
			{{Text: "🔐 前往私聊高防验证", URL: fmt.Sprintf("https://t.me/%s?start=verify_%d", s.Username, v.ID)}},
			{{Text: "👮 管理员直接通过", CallbackData: fmt.Sprintf("rva:%d", v.ID)}},
		}},
	})
	if err != nil {
		s.Log.Warn("high-defense verification entry failed", "group", v.Group, "session", v.ID, "telegram_code", code(err))
		return err
	}
	if msg == nil || msg.MessageID == 0 {
		return errors.New("group entry message was not confirmed")
	}
	return s.Store.SaveEntry(ctx, v.ID, msg.MessageID)
}

func (s *Service) openHigh(ctx context.Context, user int64, payload string) error {
	id, err := strconv.ParseInt(payload, 10, 64)
	if err != nil || id <= 0 {
		return s.sendText(ctx, user, "验证入口无效。")
	}
	v, err := s.Store.Verification(ctx, id)
	if errors.Is(err, sql.ErrNoRows) || (err == nil && (v.User != user || !isPrivateChallenge(v))) {
		return s.sendText(ctx, user, "验证入口无效或不属于你。")
	}
	if err != nil {
		return err
	}
	defer s.lock(v.Group, v.User)()
	v, err = s.Store.Verification(ctx, id)
	if err != nil {
		return err
	}
	policy, err := s.Store.Group(ctx, v.Group)
	if err != nil {
		return err
	}
	modeAllowed := v.Mode == "manualVerify" || (policy.Verify && (policy.Mode == v.Mode || policy.Mode == "hybrid"))
	if !s.Config.AllowsGroup(strconv.FormatInt(v.Group, 10)) || !modeAllowed ||
		v.State != "pending" || time.Now().Unix() >= v.Deadline {
		return s.sendText(ctx, user, "验证窗口已关闭，请联系管理员。")
	}
	if v.Prompt != 0 {
		return s.sendText(ctx, user, "请使用当前私聊里的验证题。")
	}
	if v.Mode != "highDefense" && v.Mode != "manualVerify" {
		return s.sendPrivateOrdinaryChallenge(ctx, v)
	}
	remaining := int(v.Deadline - time.Now().Unix())
	if remaining < 1 {
		remaining = 1
	}
	code := 100000 + rand.IntN(900000)
	digits := strconv.Itoa(code)
	markup := highChoiceButtons(digits, func(value string) string { return fmt.Sprintf("hk:%d:%s", id, value) })
	caption := fmt.Sprintf("💣 高防图片验证（剩余约 %d 秒）\n请直接点选图片中显示的 6 位数字：", remaining)
	if v.Mode == "manualVerify" {
		hours := remaining / 3600
		mins := (remaining % 3600) / 60
		caption = fmt.Sprintf("💣 管理员人工复核验证（剩余约 %d 小时 %d 分钟）\n请直接点选图片中显示的 6 位数字，通过后立即恢复群内发言：", hours, mins)
	}
	msg, err := s.sendKeypad(ctx, user, digits, caption, markup)
	if err != nil {
		return err
	}
	if msg == nil || msg.MessageID == 0 {
		return errors.New("private challenge message was not confirmed")
	}
	return s.Store.SaveChallenge(ctx, id, msg.MessageID, code, v.Deadline)
}

func (s *Service) timeoutHigh(ctx context.Context, v storage.Verification) error {
	cleanup := func() {
		if v.Entry > 0 {
			_ = s.API.DeleteMessage(ctx, &telego.DeleteMessageParams{ChatID: chat(v.Group), MessageID: v.Entry})
		}
		if v.Prompt > 0 {
			_ = s.API.DeleteMessage(ctx, &telego.DeleteMessageParams{ChatID: chat(v.User), MessageID: v.Prompt})
		}
	}
	current, err := s.member(ctx, v.Group, v.User)
	if err != nil {
		return err
	}
	inSession := current.MemberStatus() == telego.MemberStatusMember || owns(storage.Case{Kind: "mute", Until: v.MuteUntil}, current)
	if !inSession {
		if err := s.Store.FinishVerification(ctx, v.ID, "cancelled"); err != nil {
			return err
		}
		cleanup()
		return nil
	}
	if err := s.API.BanChatMember(ctx, &telego.BanChatMemberParams{ChatID: chat(v.Group), UserID: v.User}); err != nil {
		s.Log.Warn("high-defense timeout ban not confirmed", "group", v.Group, "session", v.ID, "telegram_code", code(err))
		return err
	}
	final, cancel := context.WithTimeout(context.WithoutCancel(ctx), 4*time.Second)
	defer cancel()
	penalized, err := s.Store.Penalize(final, storage.Case{
		Group: v.Group, User: v.User, Created: time.Now().Unix(), Until: 0,
		Source: fmt.Sprintf("verify:%d", v.ID), Kind: "ban", Name: v.Name, Reason: "高防图片验证 120 秒超时封禁",
	}, v.ID, fmt.Sprintf("💣 %s 120 秒未完成高防验证，拉环已扣——已自动封禁。觉得误伤就点下面申诉吧。", v.Name))
	if err == nil {
		cleanup()
		s.notifyAdminsOfSanction(final, penalized, "")
	}
	return err
}
