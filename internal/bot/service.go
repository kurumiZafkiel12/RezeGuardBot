package bot

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"log/slog"
	"math/rand/v2"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/kurumiZafkiel12/RezeGuardBot/internal/config"
	"github.com/kurumiZafkiel12/RezeGuardBot/internal/storage"
	"github.com/mymmrac/telego"
	"github.com/mymmrac/telego/telegoapi"
)

const ordinaryWindow = 90 * time.Second

type Service struct {
	CAS         CAS
	API         *telego.Bot
	Store       storage.Repository
	Sessions    storage.Sessions
	Config      config.Config
	Log         *slog.Logger
	Username    string
	SelfID      int64
	memberMu    [64]sync.Mutex
	groupLockMu sync.Mutex
	reportMu    sync.Mutex
	scanSlots   chan struct{}
	scanOnce    sync.Once
	previewMu   sync.Mutex
	previews    map[int64]previewSession
	wizardMu    sync.Mutex
	wizards     map[int64]panelWizard
	panelMu       sync.Mutex
	lastPanel     map[int64]int
	repeatMu      sync.Mutex
	repeatContact map[string]repeatContactEntry
}

func chat(id int64) telego.ChatID { return telego.ChatID{ID: id} }

func (s *Service) lock(group, user int64) func() {
	m := &s.memberMu[uint64(group^user)%uint64(len(s.memberMu))]
	m.Lock()
	return m.Unlock
}

func (s *Service) Handle(ctx context.Context, update telego.Update) error {
	switch {
	case update.MyChatMember != nil:
		event := update.MyChatMember
		if event.Chat.Type == telego.ChatTypeSupergroup && s.Config.AllowsGroup(strconv.FormatInt(event.Chat.ID, 10)) &&
			event.NewChatMember != nil && event.NewChatMember.MemberIsMember() {
			return s.Store.UpsertGroup(ctx, event.Chat.ID, event.Chat.Title)
		}
		return nil
	case update.ChatJoinRequest != nil:
		return s.queueEntry(ctx, update)
	case update.ChatMember != nil:
		event := update.ChatMember
		if event.Chat.Type != telego.ChatTypeSupergroup || !s.Config.AllowsGroup(strconv.FormatInt(event.Chat.ID, 10)) ||
			event.NewChatMember == nil || event.OldChatMember == nil {
			return nil
		}
		if err := s.observeRemoval(ctx, event); err != nil {
			return err
		}
		switch {
		case event.NewChatMember.MemberStatus() == telego.MemberStatusMember && !event.OldChatMember.MemberIsMember():
			user := event.NewChatMember.MemberUser()
			if !user.IsBot {
				if err := s.Store.RememberGroupMember(ctx, event.Chat.ID, user.ID, event.Date); err != nil {
					return err
				}
			}
			if err := s.join(ctx, event.Chat.ID, event.Date, user); err != nil {
				return err
			}
			return s.welcome(ctx, event.Chat.ID, event.Chat.Title, user)
		case event.From.ID == s.SelfID:
			if owns(storage.Case{Kind: "mute"}, event.NewChatMember) {
				if err := s.confirmTimeoutUpdate(ctx, event); err != nil {
					return err
				}
			}
			return s.observeOwnSanction(ctx, event)
		case event.From.ID != s.SelfID && event.NewChatMember.MemberStatus() != telego.MemberStatusMember:
			return s.markExternalChange(ctx, event)
		}
	case update.CallbackQuery != nil:
		return s.callback(ctx, update.CallbackQuery)
	case update.Message != nil:
		return s.message(ctx, update.Message, false)
	case update.EditedMessage != nil:
		return s.message(ctx, update.EditedMessage, true)
	}
	return nil
}

