package bot

import (
	"context"
	"crypto/sha256"
	"fmt"
	"net"
	"net/url"
	"regexp"
	"slices"
	"strings"
	"time"
	"unicode"
	"unicode/utf16"

	"github.com/kurumiZafkiel12/RezeGuardBot/internal/storage"
	"github.com/mymmrac/telego"
	"golang.org/x/text/unicode/norm"
)

var rawLink = regexp.MustCompile("(?i)(?:https?://|(?:t[.]me|telegram[.]me)/)[^\\s<>]+")
var domainName = regexp.MustCompile("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:[.][a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+$")
var solicitation = regexp.MustCompile("(?i)(加群|进群|联系我|私聊我|加我|加微|点击领取|注册送|返利|佣金|博彩|跑分|约炮|whatsapp|contact me|join (our|my))")

func messageLinks(msg *telego.Message, body string) []string {
	entities := msg.Entities
	if msg.Text == "" {
		entities = msg.CaptionEntities
	}
	units := utf16.Encode([]rune(body))
	var links []string
	for _, e := range entities {
		switch e.Type {
		case "text_link":
			if e.URL != "" {
				links = append(links, e.URL)
			}
		case "url":
			if e.Offset >= 0 && e.Length > 0 && e.Offset <= len(units)-e.Length {
				links = append(links, string(utf16.Decode(units[e.Offset:e.Offset+e.Length])))
			}
		}
	}
	for _, v := range rawLink.FindAllString(body, 32) {
		links = append(links, strings.TrimRight(v, ".,;!?。，；！？)"))
	}
	slices.Sort(links)
	return slices.Compact(links)
}

func contentURL(raw string) *url.URL {
	if !strings.Contains(raw, "://") {
		raw = "https://" + raw
	}
	u, err := url.Parse(raw)
	if err != nil || u.User != nil || u.Hostname() == "" || (u.Scheme != "https" && u.Scheme != "http") {
		return nil
	}
	return u
}

func nonTargetScriptSpam(msg *telego.Message, body string, links []string) bool {
	cleaned := rawLink.ReplaceAllString(body, " ")
	cleaned = localAccount.ReplaceAllString(cleaned, " ")
	letters, target := 0, 0
	for _, r := range cleaned {
		if !unicode.IsLetter(r) {
			continue
		}
		letters++
		if unicode.In(r, unicode.Arabic, unicode.Cyrillic) {
			target++
		}
	}
	if letters < 24 || target*100 < letters*70 {
		return false
	}
	if len(links) > 0 || hasInlineURLButton(msg) || (msg != nil && msg.ForwardOrigin != nil) {
		return true
	}
	if letters >= 90 && (strings.Count(body, "\n") >= 4 || mentionHandleRe.MatchString(body)) {
		return true
	}
	return letters >= 160
}

var riskyRedirectDomains = []string{
	"bit.ly", "tinyurl.com", "t.cn", "dwz.cn", "url.cn", "suo.im", "reurl.cc",
	"is.gd", "cutt.ly", "rb.gy", "shorturl.at", "s.id", "ow.ly", "tiny.cc",
	"wa.me", "chat.whatsapp.com", "discord.gg", "line.me",
}

var riskySpamTLDs = []string{
	".tk", ".ml", ".ga", ".cf", ".gq", ".buzz", ".click", ".icu", ".cyou", ".monster",
}

func isRiskyLinkHost(host string) bool {
	if net.ParseIP(host) != nil {
		return true
	}
	for _, d := range riskyRedirectDomains {
		if host == d || strings.HasSuffix(host, "."+d) {
			return true
		}
	}
	for _, tld := range riskySpamTLDs {
		if strings.HasSuffix(host, tld) {
			return true
		}
	}
	return false
}

