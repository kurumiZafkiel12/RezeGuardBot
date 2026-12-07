package storage

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"strconv"
	"time"
)

type AdvancedGuard struct {
	BuiltinAds    bool
	BuiltinAction string
	LockForward   bool
	LockMedia     bool
	LockLink      bool
	NewbieMinutes int
	WarnLimit     int
	WarnAction    string
	NightEnabled  bool
	NightStart    int
	NightEnd      int
	NightActive   bool
	HybridModes   string
	VerifyInDM    bool
	AutoWarn      bool
}

type NightGroup struct {
	GroupID      int64
	NightEnabled bool
	NightStart   int
	NightEnd     int
	NightActive  bool
	HasNightLock bool
}

var advancedSchema = []string{
	`CREATE TABLE IF NOT EXISTS group_advanced_guard(
		group_id BIGINT PRIMARY KEY,
		builtin_ads BOOLEAN NOT NULL DEFAULT FALSE,
		builtin_action VARCHAR(12) NOT NULL DEFAULT 'delete',
		lock_forward BOOLEAN NOT NULL DEFAULT FALSE,
		lock_media BOOLEAN NOT NULL DEFAULT FALSE,
		lock_link BOOLEAN NOT NULL DEFAULT FALSE,
		newbie_minutes INT NOT NULL DEFAULT 0,
		warn_limit INT NOT NULL DEFAULT 3,
		warn_action VARCHAR(12) NOT NULL DEFAULT 'mute',
		night_enabled BOOLEAN NOT NULL DEFAULT FALSE,
		night_start INT NOT NULL DEFAULT 23,
		night_end INT NOT NULL DEFAULT 7,
		night_active BOOLEAN NOT NULL DEFAULT FALSE,
		hybrid_modes VARCHAR(128) NOT NULL DEFAULT '',
		verify_in_dm BOOLEAN NOT NULL DEFAULT FALSE,
		auto_warn BOOLEAN NOT NULL DEFAULT FALSE
	) ENGINE=InnoDB`,
	`CREATE TABLE IF NOT EXISTS group_member_warns(
		group_id BIGINT NOT NULL,
		user_id BIGINT NOT NULL,
		count INT NOT NULL DEFAULT 0,
		updated_at BIGINT NOT NULL DEFAULT 0,
		PRIMARY KEY(group_id,user_id)
	) ENGINE=InnoDB`,
}

func defaultAdvancedGuard() AdvancedGuard {
	return AdvancedGuard{
		BuiltinAction: "delete",
		WarnLimit:     3,
		WarnAction:    "mute",
		NightStart:    23,
		NightEnd:      7,
	}
}

func (m MySQL) AdvancedGuard(ctx context.Context, group int64) (AdvancedGuard, error) {
	g := defaultAdvancedGuard()
	err := m.DB.QueryRowContext(ctx, `SELECT builtin_ads,builtin_action,lock_forward,lock_media,lock_link,
		newbie_minutes,warn_limit,warn_action,night_enabled,night_start,night_end,night_active,COALESCE(hybrid_modes,''),COALESCE(verify_in_dm,FALSE),COALESCE(auto_warn,FALSE)
		FROM group_advanced_guard WHERE group_id=?`, group).Scan(
		&g.BuiltinAds, &g.BuiltinAction, &g.LockForward, &g.LockMedia, &g.LockLink,
		&g.NewbieMinutes, &g.WarnLimit, &g.WarnAction, &g.NightEnabled, &g.NightStart, &g.NightEnd, &g.NightActive, &g.HybridModes, &g.VerifyInDM, &g.AutoWarn,
	)
	if errors.Is(err, sql.ErrNoRows) {
		return g, nil
	}
	if g.WarnLimit < 2 || g.WarnLimit > 10 {
		g.WarnLimit = 3
	}
	if g.BuiltinAction != "delete" && g.BuiltinAction != "warn" && g.BuiltinAction != "mute" && g.BuiltinAction != "ban" {
		g.BuiltinAction = "delete"
	}
	if g.WarnAction != "mute" && g.WarnAction != "ban" {
		g.WarnAction = "mute"
	}
	return g, err
}

