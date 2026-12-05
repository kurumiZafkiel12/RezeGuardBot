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

type GroupItem struct {
	ID   int64
	Name string
}

type Verification struct {
	ID, Group, User, Joined, Deadline, MuteUntil int64
	Mode, Name, State                            string
	Answer, Prompt, Entry                        int
}

type Case struct {
	ID, Group, User, Until, Created int64
	Actor                           int64
	Source, Kind, Reason, Name      string
	State                           string
}

type Notice struct {
	ID, Case, Chat int64
	Event, Text    string
	Tries          int
}

type NoticeCard struct {
	Chat    int64
	Message int
}

type Repository interface {
	TextRules(context.Context, int64) (TextRules, error)
	SetTextRule(context.Context, int64, TextRule, string) error
	EnqueueEntry(context.Context, int, Entry) error
	Entry(context.Context, int64) (Entry, error)
	LatestEntry(context.Context, Entry) (int64, error)
	DueEntries(context.Context, int64) ([]Entry, error)
	PendingEntries(context.Context, int64, int) ([]Entry, error)
	SetEntry(context.Context, Entry, string, int64, int) error
	ScreenEntry(context.Context, int64, int64) (bool, string, error)
	RecordRemoval(context.Context, int64, int64, int64, int64, int64) error
	DueAlerts(context.Context, int64) ([]RemovalAlert, error)
	FinishAlert(context.Context, RemovalAlert, int64) error
	Community(context.Context, int64) (Community, error)
	SetCommunity(context.Context, int64, string, any, int) error
	Resource(context.Context, int64, string) (Resource, error)
	Resources(context.Context, int64) ([]string, error)
	SetResource(context.Context, int64, string, *Resource) error
	Timed(context.Context, int64) ([]TimedMessage, error)
	TrackTimed(context.Context, int64, int, int64, bool) error
	FinishTimed(context.Context, TimedMessage, int64) error
	KnownMembers(context.Context, int64) ([]int64, error)
	ReportEnabled(context.Context, int64) (bool, error)
	OpenReport(context.Context, Report, int64, string, []int64) error
	Report(context.Context, int64) (Report, error)
	IsReportCard(context.Context, int64, int64, int) (bool, error)
	ResolveReport(context.Context, Report, int64, string) error
	ContentPolicy(context.Context, int64) (ContentPolicy, error)
	MatrixRaid(context.Context, int64, int64) (bool, error)
	ActiveRaid(context.Context, int64) (int64, error)
	RememberGroupMember(context.Context, int64, int64, int64) error
	SetContentOption(context.Context, int64, string, any) error
	SetLogChannel(context.Context, int64, int64) error
	PendingAudit(context.Context, int64) ([]AuditDelivery, error)
	ClaimAudit(context.Context, AuditDelivery, int64) (bool, error)
	FinishAudit(context.Context, AuditDelivery, int) error
	IsAuditCard(context.Context, int64, int64, int) (bool, error)
	DueBans(context.Context, int64) ([]Case, error)
	ResolveSanction(context.Context, Case, string, string) error
	DueLegacyBans(context.Context, int64) ([]LegacySanction, error)
	MatchLegacyBan(context.Context, LegacySanction) (bool, error)
	ForgetLegacyBan(context.Context, LegacySanction) error
	Controls(context.Context, int64) (Controls, error)
	SetControls(context.Context, int64, string, int) error
	BlockedSticker(context.Context, int64, string) (bool, error)
	SetSticker(context.Context, int64, string, bool) error
	ReadChatLock(context.Context, int64) (ChatLock, error)
	BeginChatLock(context.Context, int64, []byte, string) error
	SetChatLock(context.Context, int64, string, string) error
	AuditAction(context.Context, int64, int64, string, string) error
	Profile(context.Context, int64, int64) (Profile, error)
	SetGroupOption(context.Context, int64, string, string, string) error
	UpsertGroup(context.Context, int64, string) error
	Groups(context.Context) ([]GroupItem, error)
	Group(context.Context, int64) (Group, error)
	Trusted(context.Context, int64, int64) (bool, error)
	SetTrusted(context.Context, int64, int64, bool) error
	DryRun(context.Context, int64) (bool, error)
	SetDryRun(context.Context, int64, bool) error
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
	Keypad(context.Context, int64) (string, int, error)
	SetKeypad(context.Context, int64, string, int) error
	BeginTimeout(context.Context, int64) error
	BeginVerificationRelease(context.Context, int64, int64) error
	FinishVerification(context.Context, int64, string) error
	Penalize(context.Context, Case, int64, string) (Case, error)
	ReserveSanction(context.Context, Case) (Case, error)
	ConfirmSanction(context.Context, Case, string) error
	CurrentSanction(context.Context, int64, int64) (Case, error)
	StartApproval(context.Context, Case, int64) error
	Case(context.Context, int64) (Case, error)
	LatestCase(context.Context, int64, int64) (int64, error)
	Supersede(context.Context, int64, int64, int64) error
	OpenAppeal(context.Context, Case, int64, []int64, string) error
	IsAppealCard(context.Context, int64, int64, int) (bool, error)
	AppealCards(context.Context, int64) ([]NoticeCard, error)
	PenaltyCards(context.Context, int64) ([]NoticeCard, error)
	Decide(context.Context, Case, int64, bool, string) error
	Notices(context.Context, int64) ([]Notice, error)
	ClaimNotice(context.Context, Notice, int64) (bool, error)
	FinishNotice(context.Context, Notice, int64, int) error
	AdvancedGuard(context.Context, int64) (AdvancedGuard, error)
	SaveAdvancedGuard(context.Context, int64, AdvancedGuard) error
	NightGroups(context.Context, int64, int) ([]NightGroup, error)
	SetNightActive(context.Context, int64, bool) error
	AddWarn(context.Context, int64, int64) (int, error)
	DecWarn(context.Context, int64, int64) (int, error)
	ResetWarn(context.Context, int64, int64) error
	Warns(context.Context, int64, int64) (int, error)
	MemberJoinedAt(context.Context, int64, int64) (int64, error)
	CopyGroupConfig(context.Context, int64, CopyConfigData) (int, error)
	PendingAppeals(context.Context, int64, int) ([]Case, error)
	PendingReports(context.Context, int64, int) ([]Report, error)
	UserCases(context.Context, int64, int) ([]Case, error)
	RegisterNoticeCard(context.Context, int64, int64, string, int) error
}

type Sessions interface {
	Matrix(context.Context, string, int64, int) ([]MatrixHit, error)
	LegacyCaptcha(context.Context, int64, int64) (int, int, error)
	Claim(context.Context, string, time.Duration) (bool, error)
	Slow(context.Context, string, string, time.Duration) (bool, error)
}
