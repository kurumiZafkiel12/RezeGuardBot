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

func TestOrdinaryVerificationModes(t *testing.T) {
	for _, mode := range []string{"compute", "emoji", "joinChannel"} {
		if !isOrdinaryMode(mode) {
			t.Fatalf("expected %s to be ordinary 90s mode", mode)
		}
	}
	for _, mode := range []string{"highDefense", "off", ""} {
		if isOrdinaryMode(mode) {
			t.Fatalf("did not expect %s to be ordinary 90s mode", mode)
		}
	}
}

func TestTrustAndDryRunPermissions(t *testing.T) {
	restrictAdmin := &telego.ChatMemberAdministrator{CanRestrictMembers: true}
	deleteOnlyAdmin := &telego.ChatMemberAdministrator{CanDeleteMessages: true}
	for _, cmd := range []string{"/trust", "/untrust", "/dryrun"} {
		if !permitted(restrictAdmin, cmd) {
			t.Fatalf("expected restrict admin to be permitted for %s", cmd)
		}
		if permitted(deleteOnlyAdmin, cmd) {
			t.Fatalf("did not expect delete-only admin to be permitted for %s", cmd)
		}
	}
}
