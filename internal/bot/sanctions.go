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

func approvalNotice(c storage.Case) string {
	if c.Kind == "mute" {
		return "申诉已通过，已恢复发言并清零违规和刷屏计数。"
	}
	return "申诉已通过，已解除封禁并清零违规和刷屏计数。"
}

func (s *Service) observeOwnSanction(ctx context.Context, event *telego.ChatMemberUpdated) error {
	group, user := event.Chat.ID, event.NewChatMember.MemberUser().ID
	defer s.lock(group, user)()
	c, err := s.Store.CurrentSanction(ctx, group, user)
	if errors.Is(err, sql.ErrNoRows) {
		return nil
	}
	if err != nil || event.Date < c.Created {
		return err
	}
	switch {
	case c.State == "applying" && !owns(c, event.OldChatMember) && owns(c, event.NewChatMember):
		return s.Store.ConfirmSanction(ctx, c, penaltyNotice(c))
	case c.State == "approving" && c.Actor > 0 && owns(c, event.OldChatMember) &&
		(event.NewChatMember.MemberStatus() == telego.MemberStatusMember || event.NewChatMember.MemberStatus() == telego.MemberStatusLeft):
		if err := s.Store.Decide(ctx, c, c.Actor, true, approvalNotice(c)); err != nil {
			return err
		}
		s.updatePenaltyCards(ctx, c.ID, fmt.Sprintf("✅ %s 的申诉已通过，处罚已解除。", c.Name))
		return nil
	}
	return nil
}

func (s *Service) updatePenaltyCards(ctx context.Context, caseID int64, text string) {
	cards, err := s.Store.PenaltyCards(ctx, caseID)
	if err != nil {
		return
	}
	for _, card := range cards {
		_, _ = s.API.EditMessageText(ctx, &telego.EditMessageTextParams{
			ChatID: chat(card.Chat), MessageID: card.Message, Text: text, ReplyMarkup: keyboard(),
		})
	}
}

func (s *Service) sanctionJobs(ctx context.Context, now int64) {
	due, err := s.Store.DueBans(ctx, now)
	if err != nil {
		s.Log.Warn("temporary-ban queue lookup failed")
	}
	for _, c := range due {
		call, cancel := context.WithTimeout(ctx, 6*time.Second)
		if _, err := s.releaseCase(call, c, "expired", "临时封禁到期"); err != nil {
			s.Log.Warn("temporary-ban release pending", "case", c.ID)
		}
		cancel()
	}
	legacy, err := s.Store.DueLegacyBans(ctx, now)
	if err != nil {
		s.Log.Warn("legacy temporary-ban queue lookup failed")
	}
	for _, c := range legacy {
		call, cancel := context.WithTimeout(ctx, 6*time.Second)
		if err := s.releaseLegacy(call, c); err != nil {
			s.Log.Warn("legacy temporary-ban release pending", "group", c.Group, "user", c.User)
		}
		cancel()
	}
	feed, err := s.Store.PendingAudit(ctx, now)
	if err != nil {
		s.Log.Warn("audit delivery queue lookup failed")
	}
	for _, a := range feed {
		call, cancel := context.WithTimeout(ctx, 6*time.Second)
		if err := s.deliverAudit(call, a); err != nil {
			s.Log.Warn("audit delivery pending", "id", a.ID)
		}
		cancel()
	}
}

