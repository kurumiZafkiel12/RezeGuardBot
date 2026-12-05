package storage

import (
	"context"
	"database/sql"
	"errors"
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
}

type NightGroup struct {
	GroupID      int64
	NightEnabled bool
	NightStart   int
	NightEnd     int
	NightActive  bool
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
		night_active BOOLEAN NOT NULL DEFAULT FALSE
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
		newbie_minutes,warn_limit,warn_action,night_enabled,night_start,night_end,night_active
		FROM group_advanced_guard WHERE group_id=?`, group).Scan(
		&g.BuiltinAds, &g.BuiltinAction, &g.LockForward, &g.LockMedia, &g.LockLink,
		&g.NewbieMinutes, &g.WarnLimit, &g.WarnAction, &g.NightEnabled, &g.NightStart, &g.NightEnd, &g.NightActive,
	)
	if errors.Is(err, sql.ErrNoRows) {
		return g, nil
	}
	if g.WarnLimit < 2 || g.WarnLimit > 10 {
		g.WarnLimit = 3
	}
	if g.BuiltinAction != "delete" && g.BuiltinAction != "mute" && g.BuiltinAction != "ban" {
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
	if g.BuiltinAction != "delete" && g.BuiltinAction != "mute" && g.BuiltinAction != "ban" {
		g.BuiltinAction = "delete"
	}
	if g.WarnAction != "mute" && g.WarnAction != "ban" {
		g.WarnAction = "mute"
	}
	_, err := m.DB.ExecContext(ctx, `INSERT INTO group_advanced_guard(
		group_id,builtin_ads,builtin_action,lock_forward,lock_media,lock_link,
		newbie_minutes,warn_limit,warn_action,night_enabled,night_start,night_end,night_active
	) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE
		builtin_ads=VALUES(builtin_ads),builtin_action=VALUES(builtin_action),
		lock_forward=VALUES(lock_forward),lock_media=VALUES(lock_media),lock_link=VALUES(lock_link),
		newbie_minutes=VALUES(newbie_minutes),warn_limit=VALUES(warn_limit),warn_action=VALUES(warn_action),
		night_enabled=VALUES(night_enabled),night_start=VALUES(night_start),night_end=VALUES(night_end)`,
		group, g.BuiltinAds, g.BuiltinAction, g.LockForward, g.LockMedia, g.LockLink,
		g.NewbieMinutes, g.WarnLimit, g.WarnAction, g.NightEnabled, g.NightStart, g.NightEnd, g.NightActive)
	return err
}

func (m MySQL) NightGroups(ctx context.Context) ([]NightGroup, error) {
	rows, err := m.DB.QueryContext(ctx, `SELECT group_id,night_enabled,night_start,night_end,night_active
		FROM group_advanced_guard WHERE night_enabled=TRUE OR night_active=TRUE LIMIT 100`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var list []NightGroup
	for rows.Next() {
		var item NightGroup
		if err := rows.Scan(&item.GroupID, &item.NightEnabled, &item.NightStart, &item.NightEnd, &item.NightActive); err != nil {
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