func (m MySQL) SaveAdvancedGuard(ctx context.Context, group int64, g AdvancedGuard) error {
	if g.WarnLimit < 2 || g.WarnLimit > 10 {
		g.WarnLimit = 3
	}
	if g.BuiltinAction != "delete" && g.BuiltinAction != "warn" && g.BuiltinAction != "mute" && g.BuiltinAction != "ban" {
		g.BuiltinAction = "delete"
	}
	if g.WarnAction != "mute" && g.WarnAction != "ban" {
		g.WarnAction = "mute"
	}
	_, err := m.DB.ExecContext(ctx, `INSERT INTO group_advanced_guard(
		group_id,builtin_ads,builtin_action,lock_forward,lock_media,lock_link,
		newbie_minutes,warn_limit,warn_action,night_enabled,night_start,night_end,night_active,hybrid_modes,verify_in_dm,auto_warn
	) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE
		builtin_ads=VALUES(builtin_ads),builtin_action=VALUES(builtin_action),
		lock_forward=VALUES(lock_forward),lock_media=VALUES(lock_media),lock_link=VALUES(lock_link),
		newbie_minutes=VALUES(newbie_minutes),warn_limit=VALUES(warn_limit),warn_action=VALUES(warn_action),
		night_enabled=VALUES(night_enabled),night_start=VALUES(night_start),night_end=VALUES(night_end),
		hybrid_modes=VALUES(hybrid_modes),verify_in_dm=VALUES(verify_in_dm),auto_warn=VALUES(auto_warn)`,
		group, g.BuiltinAds, g.BuiltinAction, g.LockForward, g.LockMedia, g.LockLink,
		g.NewbieMinutes, g.WarnLimit, g.WarnAction, g.NightEnabled, g.NightStart, g.NightEnd, g.NightActive, clip(g.HybridModes, 128), g.VerifyInDM, g.AutoWarn)
	return err
}

func (m MySQL) NightGroups(ctx context.Context, afterID int64, limit int) ([]NightGroup, error) {
	if limit <= 0 || limit > 200 {
		limit = 100
	}
	rows, err := m.DB.QueryContext(ctx, `SELECT g.group_id,g.night_enabled,g.night_start,g.night_end,
		(g.night_active OR (COALESCE(l.source,'')='night' AND COALESCE(l.state,'')='locked')),
		(COALESCE(l.source,'')='night')
		FROM group_advanced_guard g
		LEFT JOIN group_p0_chat_lock l ON l.group_id=g.group_id
		WHERE (g.night_enabled=TRUE OR g.night_active=TRUE OR COALESCE(l.source,'')='night') AND g.group_id>?
		ORDER BY g.group_id ASC LIMIT ?`, afterID, limit)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var list []NightGroup
	for rows.Next() {
		var item NightGroup
		if err := rows.Scan(&item.GroupID, &item.NightEnabled, &item.NightStart, &item.NightEnd, &item.NightActive, &item.HasNightLock); err != nil {
			return nil, err
		}
		list = append(list, item)
	}
	return list, rows.Err()
}

func (m MySQL) SetNightActive(ctx context.Context, group int64, active bool) error {
	_, err := m.DB.ExecContext(ctx, "UPDATE group_advanced_guard SET night_active=? WHERE group_id=?", active, group)
	return err
}

func (m MySQL) AddWarn(ctx context.Context, group, user int64) (int, error) {
	now := time.Now().Unix()
	if _, err := m.DB.ExecContext(ctx, `INSERT INTO group_member_warns(group_id,user_id,count,updated_at)
		VALUES(?,?,1,?) ON DUPLICATE KEY UPDATE count=count+1,updated_at=?`, group, user, now, now); err != nil {
		return 0, err
	}
	return m.Warns(ctx, group, user)
}

func (m MySQL) DecWarn(ctx context.Context, group, user int64) (int, error) {
	now := time.Now().Unix()
	if _, err := m.DB.ExecContext(ctx, `UPDATE group_member_warns SET count=IF(count>0,count-1,0),updated_at=?
		WHERE group_id=? AND user_id=?`, now, group, user); err != nil {
		return 0, err
	}
	return m.Warns(ctx, group, user)
}

func (m MySQL) ResetWarn(ctx context.Context, group, user int64) error {
	_, err := m.DB.ExecContext(ctx, "DELETE FROM group_member_warns WHERE group_id=? AND user_id=?", group, user)
	return err
}

func (m MySQL) Warns(ctx context.Context, group, user int64) (int, error) {
	var count int
	err := m.DB.QueryRowContext(ctx, "SELECT count FROM group_member_warns WHERE group_id=? AND user_id=?", group, user).Scan(&count)
	if errors.Is(err, sql.ErrNoRows) {
		return 0, nil
	}
	return count, err
}

