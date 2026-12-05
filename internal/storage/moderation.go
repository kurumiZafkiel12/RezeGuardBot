package storage

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
)

type Controls struct {
	Files    string
	Slow     int
	Revision int64
	Cleanup  bool
}
type Profile struct {
	Joined            string
	Violations, Flood int
	Trusted, Banned   bool
	Audit             []string
}
type ChatLock struct {
	Permissions []byte
	State       string
	Source      string
}

var moderationSchema = []string{
	`CREATE TABLE IF NOT EXISTS group_p0_controls(group_id BIGINT PRIMARY KEY,file_mode VARCHAR(12) NOT NULL DEFAULT 'off',slow_seconds INT NOT NULL DEFAULT 0,slow_revision BIGINT NOT NULL DEFAULT 0) ENGINE=InnoDB`,
	`CREATE TABLE IF NOT EXISTS group_blocked_sticker_sets(group_id BIGINT NOT NULL,set_name VARCHAR(128) NOT NULL,PRIMARY KEY(group_id,set_name)) ENGINE=InnoDB`,
	`CREATE TABLE IF NOT EXISTS group_p0_chat_lock(group_id BIGINT PRIMARY KEY,previous_permissions TEXT NOT NULL,state VARCHAR(16) NOT NULL,source VARCHAR(16) NOT NULL DEFAULT 'manual') ENGINE=InnoDB`,
	`CREATE TABLE IF NOT EXISTS governance_feed(group_id BIGINT PRIMARY KEY,channel_id BIGINT NOT NULL,cursor_id BIGINT NOT NULL DEFAULT 0) ENGINE=InnoDB`,
	`CREATE TABLE IF NOT EXISTS group_trusted_users(group_id BIGINT NOT NULL,user_id BIGINT NOT NULL,PRIMARY KEY(group_id,user_id)) ENGINE=InnoDB`,
	`CREATE TABLE IF NOT EXISTS group_moderation_dry_run(group_id BIGINT PRIMARY KEY) ENGINE=InnoDB`,
}

func (m MySQL) SetGroupOption(ctx context.Context, group int64, name, option, value string) error {
	name = clip(name, 50)
	var assign string
	switch option {
	case "cleanup":
		assign = "clearInfoFlag"
	case "reports":
		assign = "reportFlag"
	case "verification":
		if value == "off" {
			_, err := m.DB.ExecContext(ctx, "UPDATE groupinfo SET intoGroupCheckFlag='close' WHERE groupId=?", groupKey(group))
			return err
		}
		_, err := m.DB.ExecContext(ctx, "INSERT INTO groupinfo(groupId,groupName,captchaMode,intoGroupCheckFlag) VALUES(?,?,?,'open') ON DUPLICATE KEY UPDATE captchaMode=?,intoGroupCheckFlag='open'", groupKey(group), name, value, value)
		return err
	default:
		return errors.New("invalid group option")
	}
	_, err := m.DB.ExecContext(ctx, "INSERT INTO groupinfo(groupId,groupName,"+assign+") VALUES(?,?,?) ON DUPLICATE KEY UPDATE "+assign+"=?", groupKey(group), name, value, value)
	return err
}

func (m MySQL) UpsertGroup(ctx context.Context, group int64, name string) error {
	name = clip(name, 50)
	_, err := m.DB.ExecContext(ctx, "INSERT INTO groupinfo(groupId,groupName) VALUES(?,?) ON DUPLICATE KEY UPDATE groupName=IF(?<>'',?,groupName)",
		groupKey(group), name, name, name)
	return err
}

func (m MySQL) Groups(ctx context.Context) ([]GroupItem, error) {
	rows, err := m.DB.QueryContext(ctx, "SELECT groupId,COALESCE(groupName,'') FROM groupinfo ORDER BY groupId DESC LIMIT 500")
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var items []GroupItem
	for rows.Next() {
		var rawID, name string
		if err := rows.Scan(&rawID, &name); err != nil {
			return nil, err
		}
		var id int64
		if _, err := fmt.Sscan(rawID, &id); err != nil || id >= 0 {
			continue
		}
		items = append(items, GroupItem{ID: id, Name: name})
	}
	return items, rows.Err()
}

