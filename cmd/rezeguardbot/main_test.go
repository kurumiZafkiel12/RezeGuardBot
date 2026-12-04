package main

import (
	"errors"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"github.com/mymmrac/telego"
)

func TestWebhook(t *testing.T) {
	for _, tc := range []struct {
		name, method, path, secret, body string
		status                           int
	}{
		{"readiness", "GET", "/healthz", "", "", 204},
		{"other route", "POST", "/missing", "mockSecret", "", 404},
		{"method", "GET", "/hook", "mockSecret", "", 405},
		{"missing secret", "POST", "/hook", "", `{"update_id":1}`, 401},
		{"wrong secret", "POST", "/hook", "incorrect", `{"update_id":1}`, 401},
		{"trailing payload", "POST", "/hook", "mockSecret", `{"update_id":1}{}`, 400},
		{"zero update", "POST", "/hook", "mockSecret", `{}`, 400},
		{"valid update", "POST", "/hook", "mockSecret", `{"update_id":1}`, 204},
		{"retry", "POST", "/hook", "mockSecret", `{"update_id":2}`, 503},
	} {
		t.Run(tc.name, func(t *testing.T) {
			calls := 0
			handler := webhookHandler("/hook", "mockSecret", func(_ *http.Request, update telego.Update) error {
				calls++
				if update.UpdateID == 2 {
					return errors.New("storage temporarily unavailable")
				}
				return nil
			})
			request := httptest.NewRequest(tc.method, tc.path, strings.NewReader(tc.body))
			request.Header.Set("X-Telegram-Bot-Api-Secret-Token", tc.secret)
			response := httptest.NewRecorder()
			handler.ServeHTTP(response, request)
			if response.Code != tc.status {
				t.Fatalf("HTTP %d, want %d", response.Code, tc.status)
			}
			want := 0
			if tc.name == "valid update" || tc.name == "retry" {
				want = 1
			}
			if calls != want {
				t.Fatalf("dispatch calls %d, want %d", calls, want)
			}
		})
	}
}