func (s *Service) join(ctx context.Context, group, joined int64, user telego.User) error {
	if user.IsBot || joined <= 0 || time.Now().Unix()-joined > 90 {
		return nil
	}
	defer s.lock(group, user.ID)()
	if handled, err := s.raidJoin(ctx, group, joined, user); handled || err != nil {
		return err
	}
	policy, err := s.Store.Group(ctx, group)
	if err != nil || !policy.Verify {
		return err
	}
	switch policy.Mode {
	case "compute", "highDefense", "emoji", "joinChannel", "hybrid":
	default:
		return nil
	}
	if trusted, err := s.Store.Trusted(ctx, group, user.ID); err != nil || trusted {
		return err
	}
	_, legacyPrompt, err := s.Sessions.LegacyCaptcha(ctx, group, user.ID)
	if err != nil || legacyPrompt != 0 {
		return err
	}
	guard, err := s.Store.AdvancedGuard(ctx, group)
	if err != nil {
		return err
	}
	earlier, err := s.Store.Active(ctx, group, user.ID)
	if err == nil && earlier.Joined >= joined {
		if earlier.Joined == joined && earlier.State == "pending" && earlier.Entry == 0 && earlier.Prompt == 0 && (earlier.Mode == "highDefense" || guard.VerifyInDM) {
			current, err := s.member(ctx, group, user.ID)
			if err != nil || !owns(storage.Case{Kind: "mute", Until: earlier.MuteUntil}, current) {
				return err
			}
			if earlier.Mode == "highDefense" {
				return s.sendHighEntry(ctx, earlier)
			}
			return s.sendPrivateJumpEntry(ctx, earlier)
		}
		return nil
	}
	if err != nil && !errors.Is(err, sql.ErrNoRows) {
		return err
	}
	member, err := s.member(ctx, group, user.ID)
	if err != nil || member.MemberStatus() != telego.MemberStatusMember {
		return err
	}
	chosenMode := policy.Mode
	if chosenMode == "hybrid" {
		pool := parseHybridModes(guard.HybridModes)
		chosenMode = pickHybridMode(pool)
		if chosenMode == "joinChannel" {
			if _, chErr := s.linkedChannel(ctx, group); chErr != nil {
				chosenMode = "compute"
				for _, m := range pool {
					if m != "joinChannel" {
						chosenMode = m
						break
					}
				}
			}
		}
	}
	if chosenMode == "highDefense" {
		return s.joinHigh(ctx, group, joined, user)
	}
	if guard.VerifyInDM {
		if chosenMode == "joinChannel" {
			if _, err := s.linkedChannel(ctx, group); err != nil {
				s.Log.Warn("linked channel verification unavailable", "group", group)
				return nil
			}
		}
		return s.joinPrivateJump(ctx, group, joined, user, chosenMode)
	}
	a, b := 2+rand.IntN(8), 2+rand.IntN(8)
	answer := a + b
	if chosenMode == "emoji" {
		answer = rand.IntN(len(verificationEmojis))
	}
	var channel *telego.ChatFullInfo
	if chosenMode == "joinChannel" {
		channel, err = s.linkedChannel(ctx, group)
		if err != nil {
			s.Log.Warn("linked channel verification unavailable", "group", group)
			return nil
		}
	}
	muteUntil := deadline(ordinaryWindow + 2*time.Minute)
	v, began, err := s.Store.Begin(ctx, storage.Verification{
		Group: group, User: user.ID, Joined: joined, Deadline: deadline(ordinaryWindow),
		MuteUntil: muteUntil, Mode: chosenMode, Name: user.FirstName, Answer: answer,
	})
	if err != nil || !began {
		return err
	}
	if err := s.mute(ctx, group, user.ID, muteUntil, false); err != nil {
		s.Log.Warn("ordinary verification restriction not confirmed", "group", group, "session", v.ID, "telegram_code", code(err))
		return s.Store.FinishVerification(ctx, v.ID, "cancelled")
	}
	choices := []int{v.Answer - 1, v.Answer, v.Answer + 2}
	rand.Shuffle(len(choices), func(i, j int) { choices[i], choices[j] = choices[j], choices[i] })
	buttons := make([]telego.InlineKeyboardButton, 0, len(choices))
	for _, choice := range choices {
		buttons = append(buttons, telego.InlineKeyboardButton{Text: strconv.Itoa(choice),
			CallbackData: fmt.Sprintf("rv:%d:%d", v.ID, choice)})
	}
	prompt := fmt.Sprintf("💣 %s，欢迎～先在 90 秒内答完这道题再发言哦：%d + %d = ?", user.FirstName, a, b)
	markup := keyboard(buttons...)
	if chosenMode == "emoji" {
		prompt = fmt.Sprintf("💣 %s，欢迎～请在 90 秒内点选「%s」，答对就放你进去聊天。", user.FirstName, verificationEmojis[answer].Name)
		markup = emojiButtons(func(value int) string { return fmt.Sprintf("rv:%d:%d", v.ID, value) })
	}
	if chosenMode == "joinChannel" {
		prompt = fmt.Sprintf("💣 %s，欢迎～请在 90 秒内关注关联频道并点击完成验证哦。", user.FirstName)
		markup = keyboard(telego.InlineKeyboardButton{Text: "📢 关注频道", URL: "https://t.me/" + channel.Username},
			telego.InlineKeyboardButton{Text: "✅ 完成验证", CallbackData: fmt.Sprintf("rv:%d:%d", v.ID, answer)})
	}
	markup.InlineKeyboard = append(markup.InlineKeyboard, []telego.InlineKeyboardButton{
		{Text: "👮 管理员直接通过", CallbackData: fmt.Sprintf("rva:%d", v.ID)},
	})
	sent, err := s.API.SendMessage(ctx, &telego.SendMessageParams{ChatID: chat(group), Text: prompt, ReplyMarkup: markup})
	if err != nil || sent == nil {
		s.Log.Warn("verification prompt not confirmed", "group", group, "session", v.ID, "telegram_code", code(err))
		if current, lookupErr := s.member(ctx, group, user.ID); lookupErr == nil && ownsVerificationMute(v, current) {
			_ = s.mute(ctx, group, user.ID, 0, true)
		}
		return s.Store.FinishVerification(ctx, v.ID, "cancelled")
	}
	return s.Store.SavePrompt(ctx, v.ID, sent.MessageID)
}

func (s *Service) adminApproveVerify(ctx context.Context, q *telego.CallbackQuery, id int64) (string, error) {
	v, err := s.Store.Verification(ctx, id)
	if errors.Is(err, sql.ErrNoRows) {
		return "该验证已失效或已完成。", nil
	}
	if err != nil {
		return "", err
	}
	if q.Message.GetChat().ID != v.Group || !s.Config.AllowsGroup(strconv.FormatInt(v.Group, 10)) {
		return "该验证按钮已失效。", nil
	}
	actor, err := s.member(ctx, v.Group, q.From.ID)
	if err != nil {
		return "", err
	}
	if !canDecide(actor) {
		return "仅群管理员（需限制成员权限）可直接通过。", nil
	}
	defer s.lock(v.Group, v.User)()
	v, err = s.Store.Verification(ctx, id)
	if err != nil {
		return "", err
	}
	origin := v.Group
	if isPrivateChallenge(v) {
		origin = v.User
	}
	if v.State == "releasing" {
		return s.finishVerificationRelease(ctx, v, origin)
	}
	if v.State != "pending" {
		return "该验证已结束。", nil
	}
	if v.MuteUntil > 0 {
		resp, err := s.beginVerificationRelease(ctx, v, origin)
		if err != nil {
			return "", err
		}
		_ = s.Store.AuditAction(ctx, v.Group, q.From.ID, "GO_VERIFY_ADMIN_PASS", fmt.Sprintf("user=%d session=%d", v.User, v.ID))
		if resp == "✅ 验证通过。" {
			return "✅ 已由管理员直接通过验证并解除限制。", nil
		}
		return resp, nil
	}
	if err := s.Store.FinishVerification(ctx, v.ID, "verified"); err != nil {
		return "", err
	}
	if v.Prompt > 0 {
		_ = s.API.DeleteMessage(ctx, &telego.DeleteMessageParams{ChatID: chat(origin), MessageID: v.Prompt})
	}
	if v.Entry > 0 {
		_ = s.API.DeleteMessage(ctx, &telego.DeleteMessageParams{ChatID: chat(v.Group), MessageID: v.Entry})
	}
	_ = s.Store.AuditAction(ctx, v.Group, q.From.ID, "GO_VERIFY_ADMIN_PASS", fmt.Sprintf("user=%d session=%d", v.User, v.ID))
	return "✅ 已由管理员直接通过验证。", nil
}

