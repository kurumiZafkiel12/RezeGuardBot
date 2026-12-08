package bot

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"regexp"
	"strconv"
	"strings"
	"time"
	"unicode/utf8"

	"github.com/kurumiZafkiel12/RezeGuardBot/internal/storage"
	"github.com/mymmrac/telego"
	"github.com/mymmrac/telego/telegoapi"
)

var resourceTag = regexp.MustCompile("^[\\p{L}\\p{N}_-]{1,24}$")

func resourceTTL(raw string, zero bool) (int, bool) {
	n, err := strconv.Atoi(raw)
	return n, err == nil && (zero && n == 0 || n >= 5 && n <= 3600)
}
func (s *Service) communityMessage(ctx context.Context, msg *telego.Message) (bool, error) {
	in := strings.TrimSpace(msg.Text)
	fields := strings.Fields(in)
	if len(fields) == 0 {
		return false, nil
	}
	cmd, recipient, _ := strings.Cut(strings.ToLower(fields[0]), "@")
	if recipient != "" && !strings.EqualFold(recipient, s.Username) {
		return false, nil
	}
	var tag string
	if len(fields) == 1 && strings.HasPrefix(in, "#") {
		tag = strings.ToLower(strings.TrimPrefix(in, "#"))
	}
	if resourceTag.MatchString(tag) {
		return s.sendResource(ctx, msg.Chat.ID, tag, false)
	}
	group, user := msg.Chat.ID, msg.From.ID
	reply := func(text string) (bool, error) { return true, s.sendText(ctx, group, text) }
	args := strings.TrimSpace(strings.TrimPrefix(in, fields[0]))
	switch cmd {
	case "/rules":
		if args == "" {
			return true, s.sendRules(ctx, group, group)
		}
	case "/notes":
		if args == "" {
			tags, err := s.Store.Resources(ctx, group)
			if err != nil {
				return true, err
			}
			if len(tags) == 0 {
				return reply("暂无群资料。")
			}
			return reply("#" + strings.Join(tags, "  #"))
		}
		if len(fields) == 2 && fields[1] != "set" && fields[1] != "del" {
			return s.sendResource(ctx, group, strings.ToLower(strings.TrimPrefix(fields[1], "#")), true)
		}
	case "/community", "/zombies":
	default:
		return false, nil
	}
	current, err := s.member(ctx, group, user)
	if err != nil {
		return true, err
	}
	if !isGroupAdmin(current) {
		return false, nil
	}
	allow := permitted(current, "/files")
	permHint := "⚠️ 你当前缺少本群「删除消息」管理员权限。"
	if cmd == "/community" && strings.HasPrefix(args, "entry ") {
		a, ok := current.(*telego.ChatMemberAdministrator)
		allow = current.MemberStatus() == telego.MemberStatusCreator || ok && a.CanInviteUsers
		permHint = "⚠️ 你当前缺少本群「邀请用户」管理员权限。"
	}
	if !allow {
		return true, s.sendTimed(ctx, &telego.SendMessageParams{
			ChatID: chat(group),
			Text:   permHint,
		}, 15, false)
	}
	switch cmd {
	case "/zombies":
		return true, s.scanZombies(ctx, group, user)
	case "/rules":
		var value any
		if args != "off" {
			text := strings.TrimSpace(strings.TrimPrefix(args, "set "))
			if text == args || text == "" || utf8.RuneCountInString(text) > 3000 {
				return reply("用法：/rules set 群规文字，或 /rules off")
			}
			value = text
		}
		err = s.Store.SetCommunity(ctx, group, "rules", value, 0)
	case "/community":
		parts := strings.SplitN(args, " ", 3)
		if len(parts) < 2 {
			return reply("用法：/community entry|bio on|off，或 /community welcome 秒数 文字")
		}
		switch parts[0] {
		case "entry", "bio":
			if len(parts) != 2 || parts[1] != "on" && parts[1] != "off" {
				return reply("请用 on 或 off。")
			}
			if parts[0] == "bio" && parts[1] == "on" && !canDecide(current) {
				return reply("开启 Bio 自动封禁需要「限制成员」权限。")
			}
			err = s.Store.SetCommunity(ctx, group, parts[0], parts[1] == "on", 0)
		case "welcome":
			if len(parts) == 2 && parts[1] == "off" {
				err = s.Store.SetCommunity(ctx, group, "welcome", nil, 60)
			} else if len(parts) == 3 {
				ttl, ok := resourceTTL(parts[1], false)
				if !ok || utf8.RuneCountInString(parts[2]) > 1000 {
					return reply("欢迎语时长为 5–3600 秒，正文最多 1000 字。")
				}
				err = s.Store.SetCommunity(ctx, group, "welcome", parts[2], ttl)
			} else {
				return reply("用法：/community welcome 秒数 文字")
			}
		default:
			return reply("未知的群社区设置。")
		}
	case "/notes":
		parts := strings.SplitN(args, " ", 5)
		if len(parts) < 2 || !resourceTag.MatchString(strings.ToLower(strings.TrimPrefix(parts[1], "#"))) {
			return reply("请指定有效标签。")
		}
		tag := strings.ToLower(strings.TrimPrefix(parts[1], "#"))
		if parts[0] == "del" && len(parts) == 2 {
			err = s.Store.SetResource(ctx, group, tag, nil)
		} else if parts[0] == "set" && len(parts) == 5 {
			ttl, ok := resourceTTL(parts[2], true)
			if !ok || utf8.RuneCountInString(parts[4]) > 2000 {
				return reply("时长须为 0 或 5–3600 秒，正文最多 2000 字。")
			}
			link := parts[3]
			if link == "-" {
				link = ""
			} else if u := contentURL(link); u == nil || len(link) > 1000 || !strings.Contains(link, "://") {
				return reply("资料链接须为 HTTP(S) URL。")
			}
			err = s.Store.SetResource(ctx, group, tag, &storage.Resource{Body: parts[4], URL: link, TTL: ttl})
		} else {
			return reply("用法：/notes set 标签 秒数 链接或- 文字，或 /notes del 标签")
		}
	}
	if err != nil {
		return true, err
	}
	if err := s.Store.AuditAction(ctx, group, user, "GO_SETTINGS", cmd+" 已更新"); err != nil {
		return true, err
	}
	return reply("已保存设置。")
}