func (s *Service) blockedLinks(ctx context.Context, msg *telego.Message, links []string, domains string) (bool, error) {
	whitelist := strings.Split(domains, ",")
	var own *url.URL
	checked := false
	body := ""
	if msg != nil {
		body = msg.Text
		if body == "" {
			body = msg.Caption
		}
	}
	plainBody := rawLink.ReplaceAllString(body, " ")
	hasAdIntent := hasLinkAdIntent(plainBody)
	for _, raw := range links {
		u := contentURL(raw)
		if u == nil {
			return true, nil
		}
		host := strings.TrimSuffix(strings.ToLower(u.Hostname()), ".")
		allowed := false
		for _, domain := range whitelist {
			if domain != "" && (host == domain || strings.HasSuffix(host, "."+domain)) {
				allowed = true
				break
			}
		}
		if allowed {
			continue
		}
		switch host {
		case "t.me", "www.t.me", "telegram.me", "www.telegram.me", "telegram.dog", "www.telegram.dog":
			path := strings.ToLower(u.Path)
			if strings.HasPrefix(path, "/+") || strings.HasPrefix(path, "/joinchat/") {
				if !checked {
					c, err := s.API.GetChat(ctx, &telego.GetChatParams{ChatID: chat(msg.Chat.ID)})
					if err != nil {
						return false, err
					}
					if c != nil && c.InviteLink != "" {
						own = contentURL(c.InviteLink)
					}
					checked = true
				}
				if own == nil || own.Path != u.Path {
					return true, nil
				}
				continue
			}
			name := strings.ToLower(msg.Chat.Username)
			if name != "" && (path == "/"+name || strings.HasPrefix(path, "/"+name+"/")) {
				continue
			}
			return true, nil
		}
		if isRiskyLinkHost(host) || hasAdIntent {
			return true, nil
		}
	}
	return false, nil
}

func (s *Service) contentModeration(ctx context.Context, msg *telego.Message, body string, edited bool) (bool, error) {
	group, user := msg.Chat.ID, msg.From.ID
	policy, err := s.Store.ContentPolicy(ctx, group)
	if err != nil || (!policy.Links && !policy.Matrix && !policy.Scripts) {
		return false, err
	}
	current, err := s.member(ctx, group, user)
	if err != nil || current.MemberStatus() != telego.MemberStatusMember {
		return false, err
	}
	links := messageLinks(msg, body)
	normalized := strings.ToLower(strings.Join(strings.Fields(norm.NFKC.String(body)), " "))
	if policy.Matrix && !edited && len([]rune(normalized)) >= 8 && (len(links) > 0 || solicitation.MatchString(normalized)) {
		hash := sha256.Sum256([]byte(normalized + "\n" + strings.Join(links, "\n")))
		hits, err := s.Sessions.Matrix(ctx, fmt.Sprintf("reze:go:matrix:{%d}:%x", group, hash), user, msg.MessageID)
		if err != nil {
			return false, err
		}
		if len(hits) > 0 {
			err := s.matrixPenalties(ctx, msg, hits)
			if err != nil || !policy.MatrixRaid {
				return true, err
			}
			started, err := s.Store.MatrixRaid(ctx, group, time.Now().Unix())
			if err != nil || !started {
				return true, err
			}
			if err := s.Store.AuditAction(ctx, group, user, "GO_RAID_TRIGGERED", "跨账号重复广告"); err != nil {
				return true, err
			}
			return true, s.sendText(ctx, group, "检测到跨账号重复广告，接下来 30 分钟对新成员启用临时发言限制。")
		}
	}
	if policy.Links {
		blocked, err := s.blockedLinks(ctx, msg, links, policy.Domains)
		if err != nil {
			return false, err
		}
		if blocked {
			return true, s.deleteFor(ctx, msg, "GO_LINK_DELETE", "陌生外链或邀请")
		}
	}
	if policy.Scripts && nonTargetScriptSpam(msg, body, links) {
		return true, s.deleteFor(ctx, msg, "GO_SCRIPT_DELETE", "非目标语系刷屏")
	}
	return false, nil
}