func (s *Service) verify(ctx context.Context, query *telego.CallbackQuery, id int64, answer int) (string, error) {
	v, err := s.Store.Verification(ctx, id)
	if errors.Is(err, sql.ErrNoRows) {
		return "验证已失效。", nil
	}
	if err != nil {
		return "", err
	}
	defer s.lock(v.Group, v.User)()
	v, err = s.Store.Verification(ctx, id)
	if err != nil {
		return "", err
	}
	latest, err := s.Store.Active(ctx, v.Group, v.User)
	if err != nil {
		return "", err
	}
	origin := v.Group
	if isPrivateChallenge(v) {
		origin = v.User
	}
	if query.From.ID != v.User || query.Message.GetChat().ID != origin || query.Message.GetMessageID() != v.Prompt ||
		latest.ID != v.ID || !s.Config.AllowsGroup(strconv.FormatInt(v.Group, 10)) {
		return "验证已失效或不属于你。", nil
	}
	if v.State == "releasing" {
		return s.finishVerificationRelease(ctx, v, origin)
	}
	if v.State != "pending" || time.Now().Unix() >= v.Deadline {
		return "验证已失效或不属于你。", nil
	}
	policy, err := s.Store.Group(ctx, v.Group)
	if err != nil {
		return "", err
	}
	if !policy.Verify || (policy.Mode != v.Mode && policy.Mode != "hybrid") {
		return "本群验证设置已有变更。", nil
	}
	if answer != v.Answer || (v.Mode == "highDefense" && v.Answer >= 100000) {
		return "答案有误。", nil
	}
	if v.Mode == "joinChannel" {
		channel, err := s.linkedChannel(ctx, v.Group)
		if err != nil {
			return "目前无法核验关联频道。", nil
		}
		member, err := s.member(ctx, channel.ID, v.User)
		if err != nil {
			return "", err
		}
		if !member.MemberIsMember() {
			return "请先关注本群关联频道。", nil
		}
	}
	if v.MuteUntil > 0 {
		return s.beginVerificationRelease(ctx, v, origin)
	}
	if err := s.Store.FinishVerification(ctx, v.ID, "verified"); err != nil {
		return "", err
	}
	_ = s.API.DeleteMessage(ctx, &telego.DeleteMessageParams{ChatID: chat(origin), MessageID: v.Prompt})
	if v.Entry > 0 {
		_ = s.API.DeleteMessage(ctx, &telego.DeleteMessageParams{ChatID: chat(v.Group), MessageID: v.Entry})
	}
	if origin == v.User {
		label := fmt.Sprintf("群 %d", v.Group)
		if g, gErr := s.Store.Group(ctx, v.Group); gErr == nil {
			label = groupDisplayName(g.Name, v.Group)
		}
		_ = s.sendText(ctx, v.User, fmt.Sprintf("✅ 验证通过！你在「%s」的发言限制已解除，现在可以回到群里聊天啦～", label))
	}
	return "✅ 验证通过。", nil
}

func (s *Service) timeout(ctx context.Context, id int64) error {
	v, err := s.Store.Verification(ctx, id)
	if err != nil {
		return err
	}
	defer s.lock(v.Group, v.User)()
	v, err = s.Store.Verification(ctx, id)
	if err != nil || (v.State != "pending" && v.State != "applying" && v.State != "releasing") || v.Deadline > time.Now().Unix() {
		return err
	}
	latest, err := s.Store.Active(ctx, v.Group, v.User)
	if err != nil {
		return err
	}
	if latest.ID == v.ID && v.State == "releasing" {
		origin := v.Group
		if isPrivateChallenge(v) {
			origin = v.User
		}
		_, err := s.finishVerificationRelease(ctx, v, origin)
		return err
	}
	policy, err := s.Store.Group(ctx, v.Group)
	if err != nil {
		return err
	}
	modeAllowed := v.Mode == "manualVerify" || (policy.Verify && (policy.Mode == v.Mode || policy.Mode == "hybrid"))
	if latest.ID != v.ID || !modeAllowed {
		return s.Store.FinishVerification(ctx, v.ID, "cancelled")
	}
	if v.Mode == "manualVerify" {
		return s.timeoutManualVerify(ctx, v)
	}
	if v.Mode == "highDefense" {
		return s.timeoutHigh(ctx, v)
	}
	if v.Prompt == 0 && v.Entry == 0 {
		return s.Store.FinishVerification(ctx, v.ID, "cancelled")
	}
	current, err := s.member(ctx, v.Group, v.User)
	if err != nil {
		return err
	}
	inSession := current.MemberStatus() == telego.MemberStatusMember ||
		ownsVerificationMute(v, current)
	if !inSession {
		if v.State == "applying" && owns(storage.Case{Kind: "mute"}, current) {
			if time.Now().Unix() < v.Deadline+120 {
				// A delayed Bot API response may have applied the mute. Wait for Telegram
				// to tell us who imposed it before attributing it to this session.
				return nil
			}
			s.Log.Warn("verification mute ownership needs review", "group", v.Group, "session", v.ID)
			return s.Store.FinishVerification(ctx, v.ID, "review")
		}
		return s.Store.FinishVerification(ctx, v.ID, "cancelled")
	}
	if v.State == "pending" {
		if err := s.Store.BeginTimeout(ctx, v.ID); err != nil {
			return err
		}
	}
	if err := s.mute(ctx, v.Group, v.User, 0, false); err != nil {
		s.Log.Warn("verification timeout restriction not confirmed", "group", v.Group, "session", v.ID, "telegram_code", code(err))
		return err
	}
	// Telegram has already performed a side effect. Finish the short database
	// transaction even if this delivery's request context was just cancelled.
	final, cancel := context.WithTimeout(context.WithoutCancel(ctx), 4*time.Second)
	defer cancel()
	return s.finishTimeout(final, v)
}

