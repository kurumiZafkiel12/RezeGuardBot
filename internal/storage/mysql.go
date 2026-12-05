package storage

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"strconv"
	"strings"
	"time"

	"github.com/go-sql-driver/mysql"
	"golang.org/x/text/unicode/norm"
)

type MySQL struct{ DB *sql.DB }

const verifyFields = "id,group_id,user_id,joined_at,deadline,mute_until,mode,display_name,state,answer,prompt_id,entry_id"
const caseFields = "id,group_id,user_id,until_at,created_at,source_key,kind,reason,display_name,state,COALESCE(actor,0)"

func (m MySQL) CheckLegacy(ctx context.Context) error {
	// Check the exact legacy objects that are read or written, before accepting updates.
	for _, check := range []struct{ table, columns string }{
		{"groupinfo", "groupId,groupName,captchaMode,intoGroupCheckFlag,clearInfoFlag,reportFlag,antiRaidFlag,intoGroupUserNameCheckFlag,keyWords"},
		{"botrecord", "rid,groupId,userId,joinTimestamp,violationCount,floodCount"},
		{"auditlog", "rid,groupId,userId,action,reason,modelReply,createTime"},
	} {
		rows, err := m.DB.QueryContext(ctx, "SELECT "+check.columns+" FROM "+check.table+" LIMIT 0")
		if err != nil {
			return fmt.Errorf("legacy table %s: %w", check.table, err)
		}
		rows.Close()
	}
	return nil
}

func (m MySQL) Initialize(ctx context.Context) error {
	for _, ddl := range []string{
		`CREATE TABLE IF NOT EXISTS reze_verify (
			id BIGINT AUTO_INCREMENT PRIMARY KEY, group_id BIGINT NOT NULL, user_id BIGINT NOT NULL,
			joined_at BIGINT NOT NULL, deadline BIGINT NOT NULL, mute_until BIGINT NOT NULL,
			mode VARCHAR(20) NOT NULL, display_name VARCHAR(200) NOT NULL,
			state VARCHAR(14) NOT NULL DEFAULT 'pending', answer INT NOT NULL,
			prompt_id INT NOT NULL DEFAULT 0, entry_id INT NOT NULL DEFAULT 0,
			UNIQUE KEY reze_verify_revision(group_id,user_id,joined_at), KEY reze_verify_pending(state,deadline)
		) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4`,
		`CREATE TABLE IF NOT EXISTS reze_case (
			id BIGINT AUTO_INCREMENT PRIMARY KEY, group_id BIGINT NOT NULL, user_id BIGINT NOT NULL,
			until_at BIGINT NOT NULL, created_at BIGINT NOT NULL, source_key VARCHAR(64) NOT NULL,
			kind VARCHAR(12) NOT NULL, reason VARCHAR(300) NOT NULL, display_name VARCHAR(200) NOT NULL,
			state VARCHAR(12) NOT NULL DEFAULT 'open', actor BIGINT NULL,
			UNIQUE KEY reze_case_source(group_id,source_key), KEY reze_case_member(group_id,user_id,id)
		) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4`,
		`CREATE TABLE IF NOT EXISTS reze_notice (
			id BIGINT AUTO_INCREMENT PRIMARY KEY, case_id BIGINT NOT NULL, chat_id BIGINT NOT NULL,
			event VARCHAR(14) NOT NULL, body VARCHAR(1500) NOT NULL, next_at BIGINT NOT NULL,
			tries INT NOT NULL DEFAULT 0, state VARCHAR(12) NOT NULL DEFAULT 'queued', message_id INT NOT NULL DEFAULT 0,
			UNIQUE KEY reze_notice_event(case_id,chat_id,event), KEY reze_notice_due(state,next_at)
		) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4`,
		`CREATE TABLE IF NOT EXISTS reze_private_chat (user_id BIGINT PRIMARY KEY) ENGINE=InnoDB`,
		`CREATE TABLE IF NOT EXISTS reze_appeal_cooldown (
			group_id BIGINT NOT NULL, user_id BIGINT NOT NULL, next_at BIGINT NOT NULL DEFAULT 0,
			PRIMARY KEY(group_id,user_id)
		) ENGINE=InnoDB`,
	} {
		if _, err := m.DB.ExecContext(ctx, ddl); err != nil {
			return err
		}
	}
	schema := append(append([]string(nil), moderationSchema...), sanctionSchema...)
	schema = append(schema, reportSchema...)
	schema = append(schema, communitySchema...)
	schema = append(schema, entrySchema...)
	schema = append(schema, textRuleSchema...)
	schema = append(schema, raidSchema...)
	schema = append(schema, advancedSchema...)
	for _, ddl := range schema {
		if _, err := m.DB.ExecContext(ctx, ddl); err != nil {
			return err
		}
	}
	if _, err := m.DB.ExecContext(ctx, contentSchema); err != nil {
		return err
	}
	return m.migrateQueues(ctx)
}

