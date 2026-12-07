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
	if !s.Config.AllowsGroup(strconv.FormatInt(v.Group, 10)) || !policy.Verify || (policy.Mode != v.Mode && policy.Mode != "hybrid") ||
		v.State != "pending" || time.Now().Unix() >= v.Deadline {
		return s.sendText(ctx, user, "验证窗口已关闭，请联系管理员。")
	}
	if v.Prompt != 0 {
		return s.sendText(ctx, user, "请使用当前私聊里的验证题。")
	}
	if v.Mode != "highDefense" {
		return s.sendPrivateOrdinaryChallenge(ctx, v)
	}
	remaining := int(v.Deadline - time.Now().Unix())
	if remaining < 1 {
		remaining = 1
	}
	code := 100000 + rand.IntN(900000)
	digits := strconv.Itoa(code)
	markup := highChoiceButtons(digits, func(value string) string { return fmt.Sprintf("hk:%d:%s", id, value) })
	msg, err := s.sendKeypad(ctx, user, digits, fmt.Sprintf("💣 高防图片验证（剩余约 %d 秒）\n请直接点选图片中显示的 6 位数字：", remaining), markup)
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
