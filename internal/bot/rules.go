package bot

import (
	"context"
	"crypto/sha256"
	"fmt"
	"regexp"
	"strconv"
	"strings"
	"unicode"
	"unicode/utf8"

	"github.com/kurumiZafkiel12/RezeGuardBot/internal/storage"
	"github.com/mymmrac/telego"
	"golang.org/x/text/unicode/norm"
)

var localAccount = regexp.MustCompile("(?i)@[a-z0-9_]{4,32}")
var bareDomain = regexp.MustCompile("(?i)([a-z0-9](?:[a-z0-9-]*[a-z0-9])?[.])+[a-z]{2,63}")
var traditional = strings.NewReplacer("廣", "广", "賭", "赌", "賺", "赚", "錢", "钱", "聯", "联", "繫", "系", "資", "资", "訊", "讯", "電", "电", "話", "话", "務", "务", "發", "发", "號", "号", "群組", "群组", "備", "备", "辦", "办", "開", "开", "戶", "户")

func normalizeRules(body string) string {
	body = traditional.Replace(strings.ToLower(norm.NFKC.String(body)))
	body = strings.Map(func(r rune) rune {
		if unicode.Is(unicode.Cf, r) {
			return -1
		}
		return r
	}, body)
	return strings.Join(strings.Fields(body), " ")
}
func compactRule(body string) string {
	return strings.Map(func(r rune) rune {
		if unicode.IsSpace(r) || unicode.IsPunct(r) || unicode.IsSymbol(r) {
			return -1
		}
		return r
	}, body)
}
func scopeName(host, rule string) bool { return host == rule || strings.HasSuffix(host, "."+rule) }
func firstRule(rules []storage.TextRule, body string, links []string) (storage.TextRule, bool, bool) {
	text := normalizeRules(body)
	domains := bareDomain.FindAllString(text, 64)
	accounts := localAccount.FindAllString(text, 64)
	for _, raw := range links {
		u := contentURL(raw)
		if u == nil {
			continue
		}
		host := strings.ToLower(u.Hostname())
		domains = append(domains, host)
		if host == "t.me" || host == "telegram.me" {
			name := "@" + strings.TrimPrefix(strings.ToLower(u.Path), "/")
			if localAccount.FindString(name) == name {
				accounts = append(accounts, name)
			}
		}
	}
	allowed := func(value, kind string) bool {
		for _, r := range rules {
			if kind == "domain" && r.Kind == "allowdomain" && scopeName(value, r.Value) || kind == "account" && r.Kind == "allowaccount" && value == r.Value {
				return true
			}
		}
		return false
	}
	var unapproved bool
	for _, value := range domains {
		if !allowed(value, "domain") {
			unapproved = true
		}
	}
	for _, value := range accounts {
		if !allowed(value, "account") {
			unapproved = true
		}
	}
	for _, r := range rules {
		value := normalizeRules(r.Value)
		switch r.Kind {
		case "phrase":
			compact := compactRule(value)
			if value != "" && (strings.Contains(text, value) || utf8.RuneCountInString(compact) >= 3 && strings.Contains(compactRule(text), compact)) {
				return r, true, unapproved
			}
		case "domain":
			for _, h := range domains {
				if scopeName(h, value) && !allowed(h, "domain") {
					return r, true, unapproved
				}
			}
		case "account":
			for _, a := range accounts {
				if a == value && !allowed(a, "account") {
					return r, true, unapproved
				}
			}
		}
	}
	return storage.TextRule{}, false, unapproved
}
func (s *Service) localRules(ctx context.Context, msg *telego.Message, body string, edited bool) (bool, error) {
	policy, err := s.Store.TextRules(ctx, msg.Chat.ID)
	if err != nil || (!policy.Duplicates && len(policy.Rules) == 0) {
		return false, err
	}
	rule, matched, unapproved := firstRule(policy.Rules, body, messageLinks(msg, body))
	duplicate := !edited && policy.Duplicates && !matched && unapproved && utf8.RuneCountInString(body) >= 20
	if !matched && !duplicate {
		return false, nil
	}
	who, err := s.member(ctx, msg.Chat.ID, msg.From.ID)
	if err != nil || who.MemberStatus() != telego.MemberStatusMember {
		return false, err
	}
	reason := fmt.Sprintf("文字规则 #%d · %s", rule.ID, rule.Kind)
	if duplicate {
		hash := sha256.Sum256([]byte(normalizeRules(body)))
		hits, err := s.Sessions.Matrix(ctx, fmt.Sprintf("reze:go:rules:{%d}:%x", msg.Chat.ID, hash), msg.From.ID, msg.MessageID)
		if err != nil || len(hits) == 0 {
			return false, err
		}
		reason = "文字规则 · 重复引流"
	}
	if policy.Observe {
		return false, s.Store.AuditAction(ctx, msg.Chat.ID, msg.From.ID, "GO_RULE_OBSERVED", reason)
	}
	return true, s.deleteFor(ctx, msg, "GO_RULE_DELETE", reason)
}
func (s *Service) ruleCommand(ctx context.Context, msg *telego.Message, args []string) error {
	out := func(t string) error { return s.sendText(ctx, msg.Chat.ID, t) }
	var rule storage.TextRule
	if len(args) == 0 {
		rules, err := s.Store.TextRules(ctx, msg.Chat.ID)
		if err != nil {
			return err
		}
		lines := []string{"群文字规则"}
		for _, r := range rules.Rules {
			lines = append(lines, fmt.Sprintf("#%d · %s · %s", r.ID, r.Kind, r.Value))
		}
		return out(strings.Join(lines, "\n"))
	}
	switch args[0] {
	case "add":
		if len(args) < 3 {
			return out("用法：/rule add <类型> <内容>")
		}
		rule.Kind = args[1]
		rule.Value = normalizeRules(strings.Join(args[2:], " "))
		length := utf8.RuneCountInString(rule.Value)
		valid := length >= 2 && length <= 100
		switch rule.Kind {
		case "phrase":
		case "domain", "allowdomain":
			valid = valid && domainName.MatchString(rule.Value)
		case "account", "allowaccount":
			valid = valid && localAccount.FindString(rule.Value) == rule.Value
		default:
			valid = false
		}
		if !valid {
			return out("规则内容无效。")
		}
	case "del":
		if len(args) != 2 {
			return out("用法：/rule del <编号>")
		}
		id, err := strconv.ParseInt(args[1], 10, 64)
		if err != nil || id <= 0 {
			return out("编号无效。")
		}
		rule.ID = id
	case "mode", "duplicates":
		if len(args) != 2 || args[0] == "mode" && args[1] != "observe" && args[1] != "enforce" ||
			args[0] == "duplicates" && args[1] != "on" && args[1] != "off" {
			return out("参数无效。")
		}
		rule.Value = args[1]
	default:
		return out("可用操作：add、del、mode、duplicates。")
	}
	if err := s.Store.SetTextRule(ctx, msg.Chat.ID, rule, args[0]); err != nil {
		return err
	}
	if err := s.Store.AuditAction(ctx, msg.Chat.ID, msg.From.ID, "GO_SETTINGS", "文字规则 "+args[0]); err != nil {
		return err
	}
	return out("文字规则已更新。")
}
