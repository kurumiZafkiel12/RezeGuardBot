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
	mu        sync.Mutex
	v         storage.Verification
	hasV      bool
	group     storage.Group
	penalized *storage.Case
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

func (f *fakePrivateVerifyStore) Active(_ context.Context, _, _ int64) (storage.Verification, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	if !f.hasV {
		return storage.Verification{}, sql.ErrNoRows
	}
	return f.v, nil
}

func (f *fakePrivateVerifyStore) Group(_ context.Context, _ int64) (storage.Group, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.group, nil
}

func (f *fakePrivateVerifyStore) BeginTimeout(_ context.Context, id int64) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	if f.hasV && f.v.ID == id {
		f.v.State = "applying"
	}
	return nil
}

func (f *fakePrivateVerifyStore) Penalize(_ context.Context, c storage.Case, id int64, _ string) (storage.Case, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	cp := c
	cp.ID = 1
	f.penalized = &cp
	if f.hasV && f.v.ID == id {
		f.v.State = "expired"
	}
	return cp, nil
}

func TestPrivateJumpDeliversComputeChallengeInDMForTargetUserOnly(t *testing.T) {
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
		group: storage.Group{Verify: true, Mode: "compute"},
	}
	svc := &Service{
		API:      botAPI,
		Store:    store,
		Config:   config.Config{},
		Log:      slog.New(slog.NewTextHandler(io.Discard, nil)),
		Username: "RezeGuardBot",
		SelfID:   123456789,
	}

	// 1. Target user joins with compute + VerifyInDM: sends jump-link button in group only.
	if err := svc.joinPrivateJump(context.Background(), groupID, time.Now().Unix(), telego.User{ID: targetUser, FirstName: "Alice"}, "compute"); err != nil {
		t.Fatalf("joinPrivateJump: %v", err)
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

	// 2. Non-target user clicks jump link: rejected, no challenge created.
	if err := svc.openHigh(context.Background(), otherUser, "77"); err != nil {
		t.Fatalf("openHigh other user: %v", err)
	}
	if len(sent) != 2 || sent[1].ChatID != otherUser || !strings.Contains(sent[1].Text, "不属于你") {
		t.Fatalf("expected rejection for non-target user, got %+v", sent[1])
	}
	if store.v.Prompt != 0 {
		t.Fatalf("non-target user must not create a challenge prompt, got %d", store.v.Prompt)
	}

	// 3. Target user clicks jump link: receives real math question (3 choice buttons) in DM.
	if err := svc.openHigh(context.Background(), targetUser, "77"); err != nil {
		t.Fatalf("openHigh target user: %v", err)
	}
	if len(sent) != 3 || sent[2].ChatID != targetUser || !strings.Contains(sent[2].Text, "+") {
		t.Fatalf("expected DM math challenge for target user, got %+v", sent[2])
	}
	if sent[2].Markup == nil || len(sent[2].Markup.InlineKeyboard[0]) != 3 {
		t.Fatalf("expected 3 math answer buttons in DM, got %+v", sent[2].Markup)
	}
	if store.v.Prompt == 0 || store.v.Answer < 4 {
		t.Fatalf("expected math answer saved, got prompt=%d answer=%d", store.v.Prompt, store.v.Answer)
	}

	// 4. Wrong answer in DM must NOT pass.
	resp, err := svc.verify(context.Background(), &telego.CallbackQuery{
		From:    telego.User{ID: targetUser},
		Message: &telego.Message{MessageID: store.v.Prompt, Chat: telego.Chat{ID: targetUser, Type: telego.ChatTypePrivate}},
	}, 77, store.v.Answer+99)
	if err != nil || resp != "答案有误。" {
		t.Fatalf("expected wrong answer rejection, got resp=%q err=%v", resp, err)
	}
}

