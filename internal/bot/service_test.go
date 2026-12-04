package bot

import (
	"testing"
	"time"

	"github.com/kurumiZafkiel12/RezeGuardBot/internal/storage"
	"github.com/mymmrac/telego"
)

func TestVerificationWindowsRoundUp(t *testing.T) {
	for _, window := range []time.Duration{ordinaryWindow, highChallenge, highRestriction} {
		start := time.Now()
		actual := time.Unix(deadline(window), 0).Sub(start)
		if actual < window || actual > window+2*time.Second {
			t.Fatalf("window %s became %s", window, actual)
		}
	}
}

func TestAppealRestrictionIdentity(t *testing.T) {
	mute := storage.Case{Kind: "mute", Until: 500}
	ban := storage.Case{Kind: "ban"}
	t.Run("matching temporary mute", func(t *testing.T) {
		if !owns(mute, &telego.ChatMemberRestricted{IsMember: true, UntilDate: 500}) {
			t.Fatal("matching mute must be actionable")
		}
	})
	t.Run("replacement permanent mute", func(t *testing.T) {
		if owns(mute, &telego.ChatMemberRestricted{IsMember: true}) {
			t.Fatal("would clear a replacement permanent mute")
		}
	})
	t.Run("replacement permanent ban", func(t *testing.T) {
		if owns(mute, &telego.ChatMemberBanned{}) {
			t.Fatal("would clear a replacement ban")
		}
	})
	t.Run("matching ban", func(t *testing.T) {
		if !owns(ban, &telego.ChatMemberBanned{}) {
			t.Fatal("matching ban must be actionable")
		}
	})
}
