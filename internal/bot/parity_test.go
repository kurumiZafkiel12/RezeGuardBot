package bot

import (
	"bytes"
	"image/png"
	"strings"
	"testing"
	"time"

	"github.com/kurumiZafkiel12/RezeGuardBot/internal/storage"
	"github.com/mymmrac/telego"
)

func TestKeypadPreview(t *testing.T) {
	img, err := keypadImage("012345")
	if err != nil {
		t.Fatal(err)
	}
	if decoded, err := png.Decode(bytes.NewReader(img)); err != nil || decoded.Bounds().Dx() != 260 {
		t.Fatal("invalid keypad PNG", err)
	}
	s := &Service{previews: map[int64]previewSession{14: {message: 25, nonce: "one", digits: "012345", expires: time.Now().Add(time.Minute)}}}
	if got := s.previewAnswer(14, 24, "one", "0"); !strings.Contains(got, "过期") {
		t.Fatal(got)
	}
	if got := s.previewAnswer(15, 25, "one", "0"); !strings.Contains(got, "过期") {
		t.Fatal(got)
	}
	for _, digit := range "012345" {
		result := s.previewAnswer(14, 25, "one", string(digit))
		if digit == '5' && !strings.Contains(result, "预览通过") {
			t.Fatal(result)
		}
	}
	if got := s.previewAnswer(14, 25, "one", "0"); !strings.Contains(got, "过期") {
		t.Fatal(got)
	}
}

func TestTextRuleAllowlistAndCompactMatching(t *testing.T) {
	rules := []storage.TextRule{{ID: 1, Kind: "domain", Value: "evil.example"}, {ID: 2, Kind: "allowdomain", Value: "help.evil.example"}, {ID: 3, Kind: "phrase", Value: "违规引流"}}
	for _, tc := range []struct {
		input string
		want  int64
	}{
		{"https://help.evil.example/page", 0},
		{"https://ads.evil.example/path", 1},
		{"https://evil.example.tld/path", 0},
		{"违 规‍ 引 流", 3},
	} {
		msg := &telego.Message{Text: tc.input}
		rule, _, _ := firstRule(rules, tc.input, messageLinks(msg, tc.input))
		if rule.ID != tc.want {
			t.Errorf("%q got %d, want %d", tc.input, rule.ID, tc.want)
		}
	}
}

func TestAttachmentNormalization(t *testing.T) {
	for _, tc := range []struct{ input, want string }{
		{"reference.PDF", ""}, {"setup.ＥＸＥ", "exe"},
		{"installer.exe .", "exe"}, {"archive.exe.pdf", ""},
		{"installer.e‍xe", "exe"},
	} {
		if got := fileSuffix(tc.input); got != tc.want {
			t.Errorf("%q: got %q, want %q", tc.input, got, tc.want)
		}
	}
}

func TestLegacyNicknameRules(t *testing.T) {
	legacy := "broken | [===ignored&&intoGroupBan=0\n\nvalid | (?i)spam account===reason&&intoGroupBan=0"
	if !nicknameBlocked(legacy, "Spam Account", "") || nicknameBlocked(legacy, "ordinary", "name") {
		t.Fatal("legacy nickname matcher did not skip malformed pattern")
	}
}
