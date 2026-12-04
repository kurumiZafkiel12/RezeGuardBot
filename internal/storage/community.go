package storage

import (
	"context"
	"database/sql"
	"errors"
)

type Community struct {
	Entry, Bio     bool
	Welcome, Rules string
	TTL            int
}
type Resource struct {
	Body, URL string
	TTL       int
}
type TimedMessage struct {
	Group   int64
	Message int
}

var communitySchema = []string{
	`CREATE TABLE IF NOT EXISTS reze_high_keypad(verification_id BIGINT PRIMARY KEY,guess VARCHAR(6) NOT NULL,attempts INT NOT NULL,
	CONSTRAINT reze_high_keypad_verify FOREIGN KEY(verification_id) REFERENCES reze_verify(id) ON DELETE CASCADE) ENGINE=InnoDB`,
	`CREATE TABLE IF NOT EXISTS group_community(group_id BIGINT PRIMARY KEY,entry_gate BOOLEAN NOT NULL DEFAULT FALSE,bio_check BOOLEAN NOT NULL DEFAULT FALSE,welcome_text VARCHAR(1000),welcome_ttl INT NOT NULL DEFAULT 60,rules_text VARCHAR(3000)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4`,
	`CREATE TABLE IF NOT EXISTS group_resource_note(group_id BIGINT NOT NULL,tag VARCHAR(80) NOT NULL,body VARCHAR(2000) NOT NULL,url VARCHAR(1000),ttl INT NOT NULL,PRIMARY KEY(group_id,tag)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin`,
	`CREATE TABLE IF NOT EXISTS group_welcome_message(group_id BIGINT NOT NULL,message_id INT NOT NULL,expires_at BIGINT NOT NULL,next_at BIGINT NOT NULL,PRIMARY KEY(group_id,message_id),KEY welcome_expiry(next_at)) ENGINE=InnoDB`,
	`CREATE TABLE IF NOT EXISTS reze_timed_message(group_id BIGINT NOT NULL,message_id INT NOT NULL,expires_at BIGINT NOT NULL,next_at BIGINT NOT NULL,PRIMARY KEY(group_id,message_id),KEY reze_timed_expiry(next_at)) ENGINE=InnoDB`,
}

func (m MySQL) Community(ctx context.Context, g int64) (Community, error) {
	var c Community
	err := m.DB.QueryRowContext(ctx, "SELECT entry_gate,bio_check,COALESCE(welcome_text,''),COALESCE(rules_text,''),welcome_ttl FROM group_community WHERE group_id=?", g).Scan(&c.Entry, &c.Bio, &c.Welcome, &c.Rules, &c.TTL)
	if errors.Is(err, sql.ErrNoRows) {
		err = nil
	}
	return c, err
}
func (m MySQL) SetCommunity(ctx context.Context, g int64, option string, val any, ttl int) error {
	var col string
	switch option {
	case "entry":
		col = "entry_gate"
	case "bio":
		col = "bio_check"
	case "rules":
		col = "rules_text"
	case "welcome":
		_, err := m.DB.ExecContext(ctx, "INSERT INTO group_community(group_id,welcome_text,welcome_ttl) VALUES(?,?,?) ON DUPLICATE KEY UPDATE welcome_text=?,welcome_ttl=?", g, val, ttl, val, ttl)
		return err
	default:
		return errors.New("invalid community option")
	}
	_, err := m.DB.ExecContext(ctx, "INSERT INTO group_community(group_id,"+col+") VALUES(?,?) ON DUPLICATE KEY UPDATE "+col+"=?", g, val, val)
	return err
}
func (m MySQL) Resource(ctx context.Context, g int64, tag string) (Resource, error) {
	var r Resource
	err := m.DB.QueryRowContext(ctx, "SELECT body,COALESCE(url,''),ttl FROM group_resource_note WHERE group_id=? AND tag=?", g, tag).Scan(&r.Body, &r.URL, &r.TTL)
	return r, err
}
func (m MySQL) Resources(ctx context.Context, g int64) ([]string, error) {
	rows, err := m.DB.QueryContext(ctx, "SELECT tag FROM group_resource_note WHERE group_id=? ORDER BY tag LIMIT 30", g)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []string
	for rows.Next() {
		var tag string
		if err := rows.Scan(&tag); err != nil {
			return nil, err
		}
		out = append(out, tag)
	}
	return out, rows.Err()
}
func (m MySQL) SetResource(ctx context.Context, g int64, tag string, r *Resource) error {
	if r == nil {
		_, err := m.DB.ExecContext(ctx, "DELETE FROM group_resource_note WHERE group_id=? AND tag=?", g, tag)
		return err
	}
	_, err := m.DB.ExecContext(ctx, "INSERT INTO group_resource_note(group_id,tag,body,url,ttl) VALUES(?,?,?,?,?) ON DUPLICATE KEY UPDATE body=?,url=?,ttl=?", g, tag, r.Body, r.URL, r.TTL, r.Body, r.URL, r.TTL)
	return err
}
func (m MySQL) Timed(ctx context.Context, now int64) ([]TimedMessage, error) {
	rows, err := m.DB.QueryContext(ctx, `SELECT group_id,message_id FROM (
 SELECT group_id,message_id,next_at FROM reze_timed_message WHERE next_at<=?
 UNION DISTINCT SELECT group_id,message_id,next_at FROM group_welcome_message WHERE next_at<=?
 ) AS due ORDER BY next_at LIMIT 24`, now, now)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []TimedMessage
	for rows.Next() {
		var t TimedMessage
		if err := rows.Scan(&t.Group, &t.Message); err != nil {
			return nil, err
		}
		out = append(out, t)
	}
	return out, rows.Err()
}
func (m MySQL) TrackTimed(ctx context.Context, g int64, message int, until int64, welcome bool) error {
	if !welcome {
		_, err := m.DB.ExecContext(ctx, "INSERT IGNORE INTO reze_timed_message(group_id,message_id,expires_at,next_at) VALUES(?,?,?,?)", g, message, until, until)
		return err
	}
	tx, err := m.DB.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if _, err := tx.ExecContext(ctx, "UPDATE group_welcome_message SET next_at=0 WHERE group_id=?", g); err != nil {
		return err
	}
	if _, err := tx.ExecContext(ctx, "INSERT IGNORE INTO group_welcome_message(group_id,message_id,expires_at,next_at) VALUES(?,?,?,?)", g, message, until, until); err != nil {
		return err
	}
	return tx.Commit()
}
func (m MySQL) FinishTimed(ctx context.Context, t TimedMessage, next int64) error {
	for _, table := range []string{"reze_timed_message", "group_welcome_message"} {
		var err error
		if next == 0 {
			_, err = m.DB.ExecContext(ctx, "DELETE FROM "+table+" WHERE group_id=? AND message_id=?", t.Group, t.Message)
		} else {
			_, err = m.DB.ExecContext(ctx, "UPDATE "+table+" SET next_at=? WHERE group_id=? AND message_id=?", next, t.Group, t.Message)
		}
		if err != nil {
			return err
		}
	}
	return nil
}
func (m MySQL) KnownMembers(ctx context.Context, g int64) ([]int64, error) {
	rows, err := m.DB.QueryContext(ctx, "SELECT DISTINCT CAST(userId AS UNSIGNED) FROM botrecord WHERE groupId=? AND userId REGEXP '^[0-9]{1,16}$' LIMIT 500", groupKey(g))
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var ids []int64
	for rows.Next() {
		var id int64
		if err := rows.Scan(&id); err != nil {
			return nil, err
		}
		if id > 0 {
			ids = append(ids, id)
		}
	}
	return ids, rows.Err()
}
