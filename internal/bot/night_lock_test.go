package bot

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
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

type fakeNightStore struct {
	storage.Repository
	mu               sync.Mutex
	groupID          int64
	nightEnabled     bool
	nightStart       int
	nightEnd         int
	nightActive      bool
	hasLock          bool
	lock             storage.ChatLock
	failSetChatLock  bool
	failSetNightAct  bool
	auditCount       int
}

func (f *fakeNightStore) NightGroups(_ context.Context, afterID int64, _ int) ([]storage.NightGroup, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	if f.groupID <= afterID {
		return nil, nil
	}
	if !f.nightEnabled && !f.nightActive && !(f.hasLock && f.lock.Source == "night") {
		return nil, nil
	}
	active := f.nightActive || (f.hasLock && f.lock.Source == "night" && f.lock.State == "locked")
	hasNight := f.hasLock && f.lock.Source == "night"
	return []storage.NightGroup{{
		GroupID:      f.groupID,
		NightEnabled: f.nightEnabled,
		NightStart:   f.nightStart,
		NightEnd:     f.nightEnd,
		NightActive:  active,
		HasNightLock: hasNight,
	}}, nil
}

func (f *fakeNightStore) SetNightActive(_ context.Context, _ int64, active bool) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	if f.failSetNightAct {
		return errors.New("injected SetNightActive failure")
	}
	f.nightActive = active
	return nil
}

func (f *fakeNightStore) ReadChatLock(_ context.Context, _ int64) (storage.ChatLock, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	if !f.hasLock {
		return storage.ChatLock{}, sql.ErrNoRows
	}
	return f.lock, nil
}

func (f *fakeNightStore) BeginChatLock(_ context.Context, _ int64, perms []byte, source string) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.hasLock = true
	f.lock = storage.ChatLock{Permissions: append([]byte(nil), perms...), State: "pending", Source: source}
	return nil
}

func (f *fakeNightStore) SetChatLock(_ context.Context, _ int64, state, source string) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	if f.failSetChatLock {
		return errors.New("injected SetChatLock failure")
	}
	if state == "" {
		f.hasLock = false
		f.lock = storage.ChatLock{}
		return nil
	}
	f.lock.State = state
	if source != "" {
		f.lock.Source = source
	}
	return nil
}

func (f *fakeNightStore) AuditAction(_ context.Context, _, _ int64, _, _ string) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.auditCount++
	return nil
}

func newFakeTelegramService(t *testing.T, store storage.Repository, initialCanSend bool) (*Service, *bool, func()) {
	t.Helper()
	var mu sync.Mutex
	canSend := initialCanSend
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		body, _ := io.ReadAll(r.Body)
		switch {
		case strings.HasSuffix(r.URL.Path, "/getChat"):
			mu.Lock()
			v := canSend
			mu.Unlock()
			resp := map[string]any{
				"ok": true,
				"result": map[string]any{
					"id":   -1001234567890,
					"type": "supergroup",
					"permissions": map[string]any{
						"can_send_messages": v,
					},
				},
			}
			_ = json.NewEncoder(w).Encode(resp)
		case strings.HasSuffix(r.URL.Path, "/setChatPermissions"):
			var payload struct {
				Permissions struct {
					CanSendMessages *bool `json:"can_send_messages"`
				} `json:"permissions"`
			}
			_ = json.Unmarshal(body, &payload)
			mu.Lock()
			if payload.Permissions.CanSendMessages != nil {
				canSend = *payload.Permissions.CanSendMessages
			}
			mu.Unlock()
			_, _ = w.Write([]byte(`{"ok":true,"result":true}`))
		case strings.HasSuffix(r.URL.Path, "/sendMessage"):
			_, _ = w.Write([]byte(`{"ok":true,"result":{"message_id":42,"chat":{"id":-1001234567890,"type":"supergroup"}}}`))
		default:
			_, _ = w.Write([]byte(`{"ok":true,"result":true}`))
		}
	}))
	botAPI, err := telego.NewBot("123456789:ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghi", telego.WithAPIServer(srv.URL))
	if err != nil {
		srv.Close()
		t.Fatalf("new telego bot: %v", err)
	}
	svc := &Service{
		API:    botAPI,
		Store:  store,
		Config: config.Config{},
		Log:    slog.New(slog.NewTextHandler(io.Discard, nil)),
		SelfID: 123456,
	}
	return svc, &canSend, srv.Close
}

func cstUnix(hour int) int64 {
	cst := time.FixedZone("CST", 8*3600)
	return time.Date(2026, 12, 5, hour, 5, 0, 0, cst).Unix()
}