func (m MySQL) MemberJoinedAt(ctx context.Context, group, user int64) (int64, error) {
	var raw string
	err := m.DB.QueryRowContext(ctx, "SELECT COALESCE(joinTimestamp,'') FROM botrecord WHERE groupId=? AND userId=? ORDER BY rid DESC LIMIT 1",
		groupKey(group), groupKey(user)).Scan(&raw)
	if errors.Is(err, sql.ErrNoRows) || raw == "" {
		return 0, nil
	}
	if err != nil {
		return 0, err
	}
	ts, err := strconv.ParseInt(raw, 10, 64)
	if err != nil || ts <= 0 {
		return 0, nil
	}
	if ts > 1_000_000_000_000 {
		ts /= 1000
	}
	return ts, nil
}

type CopyConfigData struct {
	TargetName string
	VerifyMode string
	Files      string
	Slow       int
	Cleanup    string
	Content    ContentPolicy
	Guard      AdvancedGuard
	Rules      []TextRule
	Actor      int64
	SourceID   int64
}

func (m MySQL) CopyGroupConfig(ctx context.Context, target int64, data CopyConfigData) (int, error) {
	tx, err := m.DB.BeginTx(ctx, nil)
	if err != nil {
		return 0, err
	}
	defer tx.Rollback()

	name := clip(data.TargetName, 50)
	if data.VerifyMode == "off" {
		if _, err := tx.ExecContext(ctx, "INSERT INTO groupinfo(groupId,groupName,intoGroupCheckFlag) VALUES(?,?,'close') ON DUPLICATE KEY UPDATE intoGroupCheckFlag='close'",
			groupKey(target), name); err != nil {
			return 0, err
		}
	} else {
		if _, err := tx.ExecContext(ctx, "INSERT INTO groupinfo(groupId,groupName,captchaMode,intoGroupCheckFlag) VALUES(?,?,?,'open') ON DUPLICATE KEY UPDATE captchaMode=?,intoGroupCheckFlag='open'",
			groupKey(target), name, data.VerifyMode, data.VerifyMode); err != nil {
			return 0, err
		}
	}
	if _, err := tx.ExecContext(ctx, "INSERT INTO groupinfo(groupId,groupName,clearInfoFlag) VALUES(?,?,?) ON DUPLICATE KEY UPDATE clearInfoFlag=?",
		groupKey(target), name, data.Cleanup, data.Cleanup); err != nil {
		return 0, err
	}
	files := data.Files
	if files == "" {
		files = "off"
	}
	if _, err := tx.ExecContext(ctx, "INSERT INTO group_p0_controls(group_id,file_mode,slow_seconds) VALUES(?,?,?) ON DUPLICATE KEY UPDATE file_mode=?,slow_revision=IF(slow_seconds<>?,slow_revision+1,slow_revision),slow_seconds=?",
		target, files, data.Slow, files, data.Slow, data.Slow); err != nil {
		return 0, err
	}
	if _, err := tx.ExecContext(ctx, "INSERT INTO governance_content(group_id,links,matrix,scripts,domains) VALUES(?,?,?,?,?) ON DUPLICATE KEY UPDATE links=VALUES(links),matrix=VALUES(matrix),scripts=VALUES(scripts),domains=VALUES(domains)",
		target, data.Content.Links, data.Content.Matrix, data.Content.Scripts, data.Content.Domains); err != nil {
		return 0, err
	}
	if data.Content.MatrixRaid {
		if _, err := tx.ExecContext(ctx, "INSERT IGNORE INTO governance_matrix_raid(group_id) VALUES(?)", target); err != nil {
			return 0, err
		}
	} else {
		if _, err := tx.ExecContext(ctx, "DELETE FROM governance_matrix_raid WHERE group_id=?", target); err != nil {
			return 0, err
		}
	}
	g := data.Guard
	if g.WarnLimit < 2 || g.WarnLimit > 10 {
		g.WarnLimit = 3
	}
	if g.BuiltinAction != "delete" && g.BuiltinAction != "warn" && g.BuiltinAction != "mute" && g.BuiltinAction != "ban" {
		g.BuiltinAction = "delete"
	}
	if g.WarnAction != "mute" && g.WarnAction != "ban" {
		g.WarnAction = "mute"
	}
	if _, err := tx.ExecContext(ctx, `INSERT INTO group_advanced_guard(
		group_id,builtin_ads,builtin_action,lock_forward,lock_media,lock_link,
		newbie_minutes,warn_limit,warn_action,night_enabled,night_start,night_end,night_active,hybrid_modes,verify_in_dm,auto_warn
	) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,FALSE,?,?,?) ON DUPLICATE KEY UPDATE
		builtin_ads=VALUES(builtin_ads),builtin_action=VALUES(builtin_action),
		lock_forward=VALUES(lock_forward),lock_media=VALUES(lock_media),lock_link=VALUES(lock_link),
		newbie_minutes=VALUES(newbie_minutes),warn_limit=VALUES(warn_limit),warn_action=VALUES(warn_action),
		night_enabled=VALUES(night_enabled),night_start=VALUES(night_start),night_end=VALUES(night_end),
		hybrid_modes=VALUES(hybrid_modes),verify_in_dm=VALUES(verify_in_dm),auto_warn=VALUES(auto_warn)`,
		target, g.BuiltinAds, g.BuiltinAction, g.LockForward, g.LockMedia, g.LockLink,
		g.NewbieMinutes, g.WarnLimit, g.WarnAction, g.NightEnabled, g.NightStart, g.NightEnd, clip(g.HybridModes, 128), g.VerifyInDM, g.AutoWarn); err != nil {
		return 0, err
	}
	copied := 0
	for _, r := range data.Rules {
		res, err := tx.ExecContext(ctx, "INSERT IGNORE INTO moderation_rule(group_id,kind,value) SELECT ?,?,? WHERE (SELECT COUNT(*) FROM moderation_rule WHERE group_id=?)<30",
			target, r.Kind, r.Value, target)
		if err != nil {
			return 0, err
		}
		if n, err := res.RowsAffected(); err == nil {
			copied += int(n)
		}
	}
	if err := audit(ctx, tx, target, data.Actor, "GO_COPYCFG", fmt.Sprintf("from=%d rules=%d", data.SourceID, copied)); err != nil {
		return 0, err
	}
	return copied, tx.Commit()
}

