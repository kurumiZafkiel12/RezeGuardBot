package bot

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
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

func isPrivateVerifyMode(mode string) bool {
	return mode == "highDefense" || mode == "privateButton"
}

func (s *Service) joinPrivateButton(ctx context.Context, group, joined int64, user telego.User) error {
	until := deadline(highRestriction)
	v, began, err := s.Store.Begin(ctx, storage.Verification{
		Group: group, User: user.ID, Joined: joined, Deadline: until,
		MuteUntil: until, Mode: "privateButton", Name: user.FirstName,
	})
	if err != nil || !began {
		return err
	}
	if err := s.mute(ctx, group, user.ID, until, false); err != nil {
		s.Log.Warn("private-button restriction not confirmed", "group", group, "session", v.ID, "telegram_code", code(err))
		return s.Store.FinishVerification(ctx, v.ID, "cancelled")
	}
	// Try direct DM first so users who have already started the bot get zero messages in the group.
	if err := s.sendPrivateButtonChallenge(ctx, v); err == nil {
		return nil
	}
	return s.sendPrivateButtonEntry(ctx, v)
}

func (s *Service) sendPrivateButtonEntry(ctx context.Context, v storage.Verification) error {
	msg, err := s.API.SendMessage(ctx, &telego.SendMessageParams{
		ChatID: chat(v.Group),
		Text:   fmt.Sprintf("💣 %s，请点下方按钮前往私聊完成一键验证（通过或超时后本条自动清理）。", v.Name),
		ReplyMarkup: keyboard(telego.InlineKeyboardButton{
			Text: "📩 前往私聊验证", URL: fmt.Sprintf("https://t.me/%s?start=verify_%d", s.Username, v.ID),
		}),
	})
	if err != nil {
		s.Log.Warn("private-button verification entry failed", "group", v.Group, "session", v.ID, "telegram_code", code(err))
		return err
	}
	if msg == nil || msg.MessageID == 0 {
		return errors.New("group entry message was not confirmed")
	}
	return s.Store.SaveEntry(ctx, v.ID, msg.MessageID)
}

func (s *Service) sendPrivateButtonChallenge(ctx context.Context, v storage.Verification) error {
	token := 1000 + rand.IntN(8999)
	msg, err := s.API.SendMessage(ctx, &telego.SendMessageParams{
		ChatID: chat(v.User),
		Text:   "💣 入群私聊验证（有效期 120 秒）\n\n点击下方按钮即可完成验证并解除群内发言限制：",
		ReplyMarkup: keyboard(telego.InlineKeyboardButton{
			Text:         "✅ 我不是机器人，确认入群",
			CallbackData: fmt.Sprintf("rv:%d:%d", v.ID, token),
		}),
	})
	if err != nil {
		return err
	}
	if msg == nil || msg.MessageID == 0 {
		return errors.New("private challenge message was not confirmed")
	}
	return s.Store.SaveChallenge(ctx, v.ID, msg.MessageID, token, deadline(highChallenge))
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
	msg, err := s.API.SendMessage(ctx, &telego.SendMessageParams{
		ChatID: chat(v.Group),
		Text:   fmt.Sprintf("%s 已被临时限制发言 10 分钟。请打开私聊，开始后有 120 秒完成验证。", v.Name),
		ReplyMarkup: keyboard(telego.InlineKeyboardButton{
			Text: "🔐 开始验证", URL: fmt.Sprintf("https://t.me/%s?start=verify_%d", s.Username, v.ID),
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
	if errors.Is(err, sql.ErrNoRows) || (err == nil && (v.User != user || !isPrivateVerifyMode(v.Mode))) {
		return s.sendText(ctx, user, "验证入口无效。")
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
		v.State != "pending" || deadline(highChallenge) >= v.MuteUntil {
		return s.sendText(ctx, user, "验证窗口已关闭，请等待限制到期或联系管理员。")
	}
	if v.Prompt != 0 {
		return s.sendText(ctx, user, "请使用当前私聊里的验证题。")
	}
	if v.Mode == "privateButton" {
		return s.sendPrivateButtonChallenge(ctx, v)
	}
	code := 100000 + rand.IntN(900000)
	markup := keypadButtons(func(value string) string { return fmt.Sprintf("hk:%d:%s", id, value) })
	msg, err := s.sendKeypad(ctx, user, strconv.Itoa(code), "高防验证，有效期 120 秒。请依次输入图片中的数字。", markup)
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
	if v.Mode == "privateButton" {
		label = "私聊按钮验证"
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
