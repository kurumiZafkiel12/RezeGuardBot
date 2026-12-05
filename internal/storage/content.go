package storage

import (
	"context"
	"database/sql"
	"errors"
)

type ContentPolicy struct {
	Links, Matrix, Scripts bool
	Domains                string
	MatrixRaid             bool
}

const contentSchema = `CREATE TABLE IF NOT EXISTS governance_content(group_id BIGINT PRIMARY KEY,links BOOLEAN NOT NULL DEFAULT FALSE,
domains VARCHAR(2048) NOT NULL DEFAULT '',matrix BOOLEAN NOT NULL DEFAULT FALSE,scripts BOOLEAN NOT NULL DEFAULT FALSE) ENGINE=InnoDB`

var raidSchema = []string{
	`CREATE TABLE IF NOT EXISTS governance_matrix_raid(group_id BIGINT PRIMARY KEY) ENGINE=InnoDB`,
	`CREATE TABLE IF NOT EXISTS raid_incident(group_id BIGINT PRIMARY KEY,ends_at BIGINT NOT NULL,invite_url VARCHAR(255),cleared_at BIGINT NOT NULL DEFAULT 0) ENGINE=InnoDB`,
}

func (m MySQL) ContentPolicy(ctx context.Context, group int64) (ContentPolicy, error) {
	var p ContentPolicy
	err := m.DB.QueryRowContext(ctx, `SELECT COALESCE(c.links,0),COALESCE(c.matrix,0),COALESCE(c.scripts,0),COALESCE(c.domains,''),r.group_id IS NOT NULL
		FROM (SELECT ? AS group_id) AS group_key
		LEFT JOIN governance_content c ON c.group_id=group_key.group_id
		LEFT JOIN governance_matrix_raid r ON r.group_id=group_key.group_id`, group).
		Scan(&p.Links, &p.Matrix, &p.Scripts, &p.Domains, &p.MatrixRaid)
	return p, err
}

func (m MySQL) SetContentOption(ctx context.Context, group int64, option string, value any) error {
	switch option {
	case "matrixraid":
		query := "DELETE FROM governance_matrix_raid WHERE group_id=?"
		if value == true {
			query = "INSERT IGNORE INTO governance_matrix_raid(group_id) VALUES(?)"
		}
		_, err := m.DB.ExecContext(ctx, query, group)
		return err
	case "links", "matrix", "scripts", "domains":
	default:
		return errors.New("invalid content option")
	}
	_, err := m.DB.ExecContext(ctx, "INSERT INTO governance_content(group_id,"+option+") VALUES(?,?) ON DUPLICATE KEY UPDATE "+option+"=?", group, value, value)
	return err
}

func (m MySQL) MatrixRaid(ctx context.Context, g, now int64) (bool, error) {
	var enabled bool
	err := m.DB.QueryRowContext(ctx, "SELECT antiRaidFlag='open' FROM groupinfo WHERE groupId=?", groupKey(g)).Scan(&enabled)
	if errors.Is(err, sql.ErrNoRows) {
		return false, nil
	}
	if err != nil || !enabled {
		return false, err
	}
	res, err := m.DB.ExecContext(ctx, `INSERT INTO raid_incident(group_id,ends_at) VALUES(?,?)
	ON DUPLICATE KEY UPDATE invite_url=IF(ends_at<=? OR cleared_at<>0,NULL,invite_url),
	ends_at=IF(ends_at<=? OR cleared_at<>0, ?, ends_at),cleared_at=0`, g, now+1800, now, now, now+1800)
	if err != nil {
		return false, err
	}
	n, err := res.RowsAffected()
	return n > 0, err
}
func (m MySQL) ActiveRaid(ctx context.Context, g int64) (int64, error) {
	var until int64
	err := m.DB.QueryRowContext(ctx, "SELECT ends_at FROM raid_incident WHERE group_id=? AND cleared_at=0", g).Scan(&until)
	if errors.Is(err, sql.ErrNoRows) {
		err = nil
	}
	return until, err
}
