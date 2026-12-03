-- =====================================================================
-- V25 - Payment Reminder Management
-- =====================================================================
-- DEPENDS ON: V21 (receivable), V23 (Promise-to-Pay, read only), invoice, client. Run after V24.
--
-- ADDITIVE ONLY: five new tables. No existing table, column or row is touched. Reminders never write to invoice,
-- receivable, payment, allocation, ledger, aging, promise or follow-up tables.
--
--   payment_reminder_policy      the policy (one row, policy_key = 'DEFAULT'); absent = built-in defaults, automatic OFF
--   payment_reminder_rule        reminder points (days relative to the due date); deactivated, never deleted
--     uk_payment_reminder_rule_offset          one row per (policy, offset)
--   payment_reminder             reminders (scheduled / sent / failed / cancelled / skipped) - invoice-wise history
--     uk_payment_reminder_dedupe               one automatic reminder per (invoice, rule) whatever the instance count
--     uk_payment_reminder_idempotency          a repeated manual request returns the first result
--     uk_payment_reminder_message_id           the Message-ID sent (replies refer to it)
--   payment_reminder_escalation  escalations to a Finance Manager
--     uk_payment_reminder_escalation_active    one open escalation per invoice (active_key = invoice id while open)
--   payment_reminder_event       append-only audit history
--
-- CREATE TABLE IF NOT EXISTS: safe after Hibernate (ddl-auto=update) already created a table, and safe to re-run.
-- NOT executed by the application (Flyway disabled by default). Run by hand by a DBA:
--   mysql --database=<ar_db> < V25__payment_reminders.sql
-- Rollback (no other data is affected), children first:
--   DROP TABLE payment_reminder_event; DROP TABLE payment_reminder_escalation; DROP TABLE payment_reminder;
--   DROP TABLE payment_reminder_rule; DROP TABLE payment_reminder_policy;
-- =====================================================================