func (s *Service) deliverAudit(ctx context.Context, a storage.AuditDelivery) error {
	ok, err := s.Store.ClaimAudit(ctx, a, time.Now().Unix())
	if err != nil || !ok {
		return err
	}
	params := &telego.SendMessageParams{ChatID: chat(a.Channel), Text: a.Text}
	if a.Case > 0 {
		params.ReplyMarkup = keyboard(telego.InlineKeyboardButton{Text: "↩️ 撤销处罚", CallbackData: fmt.Sprintf("ru:%d", a.Case)})
	}
	sent, sendErr := s.API.SendMessage(ctx, params)
	mid := 0
	if sent != nil && sendErr == nil {
		mid = sent.MessageID
	}
	final, cancel := context.WithTimeout(context.WithoutCancel(ctx), 3*time.Second)
	defer cancel()
	if err := s.Store.FinishAudit(final, a, mid); err != nil {
		return err
	}
	return sendErr
}
func (s *Service) notifyAdminsOfSanction(ctx context.Context, c storage.Case, snippet string) {
	if c.ID <= 0 || c.Group >= 0 {
		return
	}
	admins, err := s.API.GetChatAdministrators(ctx, &telego.GetChatAdministratorsParams{ChatID: chat(c.Group)})
	if err != nil {
		return
	}
	groupName := fmt.Sprintf("群 %d", c.Group)
	if g, gErr := s.Store.Group(ctx, c.Group); gErr == nil {
		groupName = groupDisplayName(g.Name, c.Group)
	}
	text := fmt.Sprintf("🔔 处罚通知 · %s\n• 成员：%s（%d）\n• 处置：%s\n• 原因：%s",
		groupName, c.Name, c.User, penaltyNotice(c), c.Reason)
	if strings.TrimSpace(snippet) != "" {
		text += "\n• 原消息：" + snippet
	}
	markup := keyboard(telego.InlineKeyboardButton{Text: "↩️ 撤销此处罚", CallbackData: fmt.Sprintf("ru:%d", c.ID)})
	for _, admin := range admins {
		who := admin.MemberUser()
		if !canDecide(admin) || who.IsBot || who.ID == c.User {
			continue
		}
		canDM, dmErr := s.Store.CanNotify(ctx, who.ID)
		if dmErr != nil || (!canDM && admin.MemberStatus() != telego.MemberStatusCreator) {
			continue
		}
		_, _ = s.API.SendMessage(ctx, &telego.SendMessageParams{
			ChatID: chat(who.ID), Text: text, ReplyMarkup: markup,
		})
	}
}

func (s *Service) notifyAdminsOfDelete(ctx context.Context, group, user int64, name, reason, warnTag, snippet string) {
	if group >= 0 {
		return
	}
	admins, err := s.API.GetChatAdministrators(ctx, &telego.GetChatAdministratorsParams{ChatID: chat(group)})
	if err != nil {
		return
	}
	groupName := fmt.Sprintf("群 %d", group)
	if g, gErr := s.Store.Group(ctx, group); gErr == nil {
		groupName = groupDisplayName(g.Name, group)
	}
	text := fmt.Sprintf("🗑️ 删消息通知 · %s\n• 成员：%s（%d）\n• 原因：%s%s",
		groupName, name, user, reason, warnTag)
	if strings.TrimSpace(snippet) != "" {
		text += "\n• 原消息：" + snippet
	}
	for _, admin := range admins {
		who := admin.MemberUser()
		if !canDecide(admin) || who.IsBot || who.ID == user {
			continue
		}
		canDM, dmErr := s.Store.CanNotify(ctx, who.ID)
		if dmErr != nil || (!canDM && admin.MemberStatus() != telego.MemberStatusCreator) {
			continue
		}
		_, _ = s.API.SendMessage(ctx, &telego.SendMessageParams{
			ChatID: chat(who.ID), Text: text,
		})
	}
}