func isOrdinaryMode(mode string) bool {
	return mode == "compute" || mode == "emoji" || mode == "joinChannel"
}

func (s *Service) confirmTimeoutUpdate(ctx context.Context, event *telego.ChatMemberUpdated) error {
	oldStatus := event.OldChatMember.MemberStatus()
	if oldStatus != telego.MemberStatusMember && oldStatus != telego.MemberStatusRestricted {
		return nil
	}
	user := event.NewChatMember.MemberUser().ID
	defer s.lock(event.Chat.ID, user)()
	v, err := s.Store.Active(ctx, event.Chat.ID, user)
	if errors.Is(err, sql.ErrNoRows) {
		return nil
	}
	if err != nil || v.State != "applying" || !isOrdinaryMode(v.Mode) || event.Date < v.Deadline {
		return err
	}
	if oldStatus == telego.MemberStatusRestricted && (v.MuteUntil == 0 || !owns(storage.Case{Kind: "mute", Until: v.MuteUntil}, event.OldChatMember)) {
		return nil
	}
	return s.finishTimeout(ctx, v)
}

func (s *Service) finishTimeout(ctx context.Context, v storage.Verification) error {
	penalized, err := s.Store.Penalize(ctx, storage.Case{
		Group: v.Group, User: v.User, Created: time.Now().Unix(), Source: fmt.Sprintf("verify:%d", v.ID),
		Kind: "mute", Reason: "入群验证 90 秒超时永久禁言", Name: v.Name,
	}, v.ID, fmt.Sprintf("💣 %s 90 秒没答完题，拉环已扣——暂时永久静默啦。觉得冤枉就点下面申诉吧。", v.Name))
	if err != nil {
		return err
	}
	if v.Prompt > 0 {
		origin := v.Group
		if isPrivateChallenge(v) {
			origin = v.User
		}
		_ = s.API.DeleteMessage(ctx, &telego.DeleteMessageParams{ChatID: chat(origin), MessageID: v.Prompt})
	}
	if v.Entry > 0 {
		_ = s.API.DeleteMessage(ctx, &telego.DeleteMessageParams{ChatID: chat(v.Group), MessageID: v.Entry})
	}
	s.notifyAdminsOfSanction(ctx, penalized, "")
	return nil
}

func (s *Service) message(ctx context.Context, msg *telego.Message, edited bool) error {
	if msg.From == nil || msg.From.IsBot || msg.SenderChat != nil {
		return nil
	}
	if msg.Chat.Type == telego.ChatTypePrivate && !edited {
		if err := s.Store.RememberPrivate(ctx, msg.From.ID); err != nil {
			return err
		}
		if strings.TrimSpace(msg.Text) == "/preview" {
			return s.previewMenu(ctx, msg.From.ID)
		}
		if raw, ok := strings.CutPrefix(strings.TrimSpace(msg.Text), "/start p2rules_"); ok {
			return s.privateRules(ctx, msg.From.ID, raw)
		}
		if raw, ok := strings.CutPrefix(strings.TrimSpace(msg.Text), "/rules "); ok {
			return s.privateRules(ctx, msg.From.ID, raw)
		}
		if payload, ok := strings.CutPrefix(strings.TrimSpace(msg.Text), "/start appeal_"); ok {
			id, err := strconv.ParseInt(payload, 10, 64)
			if err != nil || id <= 0 {
				return s.sendText(ctx, msg.Chat.ID, "申诉链接无效。")
			}
			response, err := s.appeal(ctx, id, msg.From.ID, msg.Chat.ID)
			if err != nil {
				return err
			}
			return s.sendText(ctx, msg.Chat.ID, response)
		}
		if payload, ok := strings.CutPrefix(strings.TrimSpace(msg.Text), "/start verify_"); ok {
			return s.openHigh(ctx, msg.From.ID, payload)
		}
		if payload, ok := strings.CutPrefix(strings.TrimSpace(msg.Text), "/start manage_"); ok {
			return s.openGroupPanel(ctx, msg.From.ID, payload)
		}
		if strings.TrimSpace(msg.Text) == "/cancel" {
			if s.clearWizard(msg.From.ID) {
				return s.sendText(ctx, msg.Chat.ID, "已取消当前设置向导。")
			}
			return s.sendText(ctx, msg.Chat.ID, "当前没有进行中的设置向导。")
		}
		if strings.TrimSpace(msg.Text) == "/me" {
			return s.sendMemberSelfCheck(ctx, msg.From.ID)
		}
		if strings.TrimSpace(msg.Text) == "/help" {
			return s.sendPrivateHelp(ctx, msg.Chat.ID)
		}
		if strings.TrimSpace(msg.Text) == "/start" {
			return s.sendStartMenu(ctx, msg.Chat.ID)
		}
		if !strings.HasPrefix(strings.TrimSpace(msg.Text), "/") {
			if handled, err := s.handlePrivateWizard(ctx, msg); handled || err != nil {
				return err
			}
		}
		return nil
	}
	group := msg.Chat.ID
	if msg.Chat.Type == telego.ChatTypeGroup && !edited && s.Config.AllowsGroup(strconv.FormatInt(group, 10)) {
		if serviceMessage(msg) {
			_, err := s.enforceControls(ctx, msg, edited)
			return err
		}
		fields := strings.Fields(msg.Text)
		if len(fields) > 0 {
			cmd, owner, _ := strings.Cut(strings.ToLower(fields[0]), "@")
			if (owner == "" || strings.EqualFold(owner, s.Username)) && (cmd == "/start" || cmd == "/setbot" || cmd == "/help") {
				return s.sendText(ctx, group, "💣 收到啦～不过这个群目前还是「普通群」，Telegram 限制普通群无法使用入群验证与精细禁言。\n\n请在群设置里把「新成员聊天记录」改为「可见」（或设置公开链接）自动升级为超级群，之后再发 /setbot 就能完整接管啦！")
			}
		}
		return nil
	}
	if msg.Chat.Type != telego.ChatTypeSupergroup || !s.Config.AllowsGroup(strconv.FormatInt(group, 10)) {
		return nil
	}
	if !edited {
		if msg.NewChatTitle != "" {
			_ = s.Store.UpsertGroup(ctx, group, msg.NewChatTitle)
		}
		if handled, err := s.communityMessage(ctx, msg); handled || err != nil {
			return err
		}
		if handled, err := s.report(ctx, msg); handled || err != nil {
			return err
		}
		if handled, err := s.command(ctx, msg); handled || err != nil {
			return err
		}
	}
	if handled, err := s.enforceControls(ctx, msg, edited); handled || err != nil {
		return err
	}
	body := msg.Text
	if body == "" {
		body = msg.Caption
	}
	if handled, err := s.enforceAdvanced(ctx, msg, body, edited); handled || err != nil {
		return err
	}
	if body == "" || strings.HasPrefix(body, "/") {
		return nil
	}
	return s.moderate(ctx, msg, edited, body)
}

