package bot

import (
	"context"
	"errors"
	"fmt"
	"math/rand/v2"
	"strconv"
	"strings"
	"time"

	"github.com/mymmrac/telego"
)

var verificationEmojis = []struct{ Icon, Name string }{
	{"🍎", "苹果"}, {"🐱", "小猫"}, {"🍉", "西瓜"}, {"🚗", "汽车"}, {"🐼", "熊猫"}, {"✈️", "飞机"},
}

func emojiButtons(data func(int) string) *telego.InlineKeyboardMarkup {
	order := rand.Perm(len(verificationEmojis))
	var rows [][]telego.InlineKeyboardButton
	for i := 0; i < len(order); i += 3 {
		var row []telego.InlineKeyboardButton
		for _, index := range order[i : i+3] {
			row = append(row, telego.InlineKeyboardButton{Text: verificationEmojis[index].Icon, CallbackData: data(index)})
		}
		rows = append(rows, row)
	}
	return &telego.InlineKeyboardMarkup{InlineKeyboard: rows}
}

func (s *Service) linkedChannel(ctx context.Context, group int64) (*telego.ChatFullInfo, error) {
	g, err := s.API.GetChat(ctx, &telego.GetChatParams{ChatID: chat(group)})
	if err != nil {
		return nil, err
	}
	if g == nil || g.LinkedChatID == 0 {
		return nil, errors.New("linked channel required")
	}
	c, err := s.API.GetChat(ctx, &telego.GetChatParams{ChatID: chat(g.LinkedChatID)})
	if err != nil {
		return nil, err
	}
	if c == nil || c.Type != telego.ChatTypeChannel || c.Username == "" {
		return nil, errors.New("linked public channel required")
	}
	return c, nil
}

type previewSession struct {
	expires time.Time
	message int
	nonce   string
	answer  int
	digits  string
	guess   string
}

func (s *Service) previewMenu(ctx context.Context, user int64) error {
	_, err := s.API.SendMessage(ctx, &telego.SendMessageParams{
		ChatID: chat(user), Text: "验证方式预览。请选择一种方式体验。",
		ReplyMarkup: &telego.InlineKeyboardMarkup{InlineKeyboard: [][]telego.InlineKeyboardButton{
			{{Text: "🧮 算术验证", CallbackData: "pv:compute"}, {Text: "😀 渐进表情", CallbackData: "pv:emoji"}},
			{{Text: "📢 关注频道", CallbackData: "pv:channel"}, {Text: "🛡 高防键盘", CallbackData: "pv:keypad"}},
			{{Text: "📩 私聊按钮", CallbackData: "pv:privateButton"}},
		}},
	})
	return err
}

func (s *Service) previewCallback(ctx context.Context, q *telego.CallbackQuery) error {
	if q.Message == nil || q.Message.GetChat().Type != telego.ChatTypePrivate || q.Message.GetChat().ID != q.From.ID {
		return nil
	}
	op := strings.TrimPrefix(q.Data, "pv:")
	answer := "请使用最新的预览题。"
	var err error
	switch op {
	case "menu":
		err = s.previewMenu(ctx, q.From.ID)
		answer = "已打开验证预览菜单。"
	case "compute", "emoji", "channel", "keypad", "privateButton":
		err = s.previewQuestion(ctx, q.From.ID, op)
		answer = "已打开预览。"
	default:
		nonce, value, ok := strings.Cut(op, ":")
		if ok {
			answer = s.previewAnswer(q.From.ID, q.Message.GetMessageID(), nonce, value)
		}
	}
	if err != nil {
		return err
	}
	return s.API.AnswerCallbackQuery(ctx, &telego.AnswerCallbackQueryParams{CallbackQueryID: q.ID, Text: answer, ShowAlert: true})
}