func TestNightLockRecoveryPendingSnapshotUnlocksInMorning(t *testing.T) {
	store := &fakeNightStore{
		groupID:         -1001234567890,
		nightEnabled:    true,
		nightStart:      23,
		nightEnd:        7,
		failSetChatLock: true,
	}
	svc, canSend, cleanup := newFakeTelegramService(t, store, true)
	defer cleanup()

	// 1. Night arrives: Telegram mutes chat, but SetChatLock("locked") fails -> snapshot stays pending.
	svc.nightJobs(context.Background(), cstUnix(23))
	if *canSend {
		t.Fatal("expected Telegram chat to be muted during night lock")
	}
	if !store.hasLock || store.lock.State != "pending" || store.lock.Source != "night" {
		t.Fatalf("expected pending night lock snapshot, got hasLock=%v lock=%+v", store.hasLock, store.lock)
	}
	if store.nightActive {
		t.Fatal("expected nightActive to remain false when SetChatLock failed")
	}

	// 2. DB recovers in the morning (08:00 CST): nightJobs must still unlock the muted chat and clean snapshot.
	store.failSetChatLock = false
	svc.nightJobs(context.Background(), cstUnix(8))
	if !*canSend {
		t.Fatal("expected morning nightJobs to unlock chat even when snapshot remained pending")
	}
	if store.hasLock {
		t.Fatalf("expected night lock snapshot to be deleted after morning unlock, got %+v", store.lock)
	}
	if store.nightActive {
		t.Fatal("expected nightActive to be false after morning unlock")
	}
}

func TestNightLockRecoveryStaleLockedSnapshotCleansUpForNextNight(t *testing.T) {
	store := &fakeNightStore{
		groupID:      -1001234567890,
		nightEnabled: true,
		nightStart:   23,
		nightEnd:     7,
	}
	svc, canSend, cleanup := newFakeTelegramService(t, store, true)
	defer cleanup()

	// 1. Night 1 locks cleanly.
	svc.nightJobs(context.Background(), cstUnix(23))
	if *canSend || !store.hasLock || store.lock.State != "locked" || !store.nightActive {
		t.Fatalf("expected clean night 1 lock, canSend=%v hasLock=%v lock=%+v nightActive=%v",
			*canSend, store.hasLock, store.lock, store.nightActive)
	}

	// 2. Morning 1: Telegram unlocks chat, but deleting snapshot in DB fails.
	store.failSetChatLock = true
	svc.nightJobs(context.Background(), cstUnix(8))
	if !*canSend {
		t.Fatal("expected Telegram chat to be unlocked on morning 1")
	}
	if !store.hasLock || store.lock.State != "locked" {
		t.Fatalf("expected stale locked snapshot to remain after DB failure, got hasLock=%v lock=%+v", store.hasLock, store.lock)
	}

	// 3. DB recovers on subsequent daytime tick (08:00): stale night snapshot must be cleaned up.
	store.failSetChatLock = false
	svc.nightJobs(context.Background(), cstUnix(9))
	if store.hasLock {
		t.Fatalf("expected stale night snapshot to be cleaned up when chat is already unlocked, got %+v", store.lock)
	}
	if store.nightActive {
		t.Fatal("expected nightActive to be cleared after stale snapshot cleanup")
	}

	// 4. Night 2 arrives (23:00): must lock normally instead of skipping!
	svc.nightJobs(context.Background(), cstUnix(23))
	if *canSend {
		t.Fatal("expected night 2 to lock chat after stale snapshot cleanup")
	}
	if !store.hasLock || store.lock.State != "locked" || !store.nightActive {
		t.Fatalf("expected clean night 2 lock, hasLock=%v lock=%+v nightActive=%v", store.hasLock, store.lock, store.nightActive)
	}
}

func TestNightLockStillProtectsManualLock(t *testing.T) {
	store := &fakeNightStore{
		groupID:      -1001234567890,
		nightEnabled: true,
		nightStart:   23,
		nightEnd:     7,
	}
	svc, canSend, cleanup := newFakeTelegramService(t, store, true)
	defer cleanup()

	// Admin runs /lockall manually.
	applied, _, err := svc.applyChatLock(context.Background(), store.groupID, 999, true, "manual")
	if err != nil || !applied || *canSend {
		t.Fatalf("expected manual lock to succeed, applied=%v err=%v canSend=%v", applied, err, *canSend)
	}

	// Night enters and morning exits: manual lock must remain untouched.
	svc.nightJobs(context.Background(), cstUnix(23))
	svc.nightJobs(context.Background(), cstUnix(8))
	if *canSend {
		t.Fatal("night mode must not unlock a manual /lockall")
	}
	if !store.hasLock || store.lock.Source != "manual" {
		t.Fatalf("expected manual lock snapshot to remain intact, got hasLock=%v lock=%+v", store.hasLock, store.lock)
	}
}