func (m MySQL) Group(ctx context.Context, id int64) (Group, error) {
	var group Group
	var flag string
	err := m.DB.QueryRowContext(ctx, "SELECT COALESCE(groupName,''),captchaMode,intoGroupCheckFlag FROM groupinfo WHERE groupId=?",
		groupKey(id)).Scan(&group.Name, &group.Mode, &flag)
	group.Verify = flag == "open"
	if errors.Is(err, sql.ErrNoRows) {
		return group, nil
	}
	return group, err
}

func optional(err error) bool {
	var detail *mysql.MySQLError
	return errors.As(err, &detail) && detail.Number == 1146
}

func (m MySQL) DryRun(ctx context.Context, group int64) (bool, error) {
	var yes bool
	err := m.DB.QueryRowContext(ctx, "SELECT EXISTS(SELECT 1 FROM group_moderation_dry_run WHERE group_id=?)", group).Scan(&yes)
	if optional(err) {
		return false, nil
	}
	return yes, err
}

func (m MySQL) Trusted(ctx context.Context, group, user int64) (bool, error) {
	var yes bool
	err := m.DB.QueryRowContext(ctx, "SELECT EXISTS(SELECT 1 FROM group_trusted_users WHERE group_id=? AND user_id=?)", group, user).Scan(&yes)
	if optional(err) {
		return false, nil
	}
	return yes, err
}

func (m MySQL) AdMatch(ctx context.Context, group int64, text string, bio bool) (string, string, error) {
	var enabled bool
	var action string
	var err error
	if bio {
		err = m.DB.QueryRowContext(ctx, "SELECT bio_check FROM group_community WHERE group_id=?", group).Scan(&enabled)
		action = "ban"
	} else {
		err = m.DB.QueryRowContext(ctx, "SELECT enabled AND use_shared_blacklist,punish_action FROM group_antiad_policy WHERE group_id=?", group).
			Scan(&enabled, &action)
	}
	if errors.Is(err, sql.ErrNoRows) || optional(err) {
		return "", "", nil
	}
	if err != nil || !enabled {
		return "", "", err
	}
	if text == "" {
		if bio {
			return action, "", nil
		}
		return "", "", nil
	}
	text = strings.ToLower(norm.NFKC.String(text))
	rows, err := m.DB.QueryContext(ctx, "SELECT id,value FROM shared_ad_signatures WHERE kind='phrase' AND value<>'' ORDER BY level DESC,id DESC LIMIT 2000")
	if optional(err) {
		return "", "", nil
	}
	if err != nil {
		return "", "", err
	}
	defer rows.Close()
	for rows.Next() {
		var id int64
		var phrase string
		if err := rows.Scan(&id, &phrase); err != nil {
			return "", "", err
		}
		if strings.Contains(text, strings.ToLower(norm.NFKC.String(phrase))) {
			return action, fmt.Sprintf("共享广告词 #%d", id), nil
		}
	}
	return "", "", rows.Err()
}

func (m MySQL) Supersede(ctx context.Context, group, user, eventAt int64) error {
	_, err := m.DB.ExecContext(ctx, "UPDATE reze_case SET state='superseded' WHERE group_id=? AND user_id=? AND created_at<=? AND state IN ('applying','open','appealed','approving','rejected')",
		group, user, eventAt)
	return err
}

func (m MySQL) RememberPrivate(ctx context.Context, id int64) error {
	_, err := m.DB.ExecContext(ctx, "INSERT IGNORE INTO reze_private_chat(user_id) VALUES(?)", id)
	return err
}

func (m MySQL) CanNotify(ctx context.Context, id int64) (bool, error) {
	var yes bool
	err := m.DB.QueryRowContext(ctx, "SELECT EXISTS(SELECT 1 FROM reze_private_chat WHERE user_id=?)", id).Scan(&yes)
	return yes, err
}

