package bot

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"strconv"
	"strings"
	"time"

	"github.com/kurumiZafkiel12/RezeGuardBot/internal/storage"
	"github.com/mymmrac/telego"
)

func (s *Service) report(ctx context.Context, msg *telego.Message) (bool, error) {
	parts := strings.Fields(msg.Text)
	if len(parts) == 0 {
		return false, nil
	}
	name, recipient, _ := strings.Cut(strings.ToLower(parts[0]), "@")
	if !strings.EqualFold(parts[0], "@admin") && (name != "/report" || recipient != "" && !strings.EqualFold(recipient, s.Username)) {
		return false, nil
	}
	enabled, err := s.Store.ReportEnabled(ctx, msg.Chat.ID)
	if err != nil {
		return true, err
	}
	reply := func(t string) (bool, error) { return true, s.sendText(ctx, msg.Chat.ID, t) }
	if !enabled {
		return reply("本群尚未启用成员举报。")
	}
	target := msg.ReplyToMessage
	if target == nil || target.From == nil || target.From.ID == msg.From.ID || target.SenderChat != nil {
		return reply("请回复要举报的其他成员消息。")
	}
	admins, err := s.API.GetChatAdministrators(ctx, &telego.GetChatAdministratorsParams{ChatID: chat(msg.Chat.ID)})
	if err != nil {
		return true, err
	}
	var destinations []int64
	for _, admin := range admins {
		user := admin.MemberUser()
		if user.IsBot || user.ID == target.From.ID || !permitted(admin, "/files") && !canDecide(admin) {
			continue
		}
		contact, err := s.Store.CanNotify(ctx, user.ID)
		if err != nil {
			return true, err
		}
		if contact || admin.MemberStatus() == telego.MemberStatusCreator {
			destinations = append(destinations, user.ID)
		}
	}
	channel, err := s.Store.LogChannel(ctx, msg.Chat.ID)
	if err != nil {
		return true, err
	}
	if channel != 0 {
		destinations = append(destinations, channel)
	}
	err = s.Store.OpenReport(ctx, storage.Report{Group: msg.Chat.ID, Target: target.From.ID, Message: target.MessageID},
		msg.From.ID, strings.TrimSpace(strings.TrimPrefix(msg.Text, parts[0])), destinations)
	if errors.Is(err, storage.ErrStale) {
		return reply("已举报、已处理或操作过于频繁。")
	}
	if err != nil {
		return true, err
	}
	return reply("举报已记录。")
}

func (s *Service) decideReport(ctx context.Context, q *telego.CallbackQuery, id int64, action string) (string, error) {
	r, err := s.Store.Report(ctx, id)
	if errors.Is(err, sql.ErrNoRows) {
		return "举报已失效。", nil
	}
	if err != nil {
		return "", err
	}
	if !s.Config.AllowsGroup(strconv.FormatInt(r.Group, 10)) {
		return "该群未启用。", nil
	}
	s.reportMu.Lock()
	defer s.reportMu.Unlock()
	r, err = s.Store.Report(ctx, id)
	if err != nil {
		return "", err
	}
	if r.State != "pending" {
		return "举报已处理。", nil
	}
	dest := q.Message.GetChat().ID
	channel, err := s.Store.LogChannel(ctx, r.Group)
	if err != nil {
		return "", err
	}
	if dest != q.From.ID && (channel == 0 || dest != channel) {
		return "此卡片已失效。", nil
	}
	valid, err := s.Store.IsReportCard(ctx, id, dest, q.Message.GetMessageID())
	if err != nil {
		return "", err
	}
	if !valid {
		return "此卡片已失效。", nil
	}
	who, err := s.member(ctx, r.Group, q.From.ID)
	if err != nil {
		return "", err
	}
	if action == "delete" && !permitted(who, "/files") ||
		(action == "mute" || action == "ban") && !canDecide(who) ||
		action == "dismiss" && !canDecide(who) && !permitted(who, "/files") {
		return "你当前没有对应的群管理权限。", nil
	}
	state := "dismissed"
	switch action {
	case "dismiss":
	case "delete":
		if err := s.API.DeleteMessage(ctx, &telego.DeleteMessageParams{ChatID: chat(r.Group), MessageID: r.Message}); err != nil {
			return "", err
		}
		state = "deleted"
	case "mute", "ban":
		if r.Target <= 0 || r.Target == q.From.ID || r.Target == s.SelfID {
			return "无法处罚该目标。", nil
		}
		defer s.lock(r.Group, r.Target)()
		target, err := s.member(ctx, r.Group, r.Target)
		if err != nil {
			return "", err
		}
		if target.MemberStatus() != telego.MemberStatusMember {
			return "举报对象当前不可处罚。", nil
		}
		now := time.Now().Unix()
		c := storage.Case{Group: r.Group, User: r.Target, Created: now, Source: fmt.Sprintf("report:%d", r.ID), Kind: action,
			Name: target.MemberUser().FirstName, Reason: fmt.Sprintf("举报 #%d 裁决", r.ID)}
		state = "banned"
		if action == "mute" {
			c.Until = now + 3600
			state = "muted"
		}
		if err := s.applySanction(ctx, c); err != nil {
			return "", err
		}
	default:
		return "操作无效。", nil
	}
	if err := s.Store.ResolveReport(ctx, r, q.From.ID, state); err != nil {
		return "", err
	}
	_, _ = s.API.EditMessageReplyMarkup(ctx, &telego.EditMessageReplyMarkupParams{ChatID: chat(dest), MessageID: q.Message.GetMessageID(), ReplyMarkup: keyboard()})
	return "举报已处理。", nil
}