func TestPrivateJumpOrdinaryTimeoutAppliesPermanentMuteAndCleansMessages(t *testing.T) {
	const groupID int64 = -1001234567890
	const targetUser int64 = 555

	type delReq struct {
		ChatID    int64 `json:"chat_id"`
		MessageID int   `json:"message_id"`
	}
	var mu sync.Mutex
	var lastRestrictUntil int64 = -1
	var deleted []delReq
	nextMsgID := 200

	var store *fakePrivateVerifyStore
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		body, _ := io.ReadAll(r.Body)
		switch {
		case strings.HasSuffix(r.URL.Path, "/restrictChatMember"):
			var req struct {
				UntilDate int64 `json:"until_date"`
			}
			_ = json.Unmarshal(body, &req)
			mu.Lock()
			lastRestrictUntil = req.UntilDate
			mu.Unlock()
			_, _ = w.Write([]byte(`{"ok":true,"result":true}`))
		case strings.HasSuffix(r.URL.Path, "/getChatMember"):
			store.mu.Lock()
			until := store.v.MuteUntil
			store.mu.Unlock()
			_ = json.NewEncoder(w).Encode(map[string]any{
				"ok": true,
				"result": map[string]any{
					"status":                   "restricted",
					"is_member":                true,
					"until_date":               until,
					"can_send_messages":        false,
					"can_send_audios":          false,
					"can_send_documents":       false,
					"can_send_photos":          false,
					"can_send_videos":          false,
					"can_send_video_notes":     false,
					"can_send_voice_notes":     false,
					"can_send_polls":           false,
					"can_send_other_messages":  false,
					"can_add_web_page_previews": false,
					"user":                     map[string]any{"id": targetUser, "is_bot": false, "first_name": "Alice"},
				},
			})
		case strings.HasSuffix(r.URL.Path, "/sendMessage"):
			var m struct {
				ChatID int64 `json:"chat_id"`
			}
			_ = json.Unmarshal(body, &m)
			mu.Lock()
			nextMsgID++
			id := nextMsgID
			mu.Unlock()
			_ = json.NewEncoder(w).Encode(map[string]any{
				"ok": true,
				"result": map[string]any{
					"message_id": id,
					"chat":       map[string]any{"id": m.ChatID, "type": "supergroup"},
				},
			})
		case strings.HasSuffix(r.URL.Path, "/deleteMessage"):
			var d delReq
			_ = json.Unmarshal(body, &d)
			mu.Lock()
			deleted = append(deleted, d)
			mu.Unlock()
			_, _ = w.Write([]byte(`{"ok":true,"result":true}`))
		default:
			_, _ = w.Write([]byte(`{"ok":true,"result":true}`))
		}
	}))
	defer srv.Close()

	botAPI, err := telego.NewBot("123456789:ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghi", telego.WithAPIServer(srv.URL))
	if err != nil {
		t.Fatalf("new bot: %v", err)
	}
	store = &fakePrivateVerifyStore{
		group: storage.Group{Verify: true, Mode: "compute"},
	}
	svc := &Service{
		API:      botAPI,
		Store:    store,
		Config:   config.Config{},
		Log:      slog.New(slog.NewTextHandler(io.Discard, nil)),
		Username: "RezeGuardBot",
		SelfID:   123456789,
	}

	// 1. User joins with compute + DM jump -> 90s ordinary window (not 10m highDefense).
	if err := svc.joinPrivateJump(context.Background(), groupID, time.Now().Unix(), telego.User{ID: targetUser, FirstName: "Alice"}, "compute"); err != nil {
		t.Fatalf("joinPrivateJump: %v", err)
	}
	if d := time.Unix(store.v.Deadline, 0).Sub(time.Now()); d > ordinaryWindow+5*time.Second {
		t.Fatalf("expected ordinary 90s deadline, got %s", d)
	}
	// 2. User opens DM challenge -> receives math prompt, preserves 90s deadline.
	if err := svc.openHigh(context.Background(), targetUser, "77"); err != nil {
		t.Fatalf("openHigh: %v", err)
	}
	// 3. Fast-forward past deadline and run timeout -> must apply permanent mute (Until==0) & clean both messages.
	store.mu.Lock()
	store.v.Deadline = time.Now().Unix() - 1
	entryID, promptID := store.v.Entry, store.v.Prompt
	store.mu.Unlock()

	if err := svc.timeout(context.Background(), 77); err != nil {
		t.Fatalf("timeout: %v", err)
	}
	if lastRestrictUntil != 0 {
		t.Fatalf("expected permanent mute (until_date=0) on ordinary DM-jump timeout, got %d", lastRestrictUntil)
	}
	if store.penalized == nil || store.penalized.Kind != "mute" || store.penalized.Until != 0 {
		t.Fatalf("expected permanent mute penalty case, got %+v", store.penalized)
	}
	deletedGroupEntry, deletedDMPrompt := false, false
	for _, d := range deleted {
		if d.ChatID == groupID && d.MessageID == entryID {
			deletedGroupEntry = true
		}
		if d.ChatID == targetUser && d.MessageID == promptID {
			deletedDMPrompt = true
		}
	}
	if !deletedGroupEntry || !deletedDMPrompt {
		t.Fatalf("expected both group entry (%d) and DM prompt (%d) to be deleted, got %+v", entryID, promptID, deleted)
	}
}

func (f *fakePrivateVerifyStore) FinishVerification(_ context.Context, id int64, state string) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	if f.hasV && f.v.ID == id {
		f.v.State = state
	}
	return nil
}

func (f *fakePrivateVerifyStore) AuditAction(_ context.Context, _, _ int64, _, _ string) error {
	return nil
}