func (m MySQL) LogChannel(ctx context.Context, group int64) (int64, error) {
	var channel int64
	err := m.DB.QueryRowContext(ctx, "SELECT channel_id FROM governance_feed WHERE group_id=?", group).Scan(&channel)
	if errors.Is(err, sql.ErrNoRows) || optional(err) {
		return 0, nil
	}
	return channel, err
}

func (m MySQL) Begin(ctx context.Context, v Verification) (Verification, bool, error) {
	res, err := m.DB.ExecContext(ctx, `INSERT IGNORE INTO reze_verify
		(group_id,user_id,joined_at,deadline,mute_until,mode,display_name,answer) VALUES(?,?,?,?,?,?,?,?)`,
		v.Group, v.User, v.Joined, v.Deadline, v.MuteUntil, v.Mode, clip(v.Name, 180), v.Answer)
	if err != nil {
		return v, false, err
	}
	n, err := res.RowsAffected()
	if err != nil || n != 1 {
		return v, false, err
	}
	v.ID, err = res.LastInsertId()
	v.State = "pending"
	return v, true, err
}

type scanner interface{ Scan(...any) error }

func readVerification(row scanner) (Verification, error) {
	var v Verification
	err := row.Scan(&v.ID, &v.Group, &v.User, &v.Joined, &v.Deadline, &v.MuteUntil, &v.Mode, &v.Name, &v.State, &v.Answer, &v.Prompt, &v.Entry)
	return v, err
}

func (m MySQL) Verification(ctx context.Context, id int64) (Verification, error) {
	return readVerification(m.DB.QueryRowContext(ctx, "SELECT "+verifyFields+" FROM reze_verify WHERE id=?", id))
}

func (m MySQL) Active(ctx context.Context, group, user int64) (Verification, error) {
	return readVerification(m.DB.QueryRowContext(ctx, "SELECT "+verifyFields+
		" FROM reze_verify WHERE group_id=? AND user_id=? ORDER BY joined_at DESC LIMIT 1", group, user))
}

func (m MySQL) Due(ctx context.Context, now int64) ([]Verification, error) {
	rows, err := m.DB.QueryContext(ctx, "SELECT "+verifyFields+" FROM reze_verify WHERE state IN ('pending','applying','releasing') AND deadline<=? ORDER BY deadline,id LIMIT 24", now)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var result []Verification
	for rows.Next() {
		v, err := readVerification(rows)
		if err != nil {
			return nil, err
		}
		result = append(result, v)
	}
	return result, rows.Err()
}

func (m MySQL) SavePrompt(ctx context.Context, id int64, msg int) error {
	_, err := m.DB.ExecContext(ctx, "UPDATE reze_verify SET prompt_id=? WHERE id=? AND state='pending'", msg, id)
	return err
}

func (m MySQL) SaveEntry(ctx context.Context, id int64, msg int) error {
	res, err := m.DB.ExecContext(ctx, "UPDATE reze_verify SET entry_id=? WHERE id=? AND state='pending'", msg, id)
	return changed(res, err)
}

func (m MySQL) SaveChallenge(ctx context.Context, id int64, msg, answer int, deadline int64) error {
	res, err := m.DB.ExecContext(ctx, "UPDATE reze_verify SET prompt_id=?,answer=?,deadline=? WHERE id=? AND state='pending' AND prompt_id=0",
		msg, answer, deadline, id)
	return changed(res, err)
}

func (m MySQL) Keypad(ctx context.Context, id int64) (string, int, error) {
	var guess string
	var attempts int
	err := m.DB.QueryRowContext(ctx, "SELECT guess,attempts FROM reze_high_keypad WHERE verification_id=?", id).Scan(&guess, &attempts)
	if errors.Is(err, sql.ErrNoRows) {
		err = nil
	}
	return guess, attempts, err
}
func (m MySQL) SetKeypad(ctx context.Context, id int64, guess string, attempts int) error {
	_, err := m.DB.ExecContext(ctx, "INSERT INTO reze_high_keypad(verification_id,guess,attempts) VALUES(?,?,?) ON DUPLICATE KEY UPDATE guess=?,attempts=?", id, guess, attempts, guess, attempts)
	return err
}

func (m MySQL) FinishVerification(ctx context.Context, id int64, state string) error {
	res, err := m.DB.ExecContext(ctx, "UPDATE reze_verify SET state=? WHERE id=? AND state IN ('pending','applying','releasing')", state, id)
	return changed(res, err)
}