CREATE TABLE IF NOT EXISTS payment_reminder_policy (
    payment_reminder_policy_id      BINARY(16)    NOT NULL,
    policy_key                      VARCHAR(30)   NOT NULL,
    automatic_enabled               BIT(1)        NOT NULL,
    min_interval_days               INT           NOT NULL,
    max_reminders_per_invoice       INT           NOT NULL,
    max_send_attempts               INT           NOT NULL,
    pause_while_commitment_active   BIT(1)        NOT NULL,
    escalation_enabled              BIT(1)        NOT NULL,
    escalation_days_overdue         INT           NOT NULL,
    escalation_assignee_user_id     BIGINT        NULL,
    escalation_assignee_name        VARCHAR(100)  NULL,
    upcoming_subject                VARCHAR(255)  NOT NULL,
    upcoming_body                   TEXT          NOT NULL,
    due_subject                     VARCHAR(255)  NOT NULL,
    due_body                        TEXT          NOT NULL,
    overdue_subject                 VARCHAR(255)  NOT NULL,
    overdue_body                    TEXT          NOT NULL,
    updated_by                      VARCHAR(100)  NULL,
    version                         BIGINT        NULL,
    created_at                      DATETIME(6)   NOT NULL,
    updated_at                      DATETIME(6)   NULL,
    PRIMARY KEY (payment_reminder_policy_id),
    CONSTRAINT uk_payment_reminder_policy_key UNIQUE (policy_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS payment_reminder_rule (
    payment_reminder_rule_id        BINARY(16)    NOT NULL,
    payment_reminder_policy_id      BINARY(16)    NOT NULL,
    offset_days                     INT           NOT NULL,
    active                          BIT(1)        NOT NULL,
    created_at                      DATETIME(6)   NOT NULL,
    deactivated_at                  DATETIME(6)   NULL,
    PRIMARY KEY (payment_reminder_rule_id),
    CONSTRAINT uk_payment_reminder_rule_offset UNIQUE (payment_reminder_policy_id, offset_days),
    CONSTRAINT fk_payment_reminder_rule_policy FOREIGN KEY (payment_reminder_policy_id)
        REFERENCES payment_reminder_policy (payment_reminder_policy_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS payment_reminder (
    payment_reminder_id             BINARY(16)    NOT NULL,
    invoice_id                      BINARY(16)    NOT NULL,
    receivable_id                   BINARY(16)    NOT NULL,
    invoice_number                  VARCHAR(30)   NULL,
    client_id                       BINARY(16)    NOT NULL,
    client_name                     VARCHAR(255)  NULL,
    payment_reminder_rule_id        BINARY(16)    NULL,
    offset_days                     INT           NULL,
    trigger_type                    VARCHAR(20)   NOT NULL,
    stage                           VARCHAR(20)   NOT NULL,
    status                          VARCHAR(20)   NOT NULL,
    scheduled_date                  DATE          NOT NULL,
    due_date                        DATE          NULL,
    custom_subject                  VARCHAR(255)  NULL,
    custom_body                     TEXT          NULL,
    recipient_email                 VARCHAR(320)  NULL,
    subject                         VARCHAR(255)  NULL,
    body                            TEXT          NULL,
    currency_code                   VARCHAR(10)   NULL,
    outstanding_at_send             DECIMAL(19,2) NULL,
    message_id                      VARCHAR(512)  NULL,
    attempts                        INT           NOT NULL,
    last_attempt_at                 DATETIME(6)   NULL,
    sent_at                         DATETIME(6)   NULL,
    failure_reason                  VARCHAR(1000) NULL,
    skip_reason                     VARCHAR(30)   NULL,
    override_reason                 VARCHAR(500)  NULL,
    cancelled_at                    DATETIME(6)   NULL,
    cancelled_by                    VARCHAR(100)  NULL,
    cancel_reason                   VARCHAR(1000) NULL,
    dedupe_key                      VARCHAR(100)  NULL,
    idempotency_key                 VARCHAR(100)  NULL,
    created_by                      VARCHAR(100)  NULL,
    created_by_user_id              BIGINT        NULL,
    version                         BIGINT        NULL,
    created_at                      DATETIME(6)   NOT NULL,
    updated_at                      DATETIME(6)   NULL,
    PRIMARY KEY (payment_reminder_id),
    CONSTRAINT uk_payment_reminder_dedupe UNIQUE (dedupe_key),
    CONSTRAINT uk_payment_reminder_idempotency UNIQUE (idempotency_key),
    CONSTRAINT uk_payment_reminder_message_id UNIQUE (message_id),
    INDEX idx_payment_reminder_invoice (invoice_id, created_at),
    INDEX idx_payment_reminder_status_date (status, scheduled_date),
    INDEX idx_payment_reminder_client (client_id),
    CONSTRAINT fk_payment_reminder_invoice FOREIGN KEY (invoice_id) REFERENCES invoice (invoice_id),
    CONSTRAINT fk_payment_reminder_receivable FOREIGN KEY (receivable_id) REFERENCES receivable (receivable_id),
    CONSTRAINT fk_payment_reminder_client FOREIGN KEY (client_id) REFERENCES client (client_id),
    CONSTRAINT fk_payment_reminder_rule FOREIGN KEY (payment_reminder_rule_id)
        REFERENCES payment_reminder_rule (payment_reminder_rule_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS payment_reminder_escalation (
    payment_reminder_escalation_id  BINARY(16)    NOT NULL,
    invoice_id                      BINARY(16)    NOT NULL,
    receivable_id                   BINARY(16)    NOT NULL,
    invoice_number                  VARCHAR(30)   NULL,
    client_id                       BINARY(16)    NOT NULL,
    client_name                     VARCHAR(255)  NULL,
    status                          VARCHAR(20)   NOT NULL,
    active_key                      BINARY(16)    NULL,
    reason                          VARCHAR(1000) NOT NULL,
    automatic                       BIT(1)        NOT NULL,
    days_overdue                    INT           NOT NULL,
    outstanding_amount              DECIMAL(19,2) NOT NULL,
    currency_code                   VARCHAR(10)   NULL,
    reminders_sent                  INT           NOT NULL,
    assigned_to_user_id             BIGINT        NULL,
    assigned_to_name                VARCHAR(100)  NULL,
    escalated_at                    DATETIME(6)   NOT NULL,
    escalated_by                    VARCHAR(100)  NULL,
    acknowledged_at                 DATETIME(6)   NULL,
    acknowledged_by                 VARCHAR(100)  NULL,
    resolved_at                     DATETIME(6)   NULL,
    resolved_by                     VARCHAR(100)  NULL,
    resolution_note                 VARCHAR(2000) NULL,
    version                         BIGINT        NULL,
    created_at                      DATETIME(6)   NOT NULL,
    updated_at                      DATETIME(6)   NULL,
    PRIMARY KEY (payment_reminder_escalation_id),
    CONSTRAINT uk_payment_reminder_escalation_active UNIQUE (active_key),
    INDEX idx_payment_reminder_escalation_invoice (invoice_id),
    INDEX idx_payment_reminder_escalation_status (status),
    CONSTRAINT fk_payment_reminder_escalation_invoice FOREIGN KEY (invoice_id) REFERENCES invoice (invoice_id),
    CONSTRAINT fk_payment_reminder_escalation_receivable FOREIGN KEY (receivable_id)
        REFERENCES receivable (receivable_id),
    CONSTRAINT fk_payment_reminder_escalation_client FOREIGN KEY (client_id) REFERENCES client (client_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS payment_reminder_event (
    payment_reminder_event_id       BINARY(16)    NOT NULL,
    invoice_id                      BINARY(16)    NULL,
    payment_reminder_id             BINARY(16)    NULL,
    payment_reminder_escalation_id  BINARY(16)    NULL,
    event_type                      VARCHAR(30)   NOT NULL,
    note                            VARCHAR(4000) NULL,
    actor_user_id                   BIGINT        NULL,
    actor_name                      VARCHAR(100)  NULL,
    occurred_at                     DATETIME(6)   NOT NULL,
    PRIMARY KEY (payment_reminder_event_id),
    INDEX idx_payment_reminder_event_invoice (invoice_id, occurred_at),
    INDEX idx_payment_reminder_event_reminder (payment_reminder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
