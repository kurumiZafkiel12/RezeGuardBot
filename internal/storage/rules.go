package storage

import (
	"context"
	"database/sql"
	"errors"
)

type TextRule struct {
	ID          int64
	Kind, Value string
}
type TextRules struct {
	Observe, Duplicates bool
	Rules               []TextRule
}

var textRuleSchema = []string{
	`CREATE TABLE IF NOT EXISTS moderation_policy(group_id BIGINT PRIMARY KEY,mode VARCHAR(12) NOT NULL,duplicates BOOLEAN NOT NULL DEFAULT FALSE) ENGINE=InnoDB`,
	`CREATE TABLE IF NOT EXISTS moderation_rule(id BIGINT AUTO_INCREMENT PRIMARY KEY,group_id BIGINT NOT NULL,kind VARCHAR(16) NOT NULL,value VARCHAR(160) NOT NULL,UNIQUE KEY moderation_rule_value(group_id,kind,value)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin`,
}

func (m MySQL) TextRules(ctx context.Context, group int64) (TextRules, error) {
	var p TextRules
	err := m.DB.QueryRowContext(ctx, "SELECT mode='observe',duplicates FROM moderation_policy WHERE group_id=?", group).Scan(&p.Observe, &p.Duplicates)
	if err != nil && !errors.Is(err, sql.ErrNoRows) {
		return p, err
	}
	rows, err := m.DB.QueryContext(ctx, "SELECT id,kind,value FROM moderation_rule WHERE group_id=? ORDER BY id LIMIT 30", group)
	if err != nil {
		return p, err
	}
	defer rows.Close()
	for rows.Next() {
		var r TextRule
		if err := rows.Scan(&r.ID, &r.Kind, &r.Value); err != nil {
			return p, err
		}
		p.Rules = append(p.Rules, r)
	}
	return p, rows.Err()
}
func (m MySQL) SetTextRule(ctx context.Context, group int64, rule TextRule, op string) error {
	var err error
	switch op {
	case "add":
		_, err = m.DB.ExecContext(ctx, "INSERT IGNORE INTO moderation_rule(group_id,kind,value) SELECT ?,?,? WHERE (SELECT COUNT(*) FROM moderation_rule WHERE group_id=?)<30", group, rule.Kind, rule.Value, group)
	case "del":
		_, err = m.DB.ExecContext(ctx, "DELETE FROM moderation_rule WHERE group_id=? AND id=?", group, rule.ID)
	case "mode":
		_, err = m.DB.ExecContext(ctx, "INSERT INTO moderation_policy(group_id,mode) VALUES(?,?) ON DUPLICATE KEY UPDATE mode=?", group, rule.Value, rule.Value)
	case "duplicates":
		enable := rule.Value == "on"
		_, err = m.DB.ExecContext(ctx, "INSERT INTO moderation_policy(group_id,mode,duplicates) VALUES(?,'enforce',?) ON DUPLICATE KEY UPDATE duplicates=?", group, enable, enable)
	default:
		return errors.New("invalid text rule operation")
	}
	return err
}