func (m MySQL) BeginVerificationRelease(ctx context.Context, id, now int64) error {
	res, err := m.DB.ExecContext(ctx, "UPDATE reze_verify SET state='releasing' WHERE id=? AND state='pending' AND deadline>?", id, now)
	return changed(res, err)
}

func (m MySQL) BeginTimeout(ctx context.Context, id int64) error {
	res, err := m.DB.ExecContext(ctx, "UPDATE reze_verify SET state='applying' WHERE id=? AND state='pending'", id)
	return changed(res, err)
}

func readCase(row scanner) (Case, error) {
	var c Case
	err := row.Scan(&c.ID, &c.Group, &c.User, &c.Until, &c.Created, &c.Source, &c.Kind, &c.Reason, &c.Name, &c.State, &c.Actor)
	return c, err
}

func (m MySQL) Case(ctx context.Context, id int64) (Case, error) {
	return readCase(m.DB.QueryRowContext(ctx, "SELECT "+caseFields+" FROM reze_case WHERE id=?", id))
}

func (m MySQL) LatestCase(ctx context.Context, group, user int64) (int64, error) {
	var id int64
	err := m.DB.QueryRowContext(ctx, "SELECT COALESCE(MAX(id),0) FROM reze_case WHERE group_id=? AND user_id=?", group, user).Scan(&id)
	return id, err
}

func (m MySQL) Penalize(ctx context.Context, c Case, verification int64, notice string) (Case, error) {
	tx, err := m.DB.BeginTx(ctx, nil)
	if err != nil {
		return c, err
	}
	defer tx.Rollback()
	if verification != 0 {
		res, err := tx.ExecContext(ctx, "UPDATE reze_verify SET state='penalized' WHERE id=? AND state IN ('pending','applying')", verification)
		if err := changed(res, err); err != nil {
			return c, err
		}
	}
	result, err := tx.ExecContext(ctx, `INSERT INTO reze_case
		(group_id,user_id,until_at,created_at,source_key,kind,reason,display_name) VALUES(?,?,?,?,?,?,?,?)`,
		c.Group, c.User, c.Until, c.Created, c.Source, c.Kind, clip(c.Reason, 300), clip(c.Name, 180))
	if err != nil {
		return c, err
	}
	c.ID, err = result.LastInsertId()
	if err != nil {
		return c, err
	}
	if err := auditRef(ctx, tx, c.Group, c.User, "GO_"+strings.ToUpper(c.Kind), c.Reason, fmt.Sprintf("go-case:%d", c.ID)); err != nil {
		return c, err
	}
	if err := enqueue(ctx, tx, c.ID, c.Group, "penalty", notice); err != nil {
		return c, err
	}
	return c, tx.Commit()
}

func (m MySQL) OpenAppeal(ctx context.Context, c Case, next int64, recipients []int64, body string) error {
	tx, err := m.DB.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if _, err := tx.ExecContext(ctx, "INSERT IGNORE INTO reze_appeal_cooldown(group_id,user_id) VALUES(?,?)", c.Group, c.User); err != nil {
		return err
	}
	res, err := tx.ExecContext(ctx, "UPDATE reze_appeal_cooldown SET next_at=? WHERE group_id=? AND user_id=? AND next_at<=?",
		next, c.Group, c.User, time.Now().Unix())
	if err := changed(res, err); err != nil {
		return err
	}
	res, err = tx.ExecContext(ctx, "UPDATE reze_case SET state='appealed' WHERE id=? AND state='open'", c.ID)
	if err := changed(res, err); err != nil {
		return err
	}
	for _, recipient := range recipients {
		if err := enqueue(ctx, tx, c.ID, recipient, "appeal", body); err != nil {
			return err
		}
	}
	if err := audit(ctx, tx, c.Group, c.User, "GO_APPEAL_SUBMITTED", fmt.Sprintf("案件 #%d", c.ID)); err != nil {
		return err
	}
	return tx.Commit()
}