func (s *Service) moderate(ctx context.Context, msg *telego.Message, edited bool, body string) error {
	group, user := msg.Chat.ID, msg.From.ID
	if dry, err := s.Store.DryRun(ctx, group); err != nil || dry {
		return err
	}
	trusted, err := s.Store.Trusted(ctx, group, user)
	if err != nil || trusted {
		return err
	}
	if handled, err := s.contentModeration(ctx, msg, body, edited); handled || err != nil {
		return err
	}
	if handled, err := s.localRules(ctx, msg, body, edited); handled || err != nil {
		return err
	}
	action, reason, err := s.Store.AdMatch(ctx, group, body, false)
	if err != nil || (action == "" && edited) {
		return err
	}
	if action == "" {
		enabled, _, err := s.Store.AdMatch(ctx, group, "", true)
		if err != nil || enabled == "" {
			return err
		}
		ok, err := s.Sessions.Claim(ctx, fmt.Sprintf("reze:go:bio:%d:%d", group, user), 5*time.Minute)
		if err != nil || !ok {
			return err
		}
		profile, err := s.API.GetChat(ctx, &telego.GetChatParams{ChatID: chat(user)})
		if err != nil || profile == nil {
			return nil
		}
		if profile.Bio == "" {
			return nil
		}
		action, reason, err = s.Store.AdMatch(ctx, group, profile.Bio, true)
		if err != nil || action == "" {
			return err
		}
	}
	defer s.lock(group, user)()
	member, err := s.member(ctx, group, user)
	if err != nil || member.MemberStatus() != telego.MemberStatusMember {
		return err
	}
	switch action {
	case "delete":
		return s.API.DeleteMessage(ctx, &telego.DeleteMessageParams{ChatID: chat(group), MessageID: msg.MessageID})
	case "mute", "ban":
	default:
		return nil
	}
	var until int64
	if action == "mute" {
		until = time.Now().Add(time.Hour).Unix()
	}
	c := storage.Case{Group: group, User: user, Created: time.Now().Unix(), Until: until,
		Source: fmt.Sprintf("ad:%d", msg.MessageID), Kind: action, Name: msg.From.FirstName, Reason: reason}
	if err := s.applySanction(ctx, c); err != nil {
		return err
	}
	_ = s.API.DeleteMessage(ctx, &telego.DeleteMessageParams{ChatID: chat(group), MessageID: msg.MessageID})
	return nil
}

func (s *Service) callback(ctx context.Context, q *telego.CallbackQuery) error {
	if strings.HasPrefix(q.Data, "pm:") {
		return s.panelCallback(ctx, q)
	}
	if strings.HasPrefix(q.Data, "pv:") {
		return s.previewCallback(ctx, q)
	}
	if q.Message == nil {
		return nil
	}
	parts := strings.Split(q.Data, ":")
	if len(parts) < 2 {
		return nil
	}
	id, err := strconv.ParseInt(parts[1], 10, 64)
	if err != nil || id <= 0 {
		return nil
	}
	var response string
	switch parts[0] {
	case "hk":
		if len(parts) != 3 {
			return nil
		}
		response, err = s.highKey(ctx, q, id, parts[2])
	case "rva":
		if len(parts) != 2 {
			return nil
		}
		response, err = s.adminApproveVerify(ctx, q, id)
	case "rv":
		if len(parts) != 3 {
			return nil
		}
		answer, err := strconv.Atoi(parts[2])
		if err != nil {
			return nil
		}
		response, err = s.verify(ctx, q, id, answer)
		if err != nil {
			return err
		}
	case "ry", "rn":
		if len(parts) != 2 {
			return nil
		}
		response, err = s.decide(ctx, q, id, parts[0] == "ry")
	case "ru":
		if len(parts) != 2 {
			return nil
		}
		response, err = s.undoAudit(ctx, q, id)
	case "rr":
		if len(parts) != 3 {
			return nil
		}
		response, err = s.decideReport(ctx, q, id, parts[2])
	case "re":
		if len(parts) != 3 {
			return nil
		}
		response, err = s.entryAnswer(ctx, q, id, parts[2])
	default:
		return nil
	}
	if err != nil {
		return err
	}
	return s.API.AnswerCallbackQuery(ctx, &telego.AnswerCallbackQueryParams{CallbackQueryID: q.ID, Text: response, ShowAlert: true})
}

