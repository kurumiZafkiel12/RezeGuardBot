package bot

import (
	"bytes"
	"context"
	"database/sql"
	"errors"
	"fmt"
	"image"
	"image/color"
	"image/draw"
	"image/png"
	"math/rand/v2"
	"strconv"
	"time"

	"github.com/mymmrac/telego"
	"github.com/mymmrac/telego/telegoutil"
)

var digitSegments = [...]byte{0x3f, 0x06, 0x5b, 0x4f, 0x66, 0x6d, 0x7d, 0x07, 0x7f, 0x6f}
var segments = [...]image.Rectangle{
	image.Rect(7, 2, 27, 7), image.Rect(27, 7, 32, 26), image.Rect(27, 30, 32, 49),
	image.Rect(7, 49, 27, 54), image.Rect(2, 30, 7, 49), image.Rect(2, 7, 7, 26), image.Rect(7, 25, 27, 30),
}

func keypadImage(digits string) ([]byte, error) {
	img := image.NewRGBA(image.Rect(0, 0, 260, 84))
	draw.Draw(img, img.Bounds(), image.NewUniform(color.RGBA{R: 248, G: 249, B: 253, A: 255}), image.Point{}, draw.Src)
	for i := 0; i < 850; i++ {
		x, y := rand.IntN(260), rand.IntN(84)
		img.Set(x, y, color.RGBA{R: 213, G: 224, B: 235, A: 255})
	}
	ink := image.NewUniform(color.RGBA{R: 37, G: 48, B: 71, A: 255})
	for i, digit := range []byte(digits) {
		if digit < '0' || digit > '9' {
			return nil, errors.New("invalid keypad image")
		}
		offset := image.Pt(13+i*41, 13+rand.IntN(8))
		mask := digitSegments[digit-'0']
		for bit, segment := range segments {
			if mask&(1<<bit) != 0 {
				draw.Draw(img, segment.Add(offset), ink, image.Point{}, draw.Src)
			}
		}
	}
	var out bytes.Buffer
	if err := png.Encode(&out, img); err != nil {
		return nil, err
	}
	return out.Bytes(), nil
}
func highChoiceButtons(answer string, data func(string) string) *telego.InlineKeyboardMarkup {
	choices := make([]string, 0, 6)
	seen := map[string]bool{answer: true}
	choices = append(choices, answer)
	digits := []byte(answer)
	for attempts := 0; len(choices) < 6 && attempts < 100; attempts++ {
		cand := append([]byte(nil), digits...)
		flips := 1 + rand.IntN(2)
		for f := 0; f < flips; f++ {
			pos := rand.IntN(len(cand))
			if pos == 0 {
				cand[pos] = byte('1' + rand.IntN(9))
			} else {
				cand[pos] = byte('0' + rand.IntN(10))
			}
		}
		s := string(cand)
		if !seen[s] {
			seen[s] = true
			choices = append(choices, s)
		}
	}
	for len(choices) < 6 {
		s := fmt.Sprintf("%06d", 100000+rand.IntN(900000))
		if !seen[s] {
			seen[s] = true
			choices = append(choices, s)
		}
	}
	rand.Shuffle(len(choices), func(i, j int) { choices[i], choices[j] = choices[j], choices[i] })
	rows := make([][]telego.InlineKeyboardButton, 0, 3)
	for i := 0; i < len(choices); i += 2 {
		rows = append(rows, []telego.InlineKeyboardButton{
			{Text: choices[i], CallbackData: data(choices[i])},
			{Text: choices[i+1], CallbackData: data(choices[i+1])},
		})
	}
	return &telego.InlineKeyboardMarkup{InlineKeyboard: rows}
}

func keypadButtons(data func(string) string) *telego.InlineKeyboardMarkup {
	rows := make([][]telego.InlineKeyboardButton, 0, 4)
	for start := 1; start <= 9; start += 3 {
		var row []telego.InlineKeyboardButton
		for i := start; i < start+3; i++ {
			v := strconv.Itoa(i)
			row = append(row, telego.InlineKeyboardButton{Text: v, CallbackData: data(v)})
		}
		rows = append(rows, row)
	}
	rows = append(rows, []telego.InlineKeyboardButton{{Text: "清除", CallbackData: data("c")}, {Text: "0", CallbackData: data("0")}})
	return &telego.InlineKeyboardMarkup{InlineKeyboard: rows}
}
func (s *Service) sendKeypad(ctx context.Context, user int64, digits, title string, markup *telego.InlineKeyboardMarkup) (*telego.Message, error) {
	img, err := keypadImage(digits)
	if err != nil {
		return nil, err
	}
	return s.API.SendPhoto(ctx, &telego.SendPhotoParams{ChatID: chat(user), Photo: telegoutil.FileFromBytes(img, "verification.png"),
		Caption: title, ReplyMarkup: markup})
}
func (s *Service) highKey(ctx context.Context, q *telego.CallbackQuery, id int64, value string) (string, error) {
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
	if v.User != q.From.ID || q.Message.GetChat().ID != v.User || q.Message.GetMessageID() != v.Prompt ||
		(v.Mode != "highDefense" && v.Mode != "manualVerify") || !s.Config.AllowsGroup(strconv.FormatInt(v.Group, 10)) {
		return "验证已失效或不属于你。", nil
	}
	latest, err := s.Store.Active(ctx, v.Group, v.User)
	if err != nil {
		return "", err
	}
	if v.State == "releasing" && latest.ID == v.ID {
		return s.finishVerificationRelease(ctx, v, v.User)
	}
	if v.State != "pending" || time.Now().Unix() >= v.Deadline {
		return "验证已失效。", nil
	}
	policy, err := s.Store.Group(ctx, v.Group)
	if err != nil {
		return "", err
	}
	modeAllowed := v.Mode == "manualVerify" || (policy.Verify && (policy.Mode == v.Mode || policy.Mode == "hybrid"))
	if latest.ID != id || !modeAllowed || !s.Config.AllowsGroup(strconv.FormatInt(v.Group, 10)) {
		return "验证已失效。", nil
	}
	guess, attempts, err := s.Store.Keypad(ctx, id)
	if err != nil {
		return "", err
	}
	if attempts >= 3 {
		return "错误次数已达上限，请联系管理员。", nil
	}
	if len(value) == 6 {
		for i := 0; i < 6; i++ {
			if value[i] < '0' || value[i] > '9' {
				return "无效选项。", nil
			}
		}
		if value != fmt.Sprintf("%06d", v.Answer) {
			return "答案有误，请重新核对图片。", s.Store.SetKeypad(ctx, id, "", attempts+1)
		}
		return s.beginVerificationRelease(ctx, v, v.User)
	}
	if value == "c" {
		return "已清除输入。", s.Store.SetKeypad(ctx, id, "", attempts)
	}
	if len(value) != 1 || value[0] < '0' || value[0] > '9' {
		return "无效按键。", nil
	}
	if len(guess) >= 6 {
		return "正在确认验证结果。", nil
	}
	guess += value
	if len(guess) < 6 {
		return fmt.Sprintf("已输入 %d 位。", len(guess)), s.Store.SetKeypad(ctx, id, guess, attempts)
	}
	if guess != fmt.Sprintf("%06d", v.Answer) {
		return "验证码错误。", s.Store.SetKeypad(ctx, id, "", attempts+1)
	}
	return s.beginVerificationRelease(ctx, v, v.User)
}
