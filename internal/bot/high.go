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
	highChallenge   = 120 * time.Second
	highRestriction = 10 * time.Minute
)

func isPrivateChallenge(v storage.Verification) bool {
	return v.Mode == "highDefense" || v.Entry > 0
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
		ReplyMarkup: keyboard(telego.InlineKeyboardButton{
			Text: "📩 前往私聊验证", URL: fmt.Sprintf("https://t.me/%s?start=verify_%d", s.Username, v.ID),
		}),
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
		Group: group, User: user.ID, Joined: joined, Deadline: until,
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
		Text:      fmt.Sprintf("💣 %s，已被临时限制发言 10 分钟。请点下方按钮打开私聊，开始后有 120 秒完成高防验证（仅本人有效）。", mention),
		ParseMode: telego.ModeHTML,
		ReplyMarkup: keyboard(telego.InlineKeyboardButton{
			Text: "🔐 前往私聊高防验证", URL: fmt.Sprintf("https://t.me/%s?start=verify_%d", s.Username, v.ID),
		}),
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
	windowClosed := time.Now().Unix() >= v.Deadline
	if v.Mode == "highDefense" {
		windowClosed = deadline(highChallenge) >= v.MuteUntil
	}
	if !s.Config.AllowsGroup(strconv.FormatInt(v.Group, 10)) || !policy.Verify || (policy.Mode != v.Mode && policy.Mode != "hybrid") ||
		v.State != "pending" || windowClosed {
		return s.sendText(ctx, user, "验证窗口已关闭，请等待限制到期或联系管理员。")
	}
	if v.Prompt != 0 {
		return s.sendText(ctx, user, "请使用当前私聊里的验证题。")
	}
	if v.Mode != "highDefense" {
		return s.sendPrivateOrdinaryChallenge(ctx, v)
	}
	code := 100000 + rand.IntN(900000)
	digits := strconv.Itoa(code)
	markup := highChoiceButtons(digits, func(value string) string { return fmt.Sprintf("hk:%d:%s", id, value) })
	msg, err := s.sendKeypad(ctx, user, digits, "💣 高防图片验证（有效期 120 秒）\n请直接点选图片中显示的 6 位数字：", markup)
	if err != nil {
		return err
	}
	if msg == nil || msg.MessageID == 0 {
		return errors.New("private challenge message was not confirmed")
	}
	return s.Store.SaveChallenge(ctx, id, msg.MessageID, code, deadline(highChallenge))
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
	if v.Prompt == 0 || time.Now().Unix() >= v.MuteUntil {
		if err := s.Store.FinishVerification(ctx, v.ID, "expired"); err != nil {
			return err
		}
		cleanup()
		return nil
	}
	current, err := s.member(ctx, v.Group, v.User)
	if err != nil {
		return err
	}
	if !owns(storage.Case{Kind: "mute", Until: v.MuteUntil}, current) {
		if err := s.Store.FinishVerification(ctx, v.ID, "cancelled"); err != nil {
			return err
		}
		cleanup()
		return nil
	}
	label := "高防私聊验证"
	switch v.Mode {
	case "compute":
		label = "私聊算术验证"
	case "emoji":
		label = "私聊表情验证"
	case "joinChannel":
		label = "私聊频道验证"
	}
	_, err = s.Store.Penalize(ctx, storage.Case{
		Group: v.Group, User: v.User, Created: time.Now().Unix(), Until: v.MuteUntil,
		Source: fmt.Sprintf("verify:%d", v.ID), Kind: "mute", Name: v.Name, Reason: label + " 120 秒超时",
	}, v.ID, fmt.Sprintf("%s 未在 120 秒内完成%s。发言仍受原 10 分钟临时限制，将于 %s（UTC）自动到期。",
		v.Name, label, time.Unix(v.MuteUntil, 0).UTC().Format("15:04:05")))
	if err == nil {
		cleanup()
	}
	return err
}