func (s *Service) matrixPenalties(ctx context.Context, msg *telego.Message, hits []storage.MatrixHit) error {
	group := msg.Chat.ID
	members := map[int64][]int{}
	for _, hit := range hits {
		members[hit.User] = append(members[hit.User], hit.Message)
	}
	for user, ids := range members {
		if err := s.matrixMember(ctx, group, user, ids); err != nil {
			s.Log.Warn("matrix action pending", "group", group, "user", user)
		}
	}
	return nil
}

func (s *Service) raidJoin(ctx context.Context, group, joined int64, user telego.User) (bool, error) {
	until, err := s.Store.ActiveRaid(ctx, group)
	now := time.Now().Unix()
	if err != nil || until <= now+45 {
		return false, err
	}
	if trusted, err := s.Store.Trusted(ctx, group, user.ID); err != nil || trusted {
		return false, err
	}
	if dry, err := s.Store.DryRun(ctx, group); err != nil || dry {
		return false, err
	}
	current, err := s.member(ctx, group, user.ID)
	if err != nil || current.MemberStatus() != telego.MemberStatusMember {
		return true, err
	}
	c := storage.Case{Group: group, User: user.ID, Until: until, Created: now, Source: fmt.Sprintf("raid:%d:%d", user.ID, joined),
		Kind: "mute", Reason: "群内临时防轰炸保护", Name: user.FirstName}
	return true, s.applySanction(ctx, c)
}
func (s *Service) matrixMember(ctx context.Context, group, user int64, ids []int) error {
	defer s.lock(group, user)()
	if yes, err := s.Store.Trusted(ctx, group, user); err != nil || yes {
		return err
	}
	who, err := s.member(ctx, group, user)
	if err != nil || who.MemberStatus() != telego.MemberStatusMember {
		return err
	}
	now := time.Now().Unix()
	c := storage.Case{Group: group, User: user, Created: now, Until: now + 3600, Source: fmt.Sprintf("matrix:%d", ids[0]),
		Kind: "ban", Reason: "90 秒跨账号重复广告", Name: who.MemberUser().FirstName}
	if err := s.applySanction(ctx, c); err != nil {
		return err
	}
	return s.API.DeleteMessages(ctx, &telego.DeleteMessagesParams{ChatID: chat(group), MessageIDs: ids})
}

func (s *Service) configureContent(ctx context.Context, msg *telego.Message, admin telego.ChatMember, args []string) error {
	reply := func(t string) error { return s.sendText(ctx, msg.Chat.ID, t) }
	if len(args) < 2 {
		return reply("用法：/govern links|matrix|scripts on|off，或 /govern domains <域名列表|off>")
	}
	option := args[0]
	var value any
	switch option {
	case "links", "matrix", "matrixraid", "scripts":
		if args[1] != "on" && args[1] != "off" {
			return reply("请使用 on 或 off。")
		}
		if args[1] == "on" && (option == "matrix" || option == "matrixraid") && !canDecide(admin) {
			return reply("启用自动处罚需要「限制成员」权限。")
		}
		value = args[1] == "on"
	case "domains":
		domains := strings.FieldsFunc(strings.ToLower(strings.Join(args[1:], " ")), func(r rune) bool { return r == ',' || unicode.IsSpace(r) })
		if len(domains) == 1 && domains[0] == "off" {
			domains = nil
		}
		for _, name := range domains {
			if len(name) > 253 || !domainName.MatchString(name) {
				return reply("无效域名。")
			}
		}
		value = strings.Join(domains, ",")
		if len(value.(string)) > 2048 {
			return reply("域名名单过长。")
		}
	default:
		return reply("未知治理选项。")
	}
	if err := s.Store.SetContentOption(ctx, msg.Chat.ID, option, value); err != nil {
		return err
	}
	if err := s.Store.AuditAction(ctx, msg.Chat.ID, msg.From.ID, "GO_SETTINGS", "更新文字治理 "+option); err != nil {
		return err
	}
	return reply("已保存治理设置。")
}