func TestManualVerify24hLifecycleAndTimeoutKick(t *testing.T) {
	const groupID int64 = -1001234567890
	const targetUser int64 = 555

	var mu sync.Mutex
	banned, unbanned := false, false
	nextMsgID := 300
	var store *fakePrivateVerifyStore

	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		body, _ := io.ReadAll(r.Body)
		switch {
		case strings.HasSuffix(r.URL.Path, "/restrictChatMember"):
			_, _ = w.Write([]byte(`{"ok":true,"result":true}`))
		case strings.HasSuffix(r.URL.Path, "/banChatMember"):
			mu.Lock()
			banned = true
			mu.Unlock()
			_, _ = w.Write([]byte(`{"ok":true,"result":true}`))
		case strings.HasSuffix(r.URL.Path, "/unbanChatMember"):
			mu.Lock()
			unbanned = true
			mu.Unlock()
			_, _ = w.Write([]byte(`{"ok":true,"result":true}`))
		case strings.HasSuffix(r.URL.Path, "/getChatMember"):
			store.mu.Lock()
			until := store.v.MuteUntil
			store.mu.Unlock()
			_ = json.NewEncoder(w).Encode(map[string]any{
				"ok": true,
				"result": map[string]any{
					"status":                   "restricted",
					"is_member":                true,
					"until_date":               until,
					"can_send_messages":        false,
					"can_send_audios":          false,
					"can_send_documents":       false,
					"can_send_photos":          false,
					"can_send_videos":          false,
					"can_send_video_notes":     false,
					"can_send_voice_notes":     false,
					"can_send_polls":           false,
					"can_send_other_messages":  false,
					"can_add_web_page_previews": false,
					"user":                     map[string]any{"id": targetUser, "is_bot": false, "first_name": "Suspicious"},
				},
			})
		case strings.HasSuffix(r.URL.Path, "/sendMessage"), strings.HasSuffix(r.URL.Path, "/sendPhoto"):
			var m struct {
				ChatID int64 `json:"chat_id"`
			}
			_ = json.Unmarshal(body, &m)
			mu.Lock()
			nextMsgID++
			id := nextMsgID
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
	// Group has automatic join verification OFF — manual /reverify must still work!
	store = &fakePrivateVerifyStore{
		group: storage.Group{Verify: false, Mode: "off"},
	}
	svc := &Service{
		API:      botAPI,
		Store:    store,
		Config:   config.Config{},
		Log:      slog.New(slog.NewTextHandler(io.Discard, nil)),
		Username: "RezeGuardBot",
		SelfID:   123456789,
	}

	// 1. Admin triggers /reverify -> 24h deadline, group jump-link sent.
	if err := svc.startManualVerify(context.Background(), groupID, 111, telego.User{ID: targetUser, FirstName: "Suspicious"}); err != nil {
		t.Fatalf("startManualVerify: %v", err)
	}
	if store.v.Mode != "manualVerify" || store.v.Entry == 0 {
		t.Fatalf("expected manualVerify with group entry, got %+v", store.v)
	}
	if d := time.Unix(store.v.Deadline, 0).Sub(time.Now()); d < 23*time.Hour || d > 25*time.Hour {
		t.Fatalf("expected ~24h deadline, got %s", d)
	}

	// 2. Target user opens DM jump-link even with group Verify=false -> gets 6-option image captcha.
	if err := svc.openHigh(context.Background(), targetUser, "77"); err != nil {
		t.Fatalf("openHigh manualVerify: %v", err)
	}
	if store.v.Prompt == 0 || store.v.Answer < 100000 {
		t.Fatalf("expected 6-digit image captcha saved, got prompt=%d answer=%d", store.v.Prompt, store.v.Answer)
	}

	// 3. 24h expires without completing -> auto-kicks (Ban + Unban) and expires session.
	store.mu.Lock()
	store.v.Deadline = time.Now().Unix() - 1
	store.mu.Unlock()
	if err := svc.timeout(context.Background(), 77); err != nil {
		t.Fatalf("timeout manualVerify: %v", err)
	}
	if !banned || !unbanned {
		t.Fatalf("expected kick (ban+unban) on 24h timeout, got banned=%v unbanned=%v", banned, unbanned)
	}
	if store.v.State != "expired" {
		t.Fatalf("expected expired state after kick, got %s", store.v.State)
	}

	// 4. Verify https://macos.telegram.org/#fast is NOT blocked as a spam link.
	msg := &telego.Message{
		Chat: telego.Chat{ID: groupID, Type: telego.ChatTypeSupergroup},
		Text: "https://macos.telegram.org/#fast",
	}
	blocked, err := svc.blockedLinks(context.Background(), msg, messageLinks(msg, msg.Text), "")
	if err != nil || blocked {
		t.Fatalf("official telegram.org link must not be blocked, blocked=%v err=%v", blocked, err)
	}
}