func (m MySQL) PendingAppeals(ctx context.Context, group int64, limit int) ([]Case, error) {
	if limit <= 0 || limit > 30 {
		limit = 10
	}
	rows, err := m.DB.QueryContext(ctx, "SELECT "+caseFields+" FROM reze_case WHERE group_id=? AND state='appealed' ORDER BY created_at ASC,id ASC LIMIT ?", group, limit)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var list []Case
	for rows.Next() {
		c, err := readCase(rows)
		if err != nil {
			return nil, err
		}
		list = append(list, c)
	}
	return list, rows.Err()
}

func (m MySQL) PendingReports(ctx context.Context, group int64, limit int) ([]Report, error) {
	if limit <= 0 || limit > 30 {
		limit = 10
	}
	rows, err := m.DB.QueryContext(ctx, "SELECT id,group_id,COALESCE(target_id,0),message_id,state FROM moderator_report WHERE group_id=? AND state='pending' ORDER BY created_at ASC,id ASC LIMIT ?", group, limit)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var list []Report
	for rows.Next() {
		var r Report
		if err := rows.Scan(&r.ID, &r.Group, &r.Target, &r.Message, &r.State); err != nil {
			return nil, err
		}
		list = append(list, r)
	}
	return list, rows.Err()
}

func (m MySQL) UserCases(ctx context.Context, user int64, limit int) ([]Case, error) {
	if limit <= 0 || limit > 20 {
		limit = 6
	}
	rows, err := m.DB.QueryContext(ctx, "SELECT "+caseFields+" FROM reze_case WHERE user_id=? ORDER BY id DESC LIMIT ?", user, limit)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var list []Case
	for rows.Next() {
		c, err := readCase(rows)
		if err != nil {
			return nil, err
		}
		list = append(list, c)
	}
	return list, rows.Err()
}

func (m MySQL) RegisterNoticeCard(ctx context.Context, caseID, chatID int64, event string, messageID int) error {
	_, err := m.DB.ExecContext(ctx, `INSERT INTO reze_notice(case_id,chat_id,event,body,next_at,tries,state,message_id)
		VALUES(?,?,?,'',0,1,'sent',?) ON DUPLICATE KEY UPDATE state='sent',message_id=VALUES(message_id)`,
		caseID, chatID, event, messageID)
	return err
}
