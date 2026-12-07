package storage

import (
	"context"
	"database/sql"
	"fmt"
	"time"
)

const schemaMarker = `CREATE TABLE IF NOT EXISTS reze_schema_migration(name VARCHAR(80) PRIMARY KEY) ENGINE=InnoDB`

func (m MySQL) migrateQueues(ctx context.Context) error {
	if _, err := m.DB.ExecContext(ctx, schemaMarker); err != nil {
		return err
	}
	if err := m.ensureColumn(ctx, "group_p0_chat_lock", "source", "VARCHAR(16) NOT NULL DEFAULT 'manual'"); err != nil {
		return err
	}
	if err := m.ensureColumn(ctx, "group_advanced_guard", "hybrid_modes", "VARCHAR(128) NOT NULL DEFAULT ''"); err != nil {
		return err
	}
	if err := m.ensureColumn(ctx, "group_advanced_guard", "verify_in_dm", "BOOLEAN NOT NULL DEFAULT FALSE"); err != nil {
		return err
	}
	if err := m.ensureColumn(ctx, "group_advanced_guard", "auto_warn", "BOOLEAN NOT NULL DEFAULT FALSE"); err != nil {
		return err
	}
	if err := m.migrateAuditCursor(ctx); err != nil {
		return err
	}
	if err := m.migrateReportQueue(ctx); err != nil {
		return err
	}
	return m.migrateJoinQueue(ctx)
}

func (m MySQL) ensureColumn(ctx context.Context, table, column, definition string) error {
	var exists bool
	if err := m.DB.QueryRowContext(ctx, "SELECT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name=? AND column_name=?)",
		table, column).Scan(&exists); err != nil {
		return err
	}
	if exists {
		return nil
	}
	_, err := m.DB.ExecContext(ctx, "ALTER TABLE "+table+" ADD COLUMN "+column+" "+definition)
	return err
}

func (m MySQL) migrateReportQueue(ctx context.Context) error {
	var legacy bool
	if err := m.DB.QueryRowContext(ctx, "SELECT EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='moderator_report_notice')").Scan(&legacy); err != nil {
		return err
	}
	if !legacy {
		return nil
	}
	return m.once(ctx, "legacy-report-queue", func(tx *sql.Tx) error {
		_, err := tx.ExecContext(ctx, `INSERT IGNORE INTO reze_notice(case_id,chat_id,event,body,next_at,tries)
		SELECT r.id,f.channel_id,'report',CONCAT('待处理举报 #',r.id,' · 群 ',r.group_id,' · 消息 ',r.message_id),n.available_at,n.attempts
		FROM moderator_report_notice n JOIN moderator_report r ON r.id=n.report_id
		JOIN governance_feed f ON f.group_id=r.group_id WHERE n.state='queued' AND r.state='pending' AND n.attempts<8`)
		return err
	})
}

func (m MySQL) once(ctx context.Context, name string, apply func(*sql.Tx) error) error {
	tx, err := m.DB.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	res, err := tx.ExecContext(ctx, "INSERT IGNORE INTO reze_schema_migration(name) VALUES(?)", name)
	if err != nil {
		return err
	}
	count, err := res.RowsAffected()
	if err != nil {
		return err
	}
	if count == 1 {
		if err := apply(tx); err != nil {
			return fmt.Errorf("%s: %w", name, err)
		}
	}
	return tx.Commit()
}

func (m MySQL) migrateAuditCursor(ctx context.Context) error {
	var current bool
	if err := m.DB.QueryRowContext(ctx, "SELECT EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='governance_audit_migration')").Scan(&current); err != nil {
		return err
	}
	if current {
		if err := m.DB.QueryRowContext(ctx, "SELECT EXISTS(SELECT 1 FROM governance_audit_migration WHERE id=1)").Scan(&current); err != nil {
			return err
		}
		if current {
			return nil
		}
	}
	var cursor bool
	if err := m.DB.QueryRowContext(ctx, "SELECT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='governance_feed' AND column_name='cursor_id')").Scan(&cursor); err != nil {
		return err
	}
	if !cursor {
		return nil
	}
	return m.once(ctx, "legacy-audit-cursor", func(tx *sql.Tx) error {
		rows, err := tx.QueryContext(ctx, "SELECT group_id,channel_id,cursor_id FROM governance_feed")
		if err != nil {
			return err
		}
		var feeds [][3]int64
		for rows.Next() {
			var f [3]int64
			if err := rows.Scan(&f[0], &f[1], &f[2]); err != nil {
				rows.Close()
				return err
			}
			feeds = append(feeds, f)
		}
		err = rows.Err()
		rows.Close()
		if err != nil {
			return err
		}
		for _, f := range feeds {
			if _, err := tx.ExecContext(ctx, `INSERT IGNORE INTO governance_audit_delivery(audit_id,group_id,channel_id)
   SELECT rid,?,? FROM auditlog WHERE groupId=? AND rid>?`, f[0], f[1], groupKey(f[0]), f[2]); err != nil {
				return err
			}
		}
		return nil
	})
}

func (m MySQL) migrateJoinQueue(ctx context.Context) error {
	var n int
	if err := m.DB.QueryRowContext(ctx, "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name IN ('join_request_gate','join_request_inbox')").Scan(&n); err != nil {
		return err
	}
	if n != 2 {
		return nil
	}
	return m.once(ctx, "legacy-join-queue", func(tx *sql.Tx) error {
		now := time.Now().Unix()
		_, err := tx.ExecContext(ctx, `INSERT IGNORE INTO reze_entry(update_id,group_id,user_id,dm_id,requested_at,expires_at,a,b,first_name,last_name,state,next_at)
 SELECT -g.request_id,g.group_id,g.user_id,g.dm_id,i.requested_at,g.expires_at,g.a,g.b,g.first_name,g.last_name,
 IF(g.state='denied','denied','screen'),? FROM join_request_gate g
 JOIN join_request_inbox i ON i.group_id=g.group_id AND i.user_id=g.user_id AND i.request_id=g.request_id
 WHERE g.state<>'done' AND i.state='pending' AND g.expires_at>?`, now, now)
		return err
	})
}