func (m MySQL) Decide(ctx context.Context, c Case, actor int64, allow bool, body string) error {
	tx, err := m.DB.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	state := "rejected"
	previous := "appealed"
	if allow {
		state = "approved"
		previous = "approving"
	}
	res, err := tx.ExecContext(ctx, "UPDATE reze_case SET state=?,actor=? WHERE id=? AND state=?", state, actor, c.ID, previous)
	if err := changed(res, err); err != nil {
		return err
	}
	if allow {
		_, err := tx.ExecContext(ctx, "UPDATE botrecord SET violationCount=0,floodCount=0 WHERE groupId=? AND userId=?",
			groupKey(c.Group), groupKey(c.User))
		if err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx, "DELETE FROM reze_appeal_cooldown WHERE group_id=? AND user_id=?", c.Group, c.User); err != nil {
			return err
		}
	}
	if err := enqueue(ctx, tx, c.ID, c.User, "result", body); err != nil {
		return err
	}
	if err := audit(ctx, tx, c.Group, c.User, "GO_APPEAL_"+strings.ToUpper(state), fmt.Sprintf("案件 #%d，管理员 %d", c.ID, actor)); err != nil {
		return err
	}
	return tx.Commit()
}

func (m MySQL) IsAppealCard(ctx context.Context, id, chat int64, message int) (bool, error) {
	var found bool
	err := m.DB.QueryRowContext(ctx, "SELECT EXISTS(SELECT 1 FROM reze_notice WHERE case_id=? AND chat_id=? AND message_id=? AND event='appeal' AND state='sent')",
		id, chat, message).Scan(&found)
	return found, err
}

func (m MySQL) AppealCards(ctx context.Context, id int64) ([]NoticeCard, error) {
	return m.noticeCards(ctx, id, "appeal")
}

func (m MySQL) PenaltyCards(ctx context.Context, id int64) ([]NoticeCard, error) {
	return m.noticeCards(ctx, id, "penalty")
}

func (m MySQL) noticeCards(ctx context.Context, id int64, event string) ([]NoticeCard, error) {
	rows, err := m.DB.QueryContext(ctx, "SELECT chat_id,message_id FROM reze_notice WHERE case_id=? AND event=? AND state='sent' AND message_id>0", id, event)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var cards []NoticeCard
	for rows.Next() {
		var card NoticeCard
		if err := rows.Scan(&card.Chat, &card.Message); err != nil {
			return nil, err
		}
		cards = append(cards, card)
	}
	return cards, rows.Err()
}

func (m MySQL) Notices(ctx context.Context, now int64) ([]Notice, error) {
	rows, err := m.DB.QueryContext(ctx, `SELECT id,case_id,chat_id,event,body,tries FROM reze_notice
		WHERE state='queued' AND next_at<=? ORDER BY next_at,id LIMIT 24`, now)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var result []Notice
	for rows.Next() {
		var n Notice
		if err := rows.Scan(&n.ID, &n.Case, &n.Chat, &n.Event, &n.Text, &n.Tries); err != nil {
			return nil, err
		}
		result = append(result, n)
	}
	return result, rows.Err()
}

func (m MySQL) ClaimNotice(ctx context.Context, n Notice, now int64) (bool, error) {
	res, err := m.DB.ExecContext(ctx, "UPDATE reze_notice SET tries=tries+1,next_at=? WHERE id=? AND tries=? AND state='queued' AND next_at<=?",
		now+60, n.ID, n.Tries, now)
	if err != nil {
		return false, err
	}
	count, err := res.RowsAffected()
	return count == 1, err
}

func (m MySQL) FinishNotice(ctx context.Context, n Notice, next int64, message int) error {
	state := "queued"
	switch {
	case message > 0:
		state = "sent"
	case n.Tries >= 7 || next == 0:
		state = "exhausted"
	}
	_, err := m.DB.ExecContext(ctx, "UPDATE reze_notice SET state=?,next_at=?,message_id=? WHERE id=? AND tries=?", state, next, message, n.ID, n.Tries+1)
	return err
}

func enqueue(ctx context.Context, tx *sql.Tx, id, chat int64, kind, body string) error {
	_, err := tx.ExecContext(ctx, "INSERT IGNORE INTO reze_notice(case_id,chat_id,event,body,next_at) VALUES(?,?,?,?,?)",
		id, chat, kind, clip(body, 1400), time.Now().Unix())
	return err
}

func audit(ctx context.Context, tx *sql.Tx, group, user int64, action, detail string) error {
	return auditRef(ctx, tx, group, user, action, detail, "")
}

func changed(res sql.Result, err error) error {
	if err != nil {
		return err
	}
	n, err := res.RowsAffected()
	if err == nil && n != 1 {
		return ErrStale
	}
	return err
}

func clip(s string, max int) string {
	r := []rune(s)
	if len(r) > max {
		return string(r[:max])
	}
	return s
}

func groupKey(id int64) string { return strconv.FormatInt(id, 10) }
