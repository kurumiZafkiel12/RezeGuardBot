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
	if errors.Is(err, sql.ErrNoRows) || (err == nil && (v.User != user || v.Mode != "highDefense")) {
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
	if !s.Config.AllowsGroup(strconv.FormatInt(v.Group, 10)) || !policy.Verify || policy.Mode != v.Mode ||
		v.State != "pending" || deadline(highChallenge) >= v.MuteUntil {
		return s.sendText(ctx, user, "验证窗口已关闭，请等待限制到期或联系管理员。")
	}
	if v.Prompt != 0 {
		return s.sendText(ctx, user, "请使用当前私聊里的验证题。")
	}
	a, b := 7+rand.IntN(18), 4+rand.IntN(12)
	values := []int{a + b - 3, a + b - 1, a + b, a + b + 2, a + b + 4, a + b + 6}
	rand.Shuffle(len(values), func(i, j int) { values[i], values[j] = values[j], values[i] })
	rows := make([][]telego.InlineKeyboardButton, 2)
	for i, value := range values {
		rows[i/3] = append(rows[i/3], telego.InlineKeyboardButton{
			Text: strconv.Itoa(value), CallbackData: fmt.Sprintf("rv:%d:%d", id, value),
		})
	}
	msg, err := s.API.SendMessage(ctx, &telego.SendMessageParams{
		ChatID: chat(user), Text: fmt.Sprintf("高防验证，有效期 120 秒。%d + %d = ?", a, b),
		ReplyMarkup: &telego.InlineKeyboardMarkup{InlineKeyboard: rows},
	})
	if err != nil {
		return err
	}
	if msg == nil || msg.MessageID == 0 {
		return errors.New("private challenge message was not confirmed")
	}
	return s.Store.SaveChallenge(ctx, id, msg.MessageID, a+b, deadline(highChallenge))
}

func (s *Service) timeoutHigh(ctx context.Context, v storage.Verification) error {
	if v.Prompt == 0 || time.Now().Unix() >= v.MuteUntil {
		return s.Store.FinishVerification(ctx, v.ID, "expired")
	}
	current, err := s.member(ctx, v.Group, v.User)
	if err != nil {
		return err
	}
	if !owns(storage.Case{Kind: "mute", Until: v.MuteUntil}, current) {
		return s.Store.FinishVerification(ctx, v.ID, "cancelled")
	}
	_, err = s.Store.Penalize(ctx, storage.Case{
		Group: v.Group, User: v.User, Created: time.Now().Unix(), Until: v.MuteUntil,
		Source: fmt.Sprintf("verify:%d", v.ID), Kind: "mute", Name: v.Name, Reason: "高防私聊验证 120 秒超时",
	}, v.ID, fmt.Sprintf("%s 未在 120 秒内完成高防验证。发言仍受原 10 分钟临时限制，将于 %s（UTC）自动到期。",
		v.Name, time.Unix(v.MuteUntil, 0).UTC().Format("15:04:05")))
	return err
}