func (s *Service) appeal(ctx context.Context, id, user, origin int64) (string, error) {
	c, err := s.Store.Case(ctx, id)
	if errors.Is(err, sql.ErrNoRows) {
		return "申诉已失效。", nil
	}
	if err != nil {
		return "", err
	}
	if c.User != user || (origin != user && origin != c.Group) || !s.Config.AllowsGroup(strconv.FormatInt(c.Group, 10)) {
		return "此申诉入口不属于你。", nil
	}
	defer s.lock(c.Group, c.User)()
	c, err = s.Store.Case(ctx, id)
	if err != nil {
		return "", err
	}
	if c.State != "open" {
		return "申诉已提交、已处理或处罚已被替换。", nil
	}
	latest, err := s.Store.LatestCase(ctx, c.Group, c.User)
	if err != nil {
		return "", err
	}
	member, err := s.member(ctx, c.Group, c.User)
	if err != nil {
		return "", err
	}
	if latest != c.ID || !owns(c, member) || (c.Until > 0 && c.Until <= time.Now().Unix()) {
		return "原处罚已到期或已发生变化。", nil
	}
	admins, err := s.API.GetChatAdministrators(ctx, &telego.GetChatAdministratorsParams{ChatID: chat(c.Group)})
	if err != nil {
		return "", err
	}
	recipients := make(map[int64]struct{})
	for _, admin := range admins {
		who := admin.MemberUser()
		if !canDecide(admin) || who.IsBot || who.ID == user {
			continue
		}
		private, err := s.Store.CanNotify(ctx, who.ID)
		if err != nil {
			return "", err
		}
		if private || admin.MemberStatus() == telego.MemberStatusCreator {
			recipients[who.ID] = struct{}{}
		}
	}
	channel, err := s.Store.LogChannel(ctx, c.Group)
	if err != nil {
		return "", err
	}
	if channel != 0 {
		recipients[channel] = struct{}{}
	}
	if len(recipients) == 0 {
		return "暂时没有可联系的管理员，请联系群主。", nil
	}
	group, err := s.Store.Group(ctx, c.Group)
	if err != nil {
		return "", err
	}
	ids := make([]int64, 0, len(recipients))
	for target := range recipients {
		ids = append(ids, target)
	}
	body := fmt.Sprintf("🛡️ 申诉 #%d\n群：%s（%d）\n成员：%s（%d）\n原因：%s\n提交时间：%s",
		c.ID, group.Name, c.Group, c.Name, c.User, c.Reason, time.Now().UTC().Format(time.RFC3339))
	err = s.Store.OpenAppeal(ctx, c, time.Now().Add(3*time.Minute).Unix(), ids, body)
	if errors.Is(err, storage.ErrStale) {
		return "申诉已提交或仍在 3 分钟冷却期。", nil
	}
	if err != nil {
		return "", err
	}
	return "申诉已提交，正在通知管理员。", nil
}

func (s *Service) decide(ctx context.Context, q *telego.CallbackQuery, id int64, allow bool) (string, error) {
	c, err := s.Store.Case(ctx, id)
	if errors.Is(err, sql.ErrNoRows) {
		return "案件已失效。", nil
	}
	if err != nil {
		return "", err
	}
	actor, origin := q.From.ID, q.Message.GetChat().ID
	if !s.Config.AllowsGroup(strconv.FormatInt(c.Group, 10)) {
		return "本群当前未启用。", nil
	}
	defer s.lock(c.Group, c.User)()
	currentChannel, err := s.Store.LogChannel(ctx, c.Group)
	if err != nil {
		return "", err
	}
	if actor == c.User || (origin != actor && (origin == 0 || origin != currentChannel)) {
		return "此处无法裁决。", nil
	}
	bound, err := s.Store.IsAppealCard(ctx, id, origin, q.Message.GetMessageID())
	if err != nil {
		return "", err
	}
	if !bound {
		return "请从机器人投递的申诉卡片裁决。", nil
	}
	admin, err := s.member(ctx, c.Group, actor)
	if err != nil {
		return "", err
	}
	if !canDecide(admin) {
		return "你当前没有本群限制成员的权限。", nil
	}
	c, err = s.Store.Case(ctx, id)
	if err != nil {
		return "", err
	}
	if c.State != "appealed" && (c.State != "approving" || c.Actor != actor || !allow) {
		return "该案件已处理或处罚已被替换。", nil
	}
	if c.Until > 0 && c.Until <= time.Now().Unix() {
		return "原处罚已到期。", nil
	}
	result := "申诉被拒绝，维持原处罚。"
	if allow {
		latest, err := s.Store.LatestCase(ctx, c.Group, c.User)
		if err != nil {
			return "", err
		}
		now, err := s.member(ctx, c.Group, c.User)
		if err != nil {
			return "", err
		}
		if latest != c.ID || !owns(c, now) {
			return "处罚状态已变化，请人工复核。", nil
		}
		if c.State == "appealed" {
			if err := s.Store.StartApproval(ctx, c, actor); err != nil {
				return "", err
			}
		}
		err = s.releaseTelegram(ctx, c)
		result = approvalNotice(c)
		if err != nil {
			return "Telegram 未确认解除处罚，请稍后重试。", nil
		}
	}
	final, cancel := context.WithTimeout(context.WithoutCancel(ctx), 4*time.Second)
	defer cancel()
	if err := s.Store.Decide(final, c, actor, allow, result); err != nil {
		return "", err
	}
	cards, err := s.Store.AppealCards(final, id)
	if err != nil || len(cards) == 0 {
		cards = []storage.NoticeCard{{Chat: origin, Message: q.Message.GetMessageID()}}
	}
	for _, card := range cards {
		_, _ = s.API.EditMessageReplyMarkup(ctx, &telego.EditMessageReplyMarkupParams{
			ChatID: chat(card.Chat), MessageID: card.Message, ReplyMarkup: keyboard(),
		})
	}
	if allow {
		s.updatePenaltyCards(final, id, fmt.Sprintf("✅ %s 的申诉已通过，处罚已解除。", c.Name))
	} else {
		s.updatePenaltyCards(final, id, fmt.Sprintf("%s\n\n❌ 申诉已被管理员拒绝。", penaltyNotice(c)))
	}
	return result, nil
}