func (s *Service) undoAudit(ctx context.Context, q *telego.CallbackQuery, id int64) (string, error) {
	c, err := s.Store.Case(ctx, id)
	if err != nil {
		return "", err
	}
	if !s.Config.AllowsGroup(strconv.FormatInt(c.Group, 10)) {
		return "当前群未启用。", nil
	}
	fromAdminDM := q.Message.GetChat().Type == telego.ChatTypePrivate && q.Message.GetChat().ID == q.From.ID
	if !fromAdminDM {
		channel, err := s.Store.LogChannel(ctx, c.Group)
		if err != nil {
			return "", err
		}
		if channel == 0 || q.Message.GetChat().ID != channel {
			return "该卡片已失效。", nil
		}
		ok, err := s.Store.IsAuditCard(ctx, c.ID, channel, q.Message.GetMessageID())
		if err != nil {
			return "", err
		}
		if !ok {
			return "该卡片已失效。", nil
		}
	}
	actor, err := s.member(ctx, c.Group, q.From.ID)
	if err != nil {
		return "", err
	}
	if !canDecide(actor) {
		return "需要当前群的限制成员权限。", nil
	}
	resp, err := s.releaseCase(ctx, c, "revoked", fmt.Sprintf("管理员 %d 撤销处罚", q.From.ID))
	if err == nil {
		_, _ = s.API.EditMessageReplyMarkup(ctx, &telego.EditMessageReplyMarkupParams{
			ChatID: chat(q.Message.GetChat().ID), MessageID: q.Message.GetMessageID(), ReplyMarkup: keyboard(),
		})
	}
	return resp, err
}
func (s *Service) releaseCase(ctx context.Context, c storage.Case, state, reason string) (string, error) {
	defer s.lock(c.Group, c.User)()
	c, err := s.Store.Case(ctx, c.ID)
	if err != nil {
		return "", err
	}
	if c.State != "open" && c.State != "appealed" && c.State != "rejected" {
		return "处罚已更新或已解除。", nil
	}
	latest, err := s.Store.LatestCase(ctx, c.Group, c.User)
	if err != nil {
		return "", err
	}
	if latest != c.ID {
		return "处罚已更新。", s.Store.ResolveSanction(ctx, c, "superseded", "已有较新的处罚")
	}
	who, err := s.member(ctx, c.Group, c.User)
	if err != nil {
		return "", err
	}
	if !owns(c, who) {
		return "原处罚已结束或发生变化。", s.Store.ResolveSanction(ctx, c, "superseded", "Telegram 上的处罚状态已改变")
	}
	if err := s.releaseTelegram(ctx, c); err != nil {
		return "", err
	}
	final, cancel := context.WithTimeout(context.WithoutCancel(ctx), 4*time.Second)
	defer cancel()
	if err := s.Store.ResolveSanction(final, c, state, reason); err != nil {
		return "", err
	}
	switch state {
	case "revoked":
		s.updatePenaltyCards(final, c.ID, fmt.Sprintf("✅ %s 的处罚已被管理员撤销。", c.Name))
	case "expired":
		s.updatePenaltyCards(final, c.ID, fmt.Sprintf("⏱ %s 的临时处罚已到期解除。", c.Name))
	}
	return "已解除对应处罚。", nil
}
func (s *Service) releaseTelegram(ctx context.Context, c storage.Case) error {
	if c.Kind == "mute" {
		return s.mute(ctx, c.Group, c.User, 0, true)
	}
	return s.API.UnbanChatMember(ctx, &telego.UnbanChatMemberParams{ChatID: chat(c.Group), UserID: c.User, OnlyIfBanned: true})
}
func (s *Service) releaseLegacy(ctx context.Context, old storage.LegacySanction) error {
	defer s.lock(old.Group, old.User)()
	ok, err := s.Store.MatchLegacyBan(ctx, old)
	if err != nil || !ok {
		return err
	}
	latest, err := s.Store.LatestCase(ctx, old.Group, old.User)
	if err != nil {
		return err
	}
	if latest == 0 {
		who, err := s.member(ctx, old.Group, old.User)
		if err != nil {
			return err
		}
		c := storage.Case{Group: old.Group, User: old.User, Until: old.Until, Kind: "ban"}
		if owns(c, who) {
			if err := s.releaseTelegram(ctx, c); err != nil {
				return err
			}
		}
	}
	return s.Store.ForgetLegacyBan(ctx, old)
}

func (s *Service) configureLog(ctx context.Context, msg *telego.Message, args []string) error {
	if len(args) != 1 {
		return s.sendText(ctx, msg.Chat.ID, "用法：/logchannel <频道 ID|off>")
	}
	var channel int64
	if !strings.EqualFold(args[0], "off") {
		id, err := strconv.ParseInt(args[0], 10, 64)
		if err != nil || id >= 0 {
			return s.sendText(ctx, msg.Chat.ID, "请输入频道 ID。")
		}
		c, err := s.API.GetChat(ctx, &telego.GetChatParams{ChatID: chat(id)})
		if err != nil {
			return err
		}
		if c == nil || c.Type != telego.ChatTypeChannel {
			return s.sendText(ctx, msg.Chat.ID, "请指定可访问的频道。")
		}
		belongs, err := s.member(ctx, id, msg.From.ID)
		if err != nil {
			return err
		}
		if !canPost(belongs) {
			return s.sendText(ctx, msg.Chat.ID, "需要目标频道的发布权限。")
		}
		bot, err := s.member(ctx, id, s.SelfID)
		if err != nil {
			return err
		}
		if !canPost(bot) {
			return s.sendText(ctx, msg.Chat.ID, "请先授予 Bot 频道发布权限。")
		}
		channel = id
	}
	if err := s.Store.SetLogChannel(ctx, msg.Chat.ID, channel); err != nil {
		return err
	}
	if err := s.Store.AuditAction(ctx, msg.Chat.ID, msg.From.ID, "GO_SETTINGS", "日志频道已更新"); err != nil {
		return err
	}
	return s.sendText(ctx, msg.Chat.ID, "日志频道已更新。")
}

func canPost(who telego.ChatMember) bool {
	switch member := who.(type) {
	case *telego.ChatMemberOwner:
		return true
	case *telego.ChatMemberAdministrator:
		return member.CanPostMessages
	default:
		return false
	}
}