func (m MySQL) Controls(ctx context.Context, group int64) (Controls, error) {
	var c Controls
	err := m.DB.QueryRowContext(ctx, `SELECT COALESCE(c.file_mode,'off'),COALESCE(c.slow_seconds,0),COALESCE(c.slow_revision,0),
		COALESCE((SELECT clearInfoFlag='open' FROM groupinfo WHERE groupId=? LIMIT 1),0)
		FROM (SELECT ? AS group_id) AS group_key LEFT JOIN group_p0_controls c ON c.group_id=group_key.group_id`,
		groupKey(group), group).Scan(&c.Files, &c.Slow, &c.Revision, &c.Cleanup)
	return c, err
}
func (m MySQL) SetControls(ctx context.Context, group int64, files string, slow int) error {
	if files != "" {
		_, err := m.DB.ExecContext(ctx, "INSERT INTO group_p0_controls(group_id,file_mode) VALUES(?,?) ON DUPLICATE KEY UPDATE file_mode=?", group, files, files)
		return err
	}
	_, err := m.DB.ExecContext(ctx, "INSERT INTO group_p0_controls(group_id,slow_seconds) VALUES(?,?) ON DUPLICATE KEY UPDATE slow_revision=IF(slow_seconds<>?,slow_revision+1,slow_revision),slow_seconds=?", group, slow, slow, slow)
	return err
}
func (m MySQL) BlockedSticker(ctx context.Context, group int64, name string) (bool, error) {
	var result bool
	err := m.DB.QueryRowContext(ctx, "SELECT EXISTS(SELECT 1 FROM group_blocked_sticker_sets WHERE group_id=? AND set_name=?)", group, name).Scan(&result)
	return result, err
}
func (m MySQL) SetSticker(ctx context.Context, group int64, name string, block bool) error {
	stmt := "DELETE FROM group_blocked_sticker_sets WHERE group_id=? AND set_name=?"
	if block {
		stmt = "INSERT IGNORE INTO group_blocked_sticker_sets(group_id,set_name) VALUES(?,?)"
	}
	_, err := m.DB.ExecContext(ctx, stmt, group, name)
	return err
}
func (m MySQL) SetTrusted(ctx context.Context, group, user int64, trusted bool) error {
	stmt := "DELETE FROM group_trusted_users WHERE group_id=? AND user_id=?"
	if trusted {
		stmt = "INSERT IGNORE INTO group_trusted_users(group_id,user_id) VALUES(?,?)"
	}
	_, err := m.DB.ExecContext(ctx, stmt, group, user)
	return err
}
func (m MySQL) SetDryRun(ctx context.Context, group int64, enabled bool) error {
	stmt := "DELETE FROM group_moderation_dry_run WHERE group_id=?"
	if enabled {
		stmt = "INSERT IGNORE INTO group_moderation_dry_run(group_id) VALUES(?)"
	}
	_, err := m.DB.ExecContext(ctx, stmt, group)
	return err
}
func (m MySQL) ReadChatLock(ctx context.Context, group int64) (ChatLock, error) {
	var lock ChatLock
	err := m.DB.QueryRowContext(ctx, "SELECT previous_permissions,state,COALESCE(source,'manual') FROM group_p0_chat_lock WHERE group_id=?", group).Scan(&lock.Permissions, &lock.State, &lock.Source)
	return lock, err
}
func (m MySQL) BeginChatLock(ctx context.Context, group int64, permissions []byte, source string) error {
	if source == "" {
		source = "manual"
	}
	_, err := m.DB.ExecContext(ctx, "INSERT INTO group_p0_chat_lock(group_id,previous_permissions,state,source) VALUES(?,?,'pending',?)", group, permissions, source)
	return err
}
func (m MySQL) SetChatLock(ctx context.Context, group int64, state, source string) error {
	if state == "" {
		_, err := m.DB.ExecContext(ctx, "DELETE FROM group_p0_chat_lock WHERE group_id=?", group)
		return err
	}
	if source != "" {
		_, err := m.DB.ExecContext(ctx, "UPDATE group_p0_chat_lock SET state=?,source=? WHERE group_id=?", state, source, group)
		return err
	}
	_, err := m.DB.ExecContext(ctx, "UPDATE group_p0_chat_lock SET state=? WHERE group_id=?", state, group)
	return err
}
func (m MySQL) AuditAction(ctx context.Context, group, user int64, action, reason string) error {
	tx, err := m.DB.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if err := audit(ctx, tx, group, user, action, reason); err != nil {
		return err
	}
	return tx.Commit()
}
func (m MySQL) Profile(ctx context.Context, group, user int64) (Profile, error) {
	var p Profile
	err := m.DB.QueryRowContext(ctx, "SELECT joinTimestamp,violationCount,floodCount FROM botrecord WHERE groupId=? AND userId=? ORDER BY rid DESC LIMIT 1", groupKey(group), groupKey(user)).Scan(&p.Joined, &p.Violations, &p.Flood)
	if err != nil && !errors.Is(err, sql.ErrNoRows) {
		return p, err
	}
	p.Trusted, err = m.Trusted(ctx, group, user)
	if err != nil {
		return p, err
	}
	err = m.DB.QueryRowContext(ctx, "SELECT EXISTS(SELECT 1 FROM globalban WHERE userId=?)", groupKey(user)).Scan(&p.Banned)
	if err != nil && !optional(err) {
		return p, err
	}
	rows, err := m.DB.QueryContext(ctx, "SELECT COALESCE(action,''),COALESCE(reason,'') FROM auditlog WHERE groupId=? AND userId=? ORDER BY rid DESC LIMIT 5", groupKey(group), groupKey(user))
	if err != nil {
		return p, err
	}
	defer rows.Close()
	for rows.Next() {
		var action, reason string
		if err := rows.Scan(&action, &reason); err != nil {
			return p, err
		}
		p.Audit = append(p.Audit, fmt.Sprintf("%s · %s", action, clip(reason, 120)))
	}
	return p, rows.Err()
}

func (m MySQL) RememberGroupMember(ctx context.Context, group, user, at int64) error {
	_, err := m.DB.ExecContext(ctx, `INSERT INTO botrecord(groupId,userId,joinTimestamp)
	SELECT ?,?,? WHERE NOT EXISTS(SELECT 1 FROM botrecord WHERE groupId=? AND userId=?)`,
		groupKey(group), groupKey(user), groupKey(at), groupKey(group), groupKey(user))
	return err
}