func (s *Service) markExternalChange(ctx context.Context, change *telego.ChatMemberUpdated) error {
	user := change.NewChatMember.MemberUser().ID
	defer s.lock(change.Chat.ID, user)()
	switch change.NewChatMember.MemberStatus() {
	case telego.MemberStatusRestricted, telego.MemberStatusBanned:
		if err := s.Store.Supersede(ctx, change.Chat.ID, user, change.Date); err != nil {
			return err
		}
		v, err := s.Store.Active(ctx, change.Chat.ID, user)
		if err == nil && (v.State == "pending" || v.State == "applying") && v.Joined <= change.Date {
			return s.Store.FinishVerification(ctx, v.ID, "cancelled")
		}
		if err != nil && !errors.Is(err, sql.ErrNoRows) {
			return err
		}
	}
	if change.OldChatMember.MemberIsMember() && !change.NewChatMember.MemberIsMember() {
		v, err := s.Store.Active(ctx, change.Chat.ID, user)
		if errors.Is(err, sql.ErrNoRows) {
			return nil
		}
		if err != nil {
			return err
		}
		if v.State == "pending" && change.Date >= v.Joined {
			return s.Store.FinishVerification(ctx, v.ID, "cancelled")
		}
	}
	return nil
}

func deadline(window time.Duration) int64 {
	// Telegram timestamps are whole seconds. Round up so the full window elapses.
	return time.Now().Add(window).Unix() + 1
}

func (s *Service) RunJobs(ctx context.Context) {
	var wg sync.WaitGroup
	wg.Add(2)
	go func() {
		defer wg.Done()
		ticker := time.NewTicker(time.Second)
		defer ticker.Stop()
		for {
			select {
			case <-ctx.Done():
				return
			case <-ticker.C:
				s.tickVerify(ctx)
			}
		}
	}()
	go func() {
		defer wg.Done()
		ticker := time.NewTicker(time.Second)
		defer ticker.Stop()
		var lastNight int64
		for {
			select {
			case <-ctx.Done():
				return
			case <-ticker.C:
				now := time.Now().Unix()
				s.tickAux(ctx, now)
				if now-lastNight >= 30 {
					lastNight = now
					s.nightJobs(ctx, now)
				}
			}
		}
	}()
	wg.Wait()
}

func (s *Service) tickVerify(ctx context.Context) {
	now := time.Now().Unix()
	due, err := s.Store.Due(ctx, now)
	if err != nil {
		s.Log.Warn("verification queue lookup failed", "error_type", fmt.Sprintf("%T", err))
		return
	}
	for _, v := range due {
		call, cancel := context.WithTimeout(ctx, 7*time.Second)
		if err := s.timeout(call, v.ID); err != nil {
			s.Log.Warn("verification timeout pending", "group", v.Group, "session", v.ID, "telegram_code", code(err))
		}
		cancel()
	}
}

func (s *Service) tickAux(ctx context.Context, now int64) {
	s.entryJobs(ctx, now)
	s.sanctionJobs(ctx, now)
	notices, err := s.Store.Notices(ctx, now)
	if err != nil {
		s.Log.Warn("notification queue lookup failed", "error_type", fmt.Sprintf("%T", err))
	}
	for _, n := range notices {
		call, cancel := context.WithTimeout(ctx, 7*time.Second)
		s.deliver(call, n)
		cancel()
	}
	s.cleanupTimed(ctx, now)
}

