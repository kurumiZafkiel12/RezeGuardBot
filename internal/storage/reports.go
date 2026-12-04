package storage

import (
	"context"
	"database/sql"
	"fmt"
	"time"
)

type Report struct {
	ID, Group, Target int64
	Message           int
	State             string
}

var reportSchema = []string{
	`CREATE TABLE IF NOT EXISTS moderator_report(id BIGINT AUTO_INCREMENT PRIMARY KEY,group_id BIGINT NOT NULL,message_id INT NOT NULL,
 target_id BIGINT,state VARCHAR(16) NOT NULL,created_at BIGINT NOT NULL,actor BIGINT,updated_at BIGINT,
 UNIQUE KEY report_message(group_id,message_id),KEY report_queue(group_id,state,id)) ENGINE=InnoDB`,
	`CREATE TABLE IF NOT EXISTS moderator_report_vote(report_id BIGINT NOT NULL,reporter BIGINT NOT NULL,reason VARCHAR(200) NOT NULL,
 created_at BIGINT NOT NULL,PRIMARY KEY(report_id,reporter),KEY report_vote_rate(reporter,created_at)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4`,
}

func (m MySQL) ReportEnabled(ctx context.Context, group int64) (bool, error) {
	var enable bool
	err := m.DB.QueryRowContext(ctx, "SELECT reportFlag='open' FROM groupinfo WHERE groupId=? LIMIT 1", groupKey(group)).Scan(&enable)
	if err == sql.ErrNoRows {
		err = nil
	}
	return enable, err
}
func (m MySQL) OpenReport(ctx context.Context, r Report, reporter int64, reason string, recipients []int64) error {
	tx, err := m.DB.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	now := time.Now().Unix()
	var n int
	if err := tx.QueryRowContext(ctx, "SELECT COUNT(*) FROM moderator_report_vote WHERE reporter=? AND created_at>=?", reporter, now-60).Scan(&n); err != nil {
		return err
	}
	if n >= 3 {
		return ErrStale
	}
	_, err = tx.ExecContext(ctx, "INSERT INTO moderator_report(group_id,message_id,target_id,state,created_at) VALUES(?,?,?,'pending',?) ON DUPLICATE KEY UPDATE id=id", r.Group, r.Message, r.Target, now)
	if err != nil {
		return err
	}
	if err := tx.QueryRowContext(ctx, "SELECT id,state FROM moderator_report WHERE group_id=? AND message_id=? FOR UPDATE", r.Group, r.Message).Scan(&r.ID, &r.State); err != nil {
		return err
	}
	if r.State != "pending" {
		return ErrStale
	}
	res, err := tx.ExecContext(ctx, "INSERT IGNORE INTO moderator_report_vote(report_id,reporter,reason,created_at) VALUES(?,?,?,?)", r.ID, reporter, clip(reason, 200), now)
	if err := changed(res, err); err != nil {
		return err
	}
	var link string
	if r.Group < -1000000000000 {
		link = fmt.Sprintf("\nhttps://t.me/c/%d/%d", -r.Group-1000000000000, r.Message)
	}
	body := fmt.Sprintf("成员举报 #%d · 群 %d · 消息 %d%s\n原因：%s", r.ID, r.Group, r.Message, link, clip(reason, 200))
	for _, dest := range recipients {
		if err := enqueue(ctx, tx, r.ID, dest, "report", body); err != nil {
			return err
		}
	}
	return tx.Commit()
}
func (m MySQL) Report(ctx context.Context, id int64) (Report, error) {
	var r Report
	err := m.DB.QueryRowContext(ctx, "SELECT id,group_id,COALESCE(target_id,0),message_id,state FROM moderator_report WHERE id=?", id).Scan(&r.ID, &r.Group, &r.Target, &r.Message, &r.State)
	return r, err
}
func (m MySQL) IsReportCard(ctx context.Context, id, chat int64, message int) (bool, error) {
	var found bool
	err := m.DB.QueryRowContext(ctx, "SELECT EXISTS(SELECT 1 FROM reze_notice WHERE case_id=? AND chat_id=? AND message_id=? AND event='report' AND state='sent')", id, chat, message).Scan(&found)
	return found, err
}
func (m MySQL) ResolveReport(ctx context.Context, r Report, actor int64, state string) error {
	tx, err := m.DB.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	res, err := tx.ExecContext(ctx, "UPDATE moderator_report SET state=?,actor=?,updated_at=? WHERE id=? AND state='pending'", state, actor, time.Now().Unix(), r.ID)
	if err := changed(res, err); err != nil {
		return err
	}
	if err := audit(ctx, tx, r.Group, r.Target, "GO_REPORT_"+state, fmt.Sprintf("举报 #%d，管理员 %d", r.ID, actor)); err != nil {
		return err
	}
	return tx.Commit()
}
