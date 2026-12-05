package storage

import (
	"context"
	"database/sql"
	"fmt"
	"time"
)

type AuditDelivery struct {
	ID, Group, Channel, Case int64
	Text                     string
}
type LegacySanction struct {
	Group, User, Until int64
	Token              string
}

func (m MySQL) ReserveSanction(ctx context.Context, c Case) (Case, error) {
	_, err := m.DB.ExecContext(ctx, `INSERT INTO reze_case
		(group_id,user_id,until_at,created_at,source_key,kind,reason,display_name,state)
		VALUES(?,?,?,?,?,?,?,?,'applying') ON DUPLICATE KEY UPDATE id=id`,
		c.Group, c.User, c.Until, c.Created, c.Source, c.Kind, clip(c.Reason, 300), clip(c.Name, 180))
	if err != nil {
		return Case{}, err
	}
	return readCase(m.DB.QueryRowContext(ctx, "SELECT "+caseFields+" FROM reze_case WHERE group_id=? AND source_key=?", c.Group, c.Source))
}
func (m MySQL) CurrentSanction(ctx context.Context, group, user int64) (Case, error) {
	return readCase(m.DB.QueryRowContext(ctx, "SELECT "+caseFields+" FROM reze_case WHERE group_id=? AND user_id=? ORDER BY id DESC LIMIT 1", group, user))
}
func (m MySQL) ConfirmSanction(ctx context.Context, c Case, notice string) error {
	tx, err := m.DB.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	res, err := tx.ExecContext(ctx, "UPDATE reze_case SET state='open' WHERE id=? AND state='applying'", c.ID)
	if err := changed(res, err); err != nil {
		return err
	}
	if err := auditRef(ctx, tx, c.Group, c.User, "GO_"+c.Kind, c.Reason, fmt.Sprintf("go-case:%d", c.ID)); err != nil {
		return err
	}
	if err := enqueue(ctx, tx, c.ID, c.Group, "penalty", notice); err != nil {
		return err
	}
	return tx.Commit()
}
func (m MySQL) StartApproval(ctx context.Context, c Case, actor int64) error {
	res, err := m.DB.ExecContext(ctx, "UPDATE reze_case SET state='approving',actor=? WHERE id=? AND state='appealed'", actor, c.ID)
	return changed(res, err)
}

var sanctionSchema = []string{
	`CREATE TABLE IF NOT EXISTS governance_audit_delivery(audit_id BIGINT PRIMARY KEY,group_id BIGINT NOT NULL,channel_id BIGINT NOT NULL,
 available_at BIGINT NOT NULL DEFAULT 0,KEY governance_delivery_group(group_id,channel_id,audit_id),
 CONSTRAINT governance_delivery_audit FOREIGN KEY(audit_id) REFERENCES auditlog(rid) ON DELETE CASCADE) ENGINE=InnoDB`,
	`CREATE TABLE IF NOT EXISTS managed_sanction(group_id BIGINT NOT NULL,user_id BIGINT NOT NULL,token CHAR(32) NOT NULL,mute BOOLEAN NOT NULL,until_at INT NOT NULL,
 PRIMARY KEY(group_id,user_id,mute),KEY sanction_expiry(mute,until_at)) ENGINE=InnoDB`,
	`CREATE TABLE IF NOT EXISTS reze_audit_card(case_id BIGINT NOT NULL,channel_id BIGINT NOT NULL,message_id INT NOT NULL,
 PRIMARY KEY(case_id,channel_id,message_id)) ENGINE=InnoDB`,
}

func (m MySQL) SetLogChannel(ctx context.Context, group, channel int64) error {
	tx, err := m.DB.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if channel == 0 {
		_, err = tx.ExecContext(ctx, "DELETE FROM governance_feed WHERE group_id=?", group)
	} else {
		_, err = tx.ExecContext(ctx, "INSERT INTO governance_feed(group_id,channel_id,cursor_id) VALUES(?,?,0) ON DUPLICATE KEY UPDATE channel_id=?", group, channel, channel)
	}
	if err != nil {
		return err
	}
	if _, err = tx.ExecContext(ctx, "DELETE FROM governance_audit_delivery WHERE group_id=? AND channel_id<>?", group, channel); err != nil {
		return err
	}
	return tx.Commit()
}