func (s *Service) deliver(ctx context.Context, n storage.Notice) {
	claimed, err := s.Store.ClaimNotice(ctx, n, time.Now().Unix())
	if err != nil || !claimed {
		return
	}
	allowed, err := s.noticeRecipient(ctx, n)
	if err != nil || !allowed {
		next := int64(0)
		if err != nil {
			next = time.Now().Unix() + 30
		}
		final, cancel := context.WithTimeout(context.WithoutCancel(ctx), 3*time.Second)
		defer cancel()
		if err := s.Store.FinishNotice(final, n, next, 0); err != nil {
			s.Log.Warn("notice routing result not saved", "case", n.Case)
		}
		return
	}
	msg := &telego.SendMessageParams{ChatID: chat(n.Chat), Text: n.Text}
	switch n.Event {
	case "report":
		msg.ReplyMarkup = keyboard(
			telego.InlineKeyboardButton{Text: "删消息", CallbackData: fmt.Sprintf("rr:%d:delete", n.Case)},
			telego.InlineKeyboardButton{Text: "禁言 1h", CallbackData: fmt.Sprintf("rr:%d:mute", n.Case)},
			telego.InlineKeyboardButton{Text: "封禁", CallbackData: fmt.Sprintf("rr:%d:ban", n.Case)},
			telego.InlineKeyboardButton{Text: "忽略", CallbackData: fmt.Sprintf("rr:%d:dismiss", n.Case)})
	case "penalty":
		msg.ReplyMarkup = keyboard(telego.InlineKeyboardButton{Text: "🛡️ 申诉", URL: fmt.Sprintf("https://t.me/%s?start=appeal_%d", s.Username, n.Case)})
	case "appeal":
		msg.ReplyMarkup = keyboard(telego.InlineKeyboardButton{Text: "✅ 同意解禁", CallbackData: fmt.Sprintf("ry:%d", n.Case)},
			telego.InlineKeyboardButton{Text: "❌ 拒绝申诉", CallbackData: fmt.Sprintf("rn:%d", n.Case)})
	}
	sent, sendErr := s.API.SendMessage(ctx, msg)
	next := time.Now().Add(time.Duration(2<<min(n.Tries, 6)) * time.Second).Unix()
	var apiErr *telegoapi.Error
	if errors.As(sendErr, &apiErr) && apiErr.Parameters != nil && apiErr.Parameters.RetryAfter > 0 {
		next = max(next, time.Now().Unix()+int64(apiErr.Parameters.RetryAfter))
	}
	if code(sendErr) == 403 {
		next = 0
	}
	messageID := 0
	if sendErr == nil && sent != nil {
		messageID = sent.MessageID
	}
	if messageID == 0 {
		s.Log.Warn("notice not delivered", "case", n.Case, "event", n.Event, "chat", n.Chat, "telegram_code", code(sendErr))
	}
	final, cancel := context.WithTimeout(context.WithoutCancel(ctx), 3*time.Second)
	defer cancel()
	if err := s.Store.FinishNotice(final, n, next, messageID); err != nil {
		s.Log.Warn("notice result not saved", "case", n.Case, "event", n.Event)
	}
}

func (s *Service) noticeRecipient(ctx context.Context, n storage.Notice) (bool, error) {
	var group int64
	switch n.Event {
	case "appeal":
		c, err := s.Store.Case(ctx, n.Case)
		if err != nil || c.State != "appealed" {
			return false, err
		}
		group = c.Group
	case "report":
		r, err := s.Store.Report(ctx, n.Case)
		if err != nil || r.State != "pending" {
			return false, err
		}
		group = r.Group
	default:
		return true, nil
	}
	if n.Chat < 0 {
		channel, err := s.Store.LogChannel(ctx, group)
		return channel == n.Chat, err
	}
	member, err := s.member(ctx, group, n.Chat)
	if err != nil {
		return false, err
	}
	return canDecide(member) || n.Event == "report" && permitted(member, "/files"), nil
}

func (s *Service) sendText(ctx context.Context, id int64, text string) error {
	_, err := s.API.SendMessage(ctx, &telego.SendMessageParams{ChatID: chat(id), Text: text})
	return err
}

func (s *Service) member(ctx context.Context, group, user int64) (telego.ChatMember, error) {
	result, err := s.API.GetChatMember(ctx, &telego.GetChatMemberParams{ChatID: chat(group), UserID: user})
	if err == nil && result == nil {
		err = errors.New("Telegram did not return a membership status")
	}
	return result, err
}

func (s *Service) mute(ctx context.Context, group, user, until int64, allowed bool) error {
	return s.API.RestrictChatMember(ctx, &telego.RestrictChatMemberParams{
		ChatID: chat(group), UserID: user, UntilDate: until, UseIndependentChatPermissions: true,
		Permissions: sendPermissions(allowed),
	})
}

func sendPermissions(allowed bool) telego.ChatPermissions {
	return telego.ChatPermissions{
		CanSendMessages: &allowed, CanSendAudios: &allowed, CanSendDocuments: &allowed, CanSendPhotos: &allowed,
		CanSendVideos: &allowed, CanSendVideoNotes: &allowed, CanSendVoiceNotes: &allowed, CanSendPolls: &allowed,
		CanSendOtherMessages: &allowed, CanAddWebPagePreviews: &allowed, CanChangeInfo: &allowed, CanInviteUsers: &allowed,
		CanPinMessages: &allowed, CanManageTopics: &allowed, CanReactToMessages: &allowed, CanEditTag: &allowed,
	}
}

func canDecide(m telego.ChatMember) bool {
	switch x := m.(type) {
	case *telego.ChatMemberOwner:
		return true
	case *telego.ChatMemberAdministrator:
		return x.CanRestrictMembers
	default:
		return false
	}
}

func owns(c storage.Case, member telego.ChatMember) bool {
	switch m := member.(type) {
	case *telego.ChatMemberRestricted:
		return c.Kind == "mute" && m.IsMember && m.UntilDate == c.Until
	case *telego.ChatMemberBanned:
		return c.Kind == "ban" && m.UntilDate == c.Until
	default:
		return false
	}
}

func keyboard(buttons ...telego.InlineKeyboardButton) *telego.InlineKeyboardMarkup {
	rows := [][]telego.InlineKeyboardButton{}
	if len(buttons) > 0 {
		rows = append(rows, buttons)
	}
	return &telego.InlineKeyboardMarkup{InlineKeyboard: rows}
}

func code(err error) int {
	var e *telegoapi.Error
	if errors.As(err, &e) {
		return e.ErrorCode
	}
	return 0
}
