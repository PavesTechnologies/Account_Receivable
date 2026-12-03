-- =====================================================================
-- V24 - Customer follow-up email communication
-- =====================================================================
-- DEPENDS ON: V23 (customer_follow_up), V20 (incoming_email). Run after V23.
--
-- ADDITIVE ONLY:
--   customer_follow_up_communication          NEW - one row per email sent from a follow-up
--     uk_follow_up_comm_message_id            the Message-ID replies refer to (In-Reply-To / References)
--     uk_follow_up_comm_idempotency           a repeated send request returns the first result
--     idx_follow_up_comm_follow_up            history of one follow-up
--   incoming_email.related_follow_up_communication_id   NEW nullable column (NULL on every existing row)
--     idx_incoming_email_follow_up_comm
--
-- No existing row is changed. Nothing here is read by payment, ledger, aging or promise-fulfilment calculations.
-- customer_follow_up_event.event_type is VARCHAR(20) and needs no change: the new values EMAIL_SEND_REQUESTED,
-- EMAIL_SENT, EMAIL_SEND_FAILED and REPLY_RECEIVED all fit.
--
-- IDEMPOTENT: every step checks information_schema first, so it is safe after Hibernate (ddl-auto=update) already
-- created the table/column/index, and safe to re-run.
--
-- NOT executed by the application (Flyway disabled by default). Run by hand by a DBA:
--   mysql --database=<ar_db> < V24__customer_follow_up_email_communication.sql
-- Rollback (no other data is affected):
--   ALTER TABLE incoming_email DROP INDEX idx_incoming_email_follow_up_comm,
--                              DROP COLUMN related_follow_up_communication_id;
--   DROP TABLE customer_follow_up_communication;
-- =====================================================================

-- STEP 1 - Outgoing follow-up emails.
CREATE TABLE IF NOT EXISTS customer_follow_up_communication (
    customer_follow_up_communication_id BINARY(16)    NOT NULL,
    customer_follow_up_id               BINARY(16)    NOT NULL,
    client_id                           BINARY(16)    NOT NULL,
    client_name                         VARCHAR(255)  NULL,
    invoice_id                          BINARY(16)    NULL,
    invoice_number                      VARCHAR(30)   NULL,
    payment_promise_id                  BINARY(16)    NULL,
    recipient_email                     VARCHAR(320)  NOT NULL,
    cc_addresses                        VARCHAR(2000) NULL,
    subject                             VARCHAR(255)  NOT NULL,
    body                                TEXT          NOT NULL,
    message_id                          VARCHAR(512)  NOT NULL,
    sending_status                      VARCHAR(20)   NOT NULL,
    failure_reason                      VARCHAR(1000) NULL,
    attempts                            INT           NOT NULL,
    idempotency_key                     VARCHAR(100)  NULL,
    requested_by                        VARCHAR(100)  NULL,
    requested_by_user_id                BIGINT        NULL,
    last_attempt_at                     DATETIME(6)   NULL,
    sent_at                             DATETIME(6)   NULL,
    version                             BIGINT        NULL,
    created_at                          DATETIME(6)   NOT NULL,
    updated_at                          DATETIME(6)   NULL,
    PRIMARY KEY (customer_follow_up_communication_id),
    CONSTRAINT uk_follow_up_comm_message_id UNIQUE (message_id),
    CONSTRAINT uk_follow_up_comm_idempotency UNIQUE (idempotency_key),
    INDEX idx_follow_up_comm_follow_up (customer_follow_up_id, created_at),
    CONSTRAINT fk_follow_up_comm_follow_up FOREIGN KEY (customer_follow_up_id)
        REFERENCES customer_follow_up (customer_follow_up_id),
    CONSTRAINT fk_follow_up_comm_client FOREIGN KEY (client_id) REFERENCES client (client_id),
    CONSTRAINT fk_follow_up_comm_invoice FOREIGN KEY (invoice_id) REFERENCES invoice (invoice_id),
    CONSTRAINT fk_follow_up_comm_promise FOREIGN KEY (payment_promise_id)
        REFERENCES payment_promise (payment_promise_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- STEP 2 - Link from a customer reply to the follow-up email it answers.
SET @ddl := IF((SELECT COUNT(*) FROM information_schema.columns
                WHERE table_schema = DATABASE() AND table_name = 'incoming_email'
                  AND column_name = 'related_follow_up_communication_id') = 0,
               'ALTER TABLE incoming_email ADD COLUMN related_follow_up_communication_id BINARY(16) NULL',
               'DO 0');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := IF((SELECT COUNT(*) FROM information_schema.statistics
                WHERE table_schema = DATABASE() AND table_name = 'incoming_email'
                  AND index_name = 'idx_incoming_email_follow_up_comm') = 0,
               'ALTER TABLE incoming_email ADD INDEX idx_incoming_email_follow_up_comm (related_follow_up_communication_id)',
               'DO 0');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- VERIFY (read-only):
--   SELECT COUNT(*) FROM information_schema.tables
--    WHERE table_schema = DATABASE() AND table_name = 'customer_follow_up_communication';      -- 1
--   SELECT column_type, is_nullable FROM information_schema.columns
--    WHERE table_schema = DATABASE() AND table_name = 'incoming_email'
--      AND column_name = 'related_follow_up_communication_id';                                 -- binary(16), YES