func (s *Service) previewQuestion(ctx context.Context, user int64, mode string) error {
	now := time.Now()
	p := previewSession{expires: now.Add(ordinaryWindow), nonce: strconv.FormatUint(rand.Uint64(), 36)}
	rows := [][]telego.InlineKeyboardButton{}
	button := func(label, value string) telego.InlineKeyboardButton {
		return telego.InlineKeyboardButton{Text: label, CallbackData: "pv:" + p.nonce + ":" + value}
	}
	var prompt string
	switch mode {
	case "compute":
		a, b := 2+rand.IntN(12), 2+rand.IntN(12)
		p.answer = a + b
		choices := []int{p.answer, p.answer - 1, p.answer + 2, p.answer + 3}
		rand.Shuffle(len(choices), func(i, j int) { choices[i], choices[j] = choices[j], choices[i] })
		row := []telego.InlineKeyboardButton{}
		for _, v := range choices {
			value := strconv.Itoa(v)
			row = append(row, button(value, value))
		}
		rows = append(rows, row)
		prompt = fmt.Sprintf("预览 · 算术验证\n%d + %d = ?", a, b)
	case "emoji":
		p.answer = rand.IntN(len(verificationEmojis))
		prompt = "预览 · 渐进表情\n请点选「" + verificationEmojis[p.answer].Name + "」。"
		rows = emojiButtons(func(i int) string { return button("", strconv.Itoa(i)).CallbackData }).InlineKeyboard
	case "channel":
		prompt = "预览 · 关注关联频道\n正式验证会核验成员是否已关注群关联频道。"
		rows = append(rows, []telego.InlineKeyboardButton{button("模拟完成验证", "0")})
	case "privateButton":
		p.expires = now.Add(highChallenge)
		p.answer = 1
		prompt = "预览 · 私聊按钮验证\n新成员入群后在私聊中点击按钮即可一键解禁，不刷群消息。"
		rows = append(rows, []telego.InlineKeyboardButton{button("✅ 我不是机器人，确认入群", "1")})
	case "keypad":
		p.expires = now.Add(highChallenge)
		p.digits = fmt.Sprintf("%06d", rand.IntN(1000000))
		prompt = "预览 · 高防私聊键盘\n请在 120 秒内依次输入图片中的数字。"
		rows = keypadButtons(func(value string) string { return button("", value).CallbackData }).InlineKeyboard
	}
	var msg *telego.Message
	var err error
	markup := &telego.InlineKeyboardMarkup{InlineKeyboard: rows}
	if mode == "keypad" {
		msg, err = s.sendKeypad(ctx, user, p.digits, prompt, markup)
	} else {
		msg, err = s.API.SendMessage(ctx, &telego.SendMessageParams{ChatID: chat(user), Text: prompt, ReplyMarkup: markup})
	}
	if err != nil {
		return err
	}
	if msg == nil || msg.MessageID == 0 {
		return nil
	}
	p.message = msg.MessageID
	s.previewMu.Lock()
	defer s.previewMu.Unlock()
	if s.previews == nil {
		s.previews = make(map[int64]previewSession)
	}
	for id, old := range s.previews {
		if !now.Before(old.expires) {
			delete(s.previews, id)
		}
	}
	if len(s.previews) >= 1024 {
		for id := range s.previews {
			delete(s.previews, id)
			break
		}
	}
	s.previews[user] = p
	return nil
}

func (s *Service) previewAnswer(user int64, message int, nonce, value string) string {
	s.previewMu.Lock()
	defer s.previewMu.Unlock()
	p, ok := s.previews[user]
	if !ok || p.message != message || p.nonce != nonce || !time.Now().Before(p.expires) {
		return "预览已过期，请重新选择。"
	}
	if p.digits != "" {
		if value == "c" {
			p.guess = ""
			s.previews[user] = p
			return "已清除输入。"
		}
		if len(value) != 1 || value[0] < '0' || value[0] > '9' {
			return "按键无效。"
		}
		p.guess += value
		if len(p.guess) < len(p.digits) {
			s.previews[user] = p
			return fmt.Sprintf("已输入 %d 位。", len(p.guess))
		}
		if p.guess != p.digits {
			p.guess = ""
			s.previews[user] = p
			return "验证码有误，请重试。"
		}
	} else if value != strconv.Itoa(p.answer) {
		return "答案有误，请重试。"
	}
	delete(s.previews, user)
	return "✅ 预览通过。群权限保持原状。"
}