func (m MySQL) PendingAudit(ctx context.Context, now int64) ([]AuditDelivery, error) {
	rows, err := m.DB.QueryContext(ctx, `SELECT d.audit_id,d.group_id,d.channel_id,
 COALESCE(a.modelReply,''),COALESCE(a.action,''),COALESCE(a.userId,''),COALESCE(a.reason,'')
 FROM governance_audit_delivery d JOIN governance_feed f ON f.group_id=d.group_id AND f.channel_id=d.channel_id
 JOIN auditlog a ON a.rid=d.audit_id WHERE d.available_at<=? ORDER BY d.audit_id LIMIT 24`, now)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var feed []AuditDelivery
	for rows.Next() {
		var a AuditDelivery
		var ref, action, user, reason string
		if err := rows.Scan(&a.ID, &a.Group, &a.Channel, &ref, &action, &user, &reason); err != nil {
			return nil, err
		}
		if n, err := fmt.Sscanf(ref, "go-case:%d", &a.Case); err != nil || n != 1 {
			a.Case = 0
		}
		a.Text = fmt.Sprintf("群管审计 #%d · 群 %d\n%s · 成员 %s\n%s", a.ID, a.Group, action, user, reason)
		feed = append(feed, a)
	}
	return feed, rows.Err()
}
func (m MySQL) ClaimAudit(ctx context.Context, a AuditDelivery, now int64) (bool, error) {
	res, err := m.DB.ExecContext(ctx, "UPDATE governance_audit_delivery SET available_at=? WHERE audit_id=? AND channel_id=? AND available_at<=?", now+60, a.ID, a.Channel, now)
	if err != nil {
		return false, err
	}
	n, err := res.RowsAffected()
	return n == 1, err
}
func (m MySQL) FinishAudit(ctx context.Context, a AuditDelivery, message int) error {
	if message == 0 {
		_, err := m.DB.ExecContext(ctx, "UPDATE governance_audit_delivery SET available_at=? WHERE audit_id=? AND channel_id=?", time.Now().Unix()+20, a.ID, a.Channel)
		return err
	}
	tx, err := m.DB.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if a.Case > 0 {
		if _, err := tx.ExecContext(ctx, "INSERT IGNORE INTO reze_audit_card(case_id,channel_id,message_id) VALUES(?,?,?)", a.Case, a.Channel, message); err != nil {
			return err
		}
	}
	if _, err := tx.ExecContext(ctx, "DELETE FROM governance_audit_delivery WHERE audit_id=? AND channel_id=?", a.ID, a.Channel); err != nil {
		return err
	}
	return tx.Commit()
}
func (m MySQL) IsAuditCard(ctx context.Context, id, channel int64, message int) (bool, error) {
	var yes bool
	err := m.DB.QueryRowContext(ctx, "SELECT EXISTS(SELECT 1 FROM reze_audit_card WHERE case_id=? AND channel_id=? AND message_id=?)", id, channel, message).Scan(&yes)
	return yes, err
}
func (m MySQL) DueBans(ctx context.Context, now int64) ([]Case, error) {
	rows, err := m.DB.QueryContext(ctx, "SELECT "+caseFields+" FROM reze_case WHERE kind='ban' AND until_at>0 AND until_at<=? AND state IN ('open','appealed','rejected') ORDER BY until_at,id LIMIT 24", now)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var due []Case
	for rows.Next() {
		c, err := readCase(rows)
		if err != nil {
			return nil, err
		}
		due = append(due, c)
	}
	return due, rows.Err()
}
func (m MySQL) ResolveSanction(ctx context.Context, c Case, state, reason string) error {
	tx, err := m.DB.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	res, err := tx.ExecContext(ctx, "UPDATE reze_case SET state=? WHERE id=? AND state IN ('open','appealed','rejected')", state, c.ID)
	if err := changed(res, err); err != nil {
		return err
	}
	if state == "revoked" {
		if _, err := tx.ExecContext(ctx, "DELETE FROM reze_appeal_cooldown WHERE group_id=? AND user_id=?", c.Group, c.User); err != nil {
			return err
		}
	}
	if err := audit(ctx, tx, c.Group, c.User, "GO_SANCTION_"+state, reason); err != nil {
		return err
	}
	return tx.Commit()
}
func (m MySQL) DueLegacyBans(ctx context.Context, now int64) ([]LegacySanction, error) {
	rows, err := m.DB.QueryContext(ctx, "SELECT group_id,user_id,until_at,token FROM managed_sanction WHERE mute=FALSE AND until_at>0 AND until_at<=? ORDER BY until_at LIMIT 24", now)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var due []LegacySanction
	for rows.Next() {
		var old LegacySanction
		if err := rows.Scan(&old.Group, &old.User, &old.Until, &old.Token); err != nil {
			return nil, err
		}
		due = append(due, old)
	}
	return due, rows.Err()
}
func (m MySQL) MatchLegacyBan(ctx context.Context, c LegacySanction) (bool, error) {
	var exists bool
	err := m.DB.QueryRowContext(ctx, "SELECT EXISTS(SELECT 1 FROM managed_sanction WHERE group_id=? AND user_id=? AND mute=FALSE AND token=? AND until_at=?)", c.Group, c.User, c.Token, c.Until).Scan(&exists)
	return exists, err
}
func (m MySQL) ForgetLegacyBan(ctx context.Context, c LegacySanction) error {
	_, err := m.DB.ExecContext(ctx, "DELETE FROM managed_sanction WHERE group_id=? AND user_id=? AND mute=FALSE AND token=? AND until_at=?", c.Group, c.User, c.Token, c.Until)
	return err
}
func auditRef(ctx context.Context, tx *sql.Tx, group, user int64, action, detail, ref string) error {
	res, err := tx.ExecContext(ctx, "INSERT INTO auditlog(groupId,userId,action,reason,modelReply,createTime) VALUES(?,?,?,?,?,?)",
		groupKey(group), groupKey(user), action, clip(detail, 500), ref, time.Now().Format("2006-01-02 15:04:05"))
	if err != nil {
		return err
	}
	id, err := res.LastInsertId()
	if err != nil {
		return err
	}
	_, err = tx.ExecContext(ctx, "INSERT INTO governance_audit_delivery(audit_id,group_id,channel_id) SELECT ?,group_id,channel_id FROM governance_feed WHERE group_id=?", id, group)
	return err
}