func (s *Service) sendRules(ctx context.Context, group, dest int64) error {
	c, err := s.Store.Community(ctx, group)
	if err != nil {
		return err
	}
	if c.Rules == "" {
		return s.sendText(ctx, dest, "本群尚未设置群规。")
	}
	msg := &telego.SendMessageParams{ChatID: chat(dest), Text: "📋 群规\n\n" + c.Rules}
	if group == dest {
		msg.ReplyMarkup = keyboard(telego.InlineKeyboardButton{
			Text: "私聊查看群规", URL: fmt.Sprintf("https://t.me/%s?start=p2rules_%d", s.Username, group),
		})
	}
	_, err = s.API.SendMessage(ctx, msg)
	return err
}
func (s *Service) privateRules(ctx context.Context, user int64, payload string) error {
	group, err := strconv.ParseInt(strings.TrimSpace(payload), 10, 64)
	if err != nil || group >= 0 || !s.Config.AllowsGroup(strconv.FormatInt(group, 10)) {
		return s.sendText(ctx, user, "请使用有效的群规链接。")
	}
	current, err := s.member(ctx, group, user)
	if err != nil {
		return err
	}
	if !current.MemberIsMember() {
		return s.sendText(ctx, user, "群规仅向本群成员提供。")
	}
	return s.sendRules(ctx, group, user)
}
func (s *Service) sendResource(ctx context.Context, group int64, tag string, explicit bool) (bool, error) {
	r, err := s.Store.Resource(ctx, group, tag)
	if errors.Is(err, sql.ErrNoRows) {
		if explicit {
			return true, s.sendText(ctx, group, "找不到资料 #"+tag)
		}
		return false, nil
	}
	if err != nil {
		return true, err
	}
	msg := &telego.SendMessageParams{ChatID: chat(group), Text: "#" + tag + "\n\n" + r.Body}
	if r.URL != "" && contentURL(r.URL) != nil {
		msg.ReplyMarkup = keyboard(telego.InlineKeyboardButton{Text: "打开资料", URL: r.URL})
	}
	return true, s.sendTimed(ctx, msg, r.TTL, false)
}
func (s *Service) welcome(ctx context.Context, g int64, title string, u telego.User) error {
	if u.IsBot {
		return nil
	}
	c, err := s.Store.Community(ctx, g)
	if err != nil || c.Welcome == "" {
		return err
	}
	if c.TTL < 5 || c.TTL > 3600 {
		c.TTL = 60
	}
	unique, err := s.Sessions.Claim(ctx, fmt.Sprintf("reze:go:welcome:%d:%d", g, u.ID), time.Minute)
	if err != nil || !unique {
		return err
	}
	text := strings.NewReplacer("{user}", u.FirstName, "{group}", title).Replace(c.Welcome)
	return s.sendTimed(ctx, &telego.SendMessageParams{ChatID: chat(g), Text: text}, c.TTL, true)
}
func (s *Service) sendTimed(ctx context.Context, msg *telego.SendMessageParams, ttl int, welcome bool) error {
	sent, err := s.API.SendMessage(ctx, msg)
	if err != nil {
		return err
	}
	if sent == nil || sent.MessageID == 0 {
		return errors.New("message delivery unconfirmed")
	}
	if ttl > 0 {
		return s.Store.TrackTimed(ctx, sent.Chat.ID, sent.MessageID, time.Now().Unix()+int64(ttl), welcome)
	}
	return nil
}
func (s *Service) cleanupTimed(ctx context.Context, now int64) {
	due, err := s.Store.Timed(ctx, now)
	if err != nil {
		s.Log.Warn("timed message queue lookup failed")
		return
	}
	for _, t := range due {
		call, cancel := context.WithTimeout(ctx, 4*time.Second)
		err := s.API.DeleteMessage(call, &telego.DeleteMessageParams{ChatID: chat(t.Group), MessageID: t.Message})
		var apiErr *telegoapi.Error
		next := int64(0)
		if err != nil && (!errors.As(err, &apiErr) || !(apiErr.ErrorCode == 400 && strings.Contains(strings.ToLower(apiErr.Description), "message to delete not found"))) {
			next = now + 60
		}
		final, done := context.WithTimeout(context.WithoutCancel(call), 3*time.Second)
		if err := s.Store.FinishTimed(final, t, next); err != nil {
			s.Log.Warn("timed message state update failed", "chat", t.Group, "id", t.Message)
		}
		done()
		cancel()
	}
}
func (s *Service) scanZombies(ctx context.Context, group, actor int64) error {
	s.scanOnce.Do(func() { s.scanSlots = make(chan struct{}, 2) })
	ok, err := s.Sessions.Claim(ctx, fmt.Sprintf("reze:go:zombies:%d", group), 5*time.Minute)
	if err != nil {
		return err
	}
	if !ok {
		return s.sendText(ctx, group, "本群刚发起过扫描，请稍后重试。")
	}
	ids, err := s.Store.KnownMembers(ctx, group)
	if err != nil {
		return err
	}
	select {
	case s.scanSlots <- struct{}{}:
	default:
		return s.sendText(ctx, group, "扫描队列繁忙。")
	}
	go func() {
		defer func() { <-s.scanSlots }()
		scan, cancel := context.WithTimeout(context.Background(), 90*time.Second)
		defer cancel()
		var candidates []string
		checked := 0
		tick := time.NewTicker(160 * time.Millisecond)
		defer tick.Stop()
	scanLoop:
		for _, id := range ids {
			select {
			case <-scan.Done():
				break scanLoop
			case <-tick.C:
			}
			current, err := s.member(scan, group, id)
			if err != nil {
				continue
			}
			checked++
			u := current.MemberUser()
			name := strings.TrimSpace(u.FirstName + " " + u.LastName)
			if current.MemberStatus() == telego.MemberStatusMember && !u.IsBot && u.Username == "" &&
				(strings.EqualFold(name, "Deleted Account") || name == "已注销账号") {
				candidates = append(candidates, fmt.Sprintf("%d", id))
			}
		}
		send, cancel := context.WithTimeout(context.Background(), 6*time.Second)
		defer cancel()
		role, err := s.member(send, group, actor)
		if err != nil || !permitted(role, "/files") {
			return
		}
		if len(candidates) > 60 {
			candidates = candidates[:60]
		}
		text := fmt.Sprintf("疑似注销账号 · 群 %d\n已核验 %d 名 Bot 已知成员。候选请手动复核。\n%s", group, checked, strings.Join(candidates, "\n"))
		if err := s.sendText(send, actor, text); err != nil {
			s.Log.Warn("zombie scan delivery failed", "group", group)
		}
	}()
	return s.sendText(ctx, group, "开始扫描，结果将发往你的私聊。")
}
