package storage

import (
	"context"
	"database/sql"
	"errors"
)

type Entry struct {
	ID, Group, User, DM, Requested, Expires int64
	A, B, Prompt                            int
	First, Last, State                      string
}
type RemovalAlert struct {
	Group, Actor, Opened int64
	Count                int
}

var entrySchema = []string{
	`CREATE TABLE IF NOT EXISTS reze_entry(id BIGINT AUTO_INCREMENT PRIMARY KEY,update_id BIGINT NOT NULL,
 group_id BIGINT NOT NULL,user_id BIGINT NOT NULL,dm_id BIGINT NOT NULL,requested_at BIGINT NOT NULL,
 expires_at BIGINT NOT NULL,a INT NOT NULL,b INT NOT NULL,prompt_id INT NOT NULL DEFAULT 0,
 first_name VARCHAR(128) NOT NULL,last_name VARCHAR(128) NOT NULL,state VARCHAR(14) NOT NULL DEFAULT 'screen',
 next_at BIGINT NOT NULL,UNIQUE KEY entry_update(update_id),KEY entry_work(state,next_at),KEY entry_member(group_id,user_id,id)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4`,
	`CREATE TABLE IF NOT EXISTS admin_removal_event(group_id BIGINT NOT NULL,actor BIGINT NOT NULL,target BIGINT NOT NULL,happened_at BIGINT NOT NULL,PRIMARY KEY(group_id,actor,target),KEY removal_expiry(happened_at)) ENGINE=InnoDB`,
	`CREATE TABLE IF NOT EXISTS admin_removal_alert(group_id BIGINT NOT NULL,actor BIGINT NOT NULL,opened_at BIGINT NOT NULL DEFAULT 0,pending_count INT NOT NULL DEFAULT 0,next_at BIGINT NOT NULL DEFAULT 0,PRIMARY KEY(group_id,actor),KEY alert_work(next_at)) ENGINE=InnoDB`,
}

const entryFields = "id,group_id,user_id,dm_id,requested_at,expires_at,a,b,prompt_id,first_name,last_name,state"

func readEntry(row scanner) (Entry, error) {
	var e Entry
	err := row.Scan(&e.ID, &e.Group, &e.User, &e.DM, &e.Requested, &e.Expires, &e.A, &e.B, &e.Prompt, &e.First, &e.Last, &e.State)
	return e, err
}
func (m MySQL) EnqueueEntry(ctx context.Context, update int, e Entry) error {
	_, err := m.DB.ExecContext(ctx, `INSERT IGNORE INTO reze_entry(update_id,group_id,user_id,dm_id,requested_at,expires_at,a,b,first_name,last_name,next_at) VALUES(?,?,?,?,?,?,?,?,?,?,?)`,
		update, e.Group, e.User, e.DM, e.Requested, e.Expires, e.A, e.B, clip(e.First, 128), clip(e.Last, 128), e.Requested)
	return err
}
func (m MySQL) Entry(ctx context.Context, id int64) (Entry, error) {
	return readEntry(m.DB.QueryRowContext(ctx, "SELECT "+entryFields+" FROM reze_entry WHERE id=?", id))
}
func (m MySQL) LatestEntry(ctx context.Context, e Entry) (int64, error) {
	var out int64
	err := m.DB.QueryRowContext(ctx, "SELECT id FROM reze_entry WHERE group_id=? AND user_id=? ORDER BY requested_at DESC,id DESC LIMIT 1", e.Group, e.User).Scan(&out)
	return out, err
}
func (m MySQL) DueEntries(ctx context.Context, now int64) ([]Entry, error) {
	rows, err := m.DB.QueryContext(ctx, "SELECT "+entryFields+" FROM reze_entry WHERE state<>'done' AND next_at<=? ORDER BY next_at,id LIMIT 8", now)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []Entry
	for rows.Next() {
		e, err := readEntry(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, e)
	}
	return out, rows.Err()
}
func (m MySQL) PendingEntries(ctx context.Context, group int64, limit int) ([]Entry, error) {
	if limit <= 0 || limit > 20 {
		limit = 8
	}
	rows, err := m.DB.QueryContext(ctx, "SELECT "+entryFields+" FROM reze_entry WHERE group_id=? AND state IN ('screen','prompt') ORDER BY id DESC LIMIT ?", group, limit)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []Entry
	for rows.Next() {
		e, err := readEntry(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, e)
	}
	return out, rows.Err()
}
func (m MySQL) SetEntry(ctx context.Context, e Entry, state string, next int64, prompt int) error {
	res, err := m.DB.ExecContext(ctx, "UPDATE reze_entry SET state=?,next_at=?,prompt_id=? WHERE id=? AND state=?", state, next, prompt, e.ID, e.State)
	if e.State == state {
		return err
	}
	return changed(res, err)
}
func (m MySQL) ScreenEntry(ctx context.Context, group, user int64) (bool, string, error) {
	var blocked bool
	err := m.DB.QueryRowContext(ctx, "SELECT EXISTS(SELECT 1 FROM globalban WHERE userId=?)", groupKey(user)).Scan(&blocked)
	if err != nil && !optional(err) {
		return false, "", err
	}
	var raw string
	err = m.DB.QueryRowContext(ctx, "SELECT IF(intoGroupUserNameCheckFlag='open',COALESCE(keyWords,''),'') FROM groupinfo WHERE groupId=? LIMIT 1", groupKey(group)).Scan(&raw)
	if errors.Is(err, sql.ErrNoRows) {
		err = nil
	}
	return blocked, raw, err
}
func (m MySQL) RecordRemoval(ctx context.Context, g, actor, target, at, now int64) error {
	tx, err := m.DB.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if _, err := tx.ExecContext(ctx, "INSERT INTO admin_removal_event(group_id,actor,target,happened_at) VALUES(?,?,?,?) ON DUPLICATE KEY UPDATE happened_at=GREATEST(happened_at,?)", g, actor, target, at, at); err != nil {
		return err
	}
	var n int
	if err := tx.QueryRowContext(ctx, "SELECT COUNT(*) FROM admin_removal_event WHERE group_id=? AND actor=? AND happened_at>?", g, actor, now-60).Scan(&n); err != nil {
		return err
	}
	if n >= 5 {
		if _, err := tx.ExecContext(ctx, "INSERT IGNORE INTO admin_removal_alert(group_id,actor) VALUES(?,?)", g, actor); err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx, "UPDATE admin_removal_alert SET opened_at=?,pending_count=?,next_at=? WHERE group_id=? AND actor=? AND pending_count=0 AND opened_at<=?", now, n, now, g, actor, now-60); err != nil {
			return err
		}
	}
	return tx.Commit()
}
func (m MySQL) DueAlerts(ctx context.Context, now int64) ([]RemovalAlert, error) {
	rows, err := m.DB.QueryContext(ctx, "SELECT group_id,actor,opened_at,pending_count FROM admin_removal_alert WHERE next_at>0 AND next_at<=? ORDER BY next_at LIMIT 12", now)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []RemovalAlert
	for rows.Next() {
		var a RemovalAlert
		if err := rows.Scan(&a.Group, &a.Actor, &a.Opened, &a.Count); err != nil {
			return nil, err
		}
		out = append(out, a)
	}
	return out, rows.Err()
}
func (m MySQL) FinishAlert(ctx context.Context, a RemovalAlert, next int64) error {
	_, err := m.DB.ExecContext(ctx, "UPDATE admin_removal_alert SET next_at=?,pending_count=IF(?=0,0,pending_count) WHERE group_id=? AND actor=? AND opened_at=?", next, next, a.Group, a.Actor, a.Opened)
	return err
}
