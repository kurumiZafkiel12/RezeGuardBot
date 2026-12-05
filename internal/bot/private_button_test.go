package bot

import (
	"context"
	"database/sql"
	"encoding/json"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/kurumiZafkiel12/RezeGuardBot/internal/config"
	"github.com/kurumiZafkiel12/RezeGuardBot/internal/storage"
	"github.com/mymmrac/telego"
)

type fakePrivateVerifyStore struct {
	storage.Repository
	mu    sync.Mutex
	v     storage.Verification
	hasV  bool
	group storage.Group
}

func (f *fakePrivateVerifyStore) Begin(_ context.Context, v storage.Verification) (storage.Verification, bool, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	v.ID = 77
	v.State = "pending"
	f.v = v
	f.hasV = true
	return v, true, nil
}

func (f *fakePrivateVerifyStore) SaveEntry(_ context.Context, id int64, msg int) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	if f.hasV && f.v.ID == id {
		f.v.Entry = msg
	}
	return nil
}

func (f *fakePrivateVerifyStore) SaveChallenge(_ context.Context, id int64, msg, answer int, dl int64) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	if f.hasV && f.v.ID == id {
		f.v.Prompt = msg
		f.v.Answer = answer
		f.v.Deadline = dl
	}
	return nil
}

func (f *fakePrivateVerifyStore) Verification(_ context.Context, id int64) (storage.Verification, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	if !f.hasV || f.v.ID != id {
		return storage.Verification{}, sql.ErrNoRows
	}
	return f.v, nil
}

func (f *fakePrivateVerifyStore) Group(_ context.Context, _ int64) (storage.Group, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.group, nil
}

func TestPrivateButtonAlwaysSendsGroupJumpLinkForTargetUserOnly(t *testing.T) {
	const groupID int64 = -1001234567890
	const targetUser int64 = 555
	const otherUser int64 = 999

	type sentMsg struct {
		ChatID int64  `json:"chat_id"`
		Text   string `json:"text"`
		Markup *struct {
			InlineKeyboard [][]struct {
				Text         string `json:"text"`
				URL          string `json:"url"`
				CallbackData string `json:"callback_data"`
			} `json:"inline_keyboard"`
		} `json:"reply_markup"`
	}
	var mu sync.Mutex
	var sent []sentMsg
	nextMsgID := 100

	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		body, _ := io.ReadAll(r.Body)
		switch {
		case strings.HasSuffix(r.URL.Path, "/restrictChatMember"):
			_, _ = w.Write([]byte(`{"ok":true,"result":true}`))
		case strings.HasSuffix(r.URL.Path, "/sendMessage"):
			var m sentMsg
			_ = json.Unmarshal(body, &m)
			mu.Lock()
			nextMsgID++
			id := nextMsgID
			sent = append(sent, m)
			mu.Unlock()
			_ = json.NewEncoder(w).Encode(map[string]any{
				"ok": true,
				"result": map[string]any{
					"message_id": id,
					"chat":       map[string]any{"id": m.ChatID, "type": "supergroup"},
				},
			})
		default:
			_, _ = w.Write([]byte(`{"ok":true,"result":true}`))
		}
	}))
	defer srv.Close()

	botAPI, err := telego.NewBot("123456789:ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghi", telego.WithAPIServer(srv.URL))
	if err != nil {
		t.Fatalf("new bot: %v", err)
	}
	store := &fakePrivateVerifyStore{
		group: storage.Group{Verify: true, Mode: "privateButton"},
	}
	svc := &Service{
		API:      botAPI,
		Store:    store,
		Config:   config.Config{},
		Log:      slog.New(slog.NewTextHandler(io.Discard, nil)),
		Username: "RezeGuardBot",
		SelfID:   123456789,
	}

	// 1. Target user joins: must send jump-link button in group (NOT direct DM).
	if err := svc.joinPrivateButton(context.Background(), groupID, time.Now().Unix(), telego.User{ID: targetUser, FirstName: "Alice"}); err != nil {
		t.Fatalf("joinPrivateButton: %v", err)
	}
	if len(sent) != 1 || sent[0].ChatID != groupID {
		t.Fatalf("expected exactly 1 group jump-link message, got %+v", sent)
	}
	if sent[0].Markup == nil || len(sent[0].Markup.InlineKeyboard) == 0 ||
		sent[0].Markup.InlineKeyboard[0][0].URL != "https://t.me/RezeGuardBot?start=verify_77" {
		t.Fatalf("expected jump-link URL to verify_77, got %+v", sent[0].Markup)
	}
	if store.v.Entry == 0 || store.v.Prompt != 0 {
		t.Fatalf("expected group entry saved and no DM prompt yet, got entry=%d prompt=%d", store.v.Entry, store.v.Prompt)
	}

	// 2. Non-target user clicks jump link: must be rejected and no challenge saved.
	if err := svc.openHigh(context.Background(), otherUser, "77"); err != nil {
		t.Fatalf("openHigh other user: %v", err)
	}
	if len(sent) != 2 || sent[1].ChatID != otherUser || !strings.Contains(sent[1].Text, "不属于你") {
		t.Fatalf("expected rejection for non-target user, got %+v", sent[1])
	}
	if store.v.Prompt != 0 {
		t.Fatalf("non-target user must not create a challenge prompt, got %d", store.v.Prompt)
	}

	// 3. Target user clicks jump link: receives DM button challenge.
	if err := svc.openHigh(context.Background(), targetUser, "77"); err != nil {
		t.Fatalf("openHigh target user: %v", err)
	}
	if len(sent) != 3 || sent[2].ChatID != targetUser || sent[2].Markup == nil ||
		!strings.HasPrefix(sent[2].Markup.InlineKeyboard[0][0].CallbackData, "rv:77:") {
		t.Fatalf("expected DM confirmation button for target user, got %+v", sent[2])
	}
	if store.v.Prompt == 0 {
		t.Fatal("expected DM challenge prompt to be saved")
	}
}
