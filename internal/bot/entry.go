package bot

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"math/rand/v2"
	"net/http"
	"net/url"
	"regexp"
	"strconv"
	"strings"
	"time"

	"github.com/kurumiZafkiel12/RezeGuardBot/internal/storage"
	"github.com/mymmrac/telego"
	"github.com/mymmrac/telego/telegoapi"
)

type CAS struct {
	Client   *http.Client
	URL, Key string
}

func (c CAS) check(ctx context.Context, user int64) (bool, error) {
	if c.Client == nil || c.URL == "" {
		return false, errors.New("CAS unavailable")
	}
	u, err := url.Parse(c.URL)
	if err != nil {
		return false, err
	}
	args := u.Query()
	args.Set("user_id", strconv.FormatInt(user, 10))
	u.RawQuery = args.Encode()
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, u.String(), nil)
	if err != nil {
		return false, err
	}
	if c.Key != "" {
		req.Header.Set("Authorization", "Bearer "+c.Key)
	}
	res, err := c.Client.Do(req)
	if err != nil {
		return false, err
	}
	defer res.Body.Close()
	var body struct {
		OK        *bool
		Result    map[string]json.RawMessage
		ErrorCode int `json:"error_code"`
	}
	if err := json.NewDecoder(io.LimitReader(res.Body, 1<<16)).Decode(&body); err != nil {
		return false, err
	}
	if body.OK == nil {
		return false, errors.New("CAS omitted result status")
	}
	if res.StatusCode == 200 && *body.OK && body.Result != nil {
		return true, nil
	}
	if !*body.OK && (res.StatusCode == 200 && (body.ErrorCode == 0 || body.ErrorCode == 404) ||
		res.StatusCode == 404 && (body.ErrorCode == 0 || body.ErrorCode == 404)) {
		return false, nil
	}
	return false, errors.New("CAS screening not confirmed")
}
func nicknameBlocked(raw, first, last string) bool {
	for _, line := range strings.Split(raw, "\n") {
		if !strings.Contains(line, "&&intoGroupBan=") {
			continue
		}
		_, rule, ok := strings.Cut(strings.TrimSpace(line), " | ")
		if !ok {
			continue
		}
		source, _, ok := strings.Cut(rule, "===")
		if !ok || source == "" || len(source) > 2048 {
			continue
		}
		pattern, err := regexp.Compile(source)
		if err != nil {
			continue
		}
		if pattern.MatchString(first) || pattern.MatchString(last) || pattern.MatchString(first+last) {
			return true
		}
	}
	return false
}
func (s *Service) queueEntry(ctx context.Context, u telego.Update) error {
	e := u.ChatJoinRequest
	g := e.Chat.ID
	if (e.Chat.Type != telego.ChatTypeSupergroup && e.Chat.Type != telego.ChatTypeGroup) || !s.Config.AllowsGroup(strconv.FormatInt(g, 10)) || e.From.IsBot {
		return nil
	}
	policy, err := s.Store.Community(ctx, g)
	if err != nil || !policy.Entry {
		return err
	}
	defer s.lock(g, e.From.ID)()
	return s.Store.EnqueueEntry(ctx, u.UpdateID, storage.Entry{
		Group: g, User: e.From.ID, DM: e.UserChatID, Requested: e.Date, Expires: e.Date + 240,
		A: 2 + rand.IntN(7), B: 2 + rand.IntN(7), First: e.From.FirstName, Last: e.From.LastName,
	})
}
func (s *Service) entryJobs(ctx context.Context, now int64) {
	entries, err := s.Store.DueEntries(ctx, now)
	if err != nil {
		s.Log.Warn("join request queue lookup failed")
	}
	for _, e := range entries {
		call, cancel := context.WithTimeout(ctx, 6*time.Second)
		if err := s.advanceEntry(call, e, now); err != nil {
			s.Log.Warn("join request decision pending", "id", e.ID)
		}
		cancel()
	}
	alerts, err := s.Store.DueAlerts(ctx, now)
	if err != nil {
		s.Log.Warn("administrator alert queue lookup failed")
	}
	for _, a := range alerts {
		call, cancel := context.WithTimeout(ctx, 6*time.Second)
		s.deliverRemovalAlert(call, a, now)
		cancel()
	}
}
func (s *Service) advanceEntry(ctx context.Context, e storage.Entry, now int64) error {
	defer s.lock(e.Group, e.User)()
	e, err := s.Store.Entry(ctx, e.ID)
	if err != nil || e.State == "done" {
		return err
	}
	latest, err := s.Store.LatestEntry(ctx, e)
	if err != nil {
		return err
	}
	config, err := s.Store.Community(ctx, e.Group)
	if err != nil {
		return err
	}
	if latest != e.ID || !config.Entry || !s.Config.AllowsGroup(strconv.FormatInt(e.Group, 10)) {
		return s.Store.SetEntry(ctx, e, "done", 0, e.Prompt)
	}
	switch e.State {
	case "verified", "denied":
		if e.State == "verified" && now < e.Expires {
			err = s.API.ApproveChatJoinRequest(ctx, &telego.ApproveChatJoinRequestParams{ChatID: chat(e.Group), UserID: e.User})
		} else {
			err = s.API.DeclineChatJoinRequest(ctx, &telego.DeclineChatJoinRequestParams{ChatID: chat(e.Group), UserID: e.User})
		}
		if err != nil {
			var apiErr *telegoapi.Error
			if !errors.As(err, &apiErr) || apiErr.ErrorCode != 400 || !strings.Contains(strings.ToUpper(apiErr.Description), "HIDE_REQUESTER_MISSING") {
				return s.Store.SetEntry(ctx, e, e.State, now+15, e.Prompt)
			}
		}
		if err := s.Store.SetEntry(ctx, e, "done", 0, e.Prompt); err != nil {
			return err
		}
		return s.Store.AuditAction(ctx, e.Group, e.User, "GO_ENTRY_"+e.State, "门外申请处理已结束")
	case "screen", "prompt":
		if now >= e.Expires || e.DM <= 0 {
			return s.Store.SetEntry(ctx, e, "denied", now, e.Prompt)
		}
		if e.State == "prompt" {
			return nil
		}
	}
	blocked, raw, err := s.Store.ScreenEntry(ctx, e.Group, e.User)
	if err != nil {
		return s.Store.SetEntry(ctx, e, "screen", now+10, 0)
	}
	if blocked || nicknameBlocked(raw, e.First, e.Last) {
		return s.Store.SetEntry(ctx, e, "denied", now, 0)
	}
	banned, err := s.CAS.check(ctx, e.User)
	if err != nil {
		return s.Store.SetEntry(ctx, e, "screen", min(now+15, e.Expires), 0)
	}
	if banned {
		return s.Store.SetEntry(ctx, e, "denied", now, 0)
	}
	values := []int{e.A + e.B - 2, e.A + e.B, e.A + e.B + 3}
	rand.Shuffle(len(values), func(i, j int) { values[i], values[j] = values[j], values[i] })
	var buttons []telego.InlineKeyboardButton
	for _, v := range values {
		buttons = append(buttons, telego.InlineKeyboardButton{Text: strconv.Itoa(v), CallbackData: fmt.Sprintf("re:%d:%d", e.ID, v)})
	}
	sent, err := s.API.SendMessage(ctx, &telego.SendMessageParams{ChatID: chat(e.DM),
		Text: fmt.Sprintf("入群验证 · 群 %d\n请选择 %d + %d 的结果。", e.Group, e.A, e.B), ReplyMarkup: keyboard(buttons...)})
	if err != nil || sent == nil || sent.MessageID == 0 {
		if code(err) == 403 {
			return s.Store.SetEntry(ctx, e, "denied", now, 0)
		}
		return s.Store.SetEntry(ctx, e, "screen", min(now+10, e.Expires), 0)
	}
	return s.Store.SetEntry(ctx, e, "prompt", e.Expires, sent.MessageID)
}
func (s *Service) entryAnswer(ctx context.Context, q *telego.CallbackQuery, id int64, raw string) (string, error) {
	e, err := s.Store.Entry(ctx, id)
	if errors.Is(err, sql.ErrNoRows) {
		return "验证已失效。", nil
	}
	if err != nil {
		return "", err
	}
	defer s.lock(e.Group, e.User)()
	e, err = s.Store.Entry(ctx, id)
	if err != nil {
		return "", err
	}
	if e.State != "prompt" || e.User != q.From.ID || e.DM != q.Message.GetChat().ID || e.Prompt != q.Message.GetMessageID() ||
		e.Expires <= time.Now().Unix() {
		return "验证已失效或不属于你。", nil
	}
	latest, err := s.Store.LatestEntry(ctx, e)
	if err != nil {
		return "", err
	}
	if latest != id {
		return "验证已换新。", nil
	}
	if raw != strconv.Itoa(e.A+e.B) {
		return "答案有误。", nil
	}
	return "验证通过，正在处理申请。", s.Store.SetEntry(ctx, e, "verified", time.Now().Unix(), e.Prompt)
}
func (s *Service) observeRemoval(ctx context.Context, e *telego.ChatMemberUpdated) error {
	who := e.NewChatMember.MemberUser()
	now := time.Now().Unix()
	status := e.NewChatMember.MemberStatus()
	if e.From.IsBot || e.From.ID == who.ID || who.ID <= 0 || e.Date <= now-60 || e.Date > now+5 ||
		(status != telego.MemberStatusBanned && (status != telego.MemberStatusLeft || !e.OldChatMember.MemberIsMember())) {
		return nil
	}
	return s.Store.RecordRemoval(ctx, e.Chat.ID, e.From.ID, who.ID, e.Date, now)
}
func (s *Service) deliverRemovalAlert(ctx context.Context, a storage.RemovalAlert, now int64) {
	admins, err := s.API.GetChatAdministrators(ctx, &telego.GetChatAdministratorsParams{ChatID: chat(a.Group)})
	next := now + 60
	if err == nil {
		for _, who := range admins {
			if who.MemberStatus() != telego.MemberStatusCreator {
				continue
			}
			err = s.sendText(ctx, who.MemberUser().ID, fmt.Sprintf("⚠️ 管理员异常批量处置\n群 %d\n管理员 %d 在 60 秒内封禁或踢出 %d 名成员。", a.Group, a.Actor, a.Count))
			if err == nil || code(err) == 403 {
				next = 0
			}
			break
		}
	}
	if err := s.Store.FinishAlert(ctx, a, next); err != nil {
		s.Log.Warn("administrator alert state update failed")
	}
}
