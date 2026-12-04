package storage

import (
	"context"
	"errors"
	"time"
)

var ErrStale = errors.New("record is no longer actionable")

type Group struct {
	Name, Mode string
	Verify     bool
}

type Verification struct {
	ID, Group, User, Joined, Deadline, MuteUntil int64
	Mode, Name, State                            string
	Answer, Prompt, Entry                        int
}

type Case struct {
	ID, Group, User, Until, Created int64
	Source, Kind, Reason, Name      string
	State                           string
}

type Notice struct {
	ID, Case, Chat int64
	Event, Text    string
	Tries          int
}

type Repository interface {
	Group(context.Context, int64) (Group, error)
	Trusted(context.Context, int64, int64) (bool, error)
	DryRun(context.Context, int64) (bool, error)
	AdMatch(context.Context, int64, string, bool) (string, string, error)
	RememberPrivate(context.Context, int64) error
	CanNotify(context.Context, int64) (bool, error)
	LogChannel(context.Context, int64) (int64, error)
	Begin(context.Context, Verification) (Verification, bool, error)
	Verification(context.Context, int64) (Verification, error)
	Active(context.Context, int64, int64) (Verification, error)
	Due(context.Context, int64) ([]Verification, error)
	SavePrompt(context.Context, int64, int) error
	SaveEntry(context.Context, int64, int) error
	SaveChallenge(context.Context, int64, int, int, int64) error
	BeginTimeout(context.Context, int64) error
	FinishVerification(context.Context, int64, string) error
	Penalize(context.Context, Case, int64, string) (Case, error)
	Case(context.Context, int64) (Case, error)
	LatestCase(context.Context, int64, int64) (int64, error)
	Supersede(context.Context, int64, int64, int64) error
	OpenAppeal(context.Context, Case, int64, []int64, string) error
	IsAppealCard(context.Context, int64, int64, int) (bool, error)
	Decide(context.Context, Case, int64, bool, string) error
	Notices(context.Context, int64) ([]Notice, error)
	ClaimNotice(context.Context, Notice, int64) (bool, error)
	FinishNotice(context.Context, Notice, int64, int) error
}

type Sessions interface {
	LegacyCaptcha(context.Context, int64, int64) (int, int, error)
	Claim(context.Context, string, time.Duration) (bool, error)
}
