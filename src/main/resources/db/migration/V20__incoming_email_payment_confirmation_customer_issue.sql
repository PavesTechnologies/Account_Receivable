-- =====================================================================
-- V20 - Incoming client email (Gmail IMAP), payment confirmations and
--       invoice-linked customer issues  (Outstanding Receivables phase 1)
-- =====================================================================
-- ADDITIVE ONLY: seven new tables. No existing table, column, index or row
-- is changed or read. Safe to deploy before or after the application build
-- (the new code only uses these tables when ar.mail.imap.enabled=true or
-- when the new endpoints are called).
--
-- NOT executed by the application (Flyway is disabled by default, G-27):
-- run by hand by a DBA, or let Hibernate (ddl-auto=update) create the same
-- tables in a local environment.
--
-- Types follow Hibernate 6 on MySQL: java.util.UUID ids are BINARY(16);
-- enums are VARCHAR (never native ENUM); LOBs as for invoice_document.
-- IDEMPOTENT: CREATE TABLE IF NOT EXISTS.
--
-- Uniqueness that prevents duplicate processing / records:
--   uk_incoming_email_mailbox_uid   one row per mailbox message (mailbox, folder, UIDVALIDITY, UID)
--   uk_payment_confirmation_email   at most one payment confirmation per incoming email
--   uk_customer_issue_email         at most one customer issue per incoming email
--   uk_mailbox_sync_state_folder    one checkpoint/lease row per mailbox folder
-- Foreign keys are deliberately not declared to invoice/client (plain references, as
-- invoice_delivery and invoice_approval_history do); child tables reference their parent.
--
-- Run:  mysql --database=<ar_db> < V20__incoming_email_payment_confirmation_customer_issue.sql
-- =====================================================================

CREATE TABLE IF NOT EXISTS mailbox_sync_state (
    mailbox_sync_state_id    BINARY(16)    NOT NULL,
    mailbox                  VARCHAR(255)  NOT NULL,
    folder                   VARCHAR(100)  NOT NULL,
    uid_validity             BIGINT        NULL,
    last_processed_uid       BIGINT        NULL,
    lease_owner              VARCHAR(100)  NULL,
    lease_until              DATETIME(6)   NULL,
    last_sync_started_at     DATETIME(6)   NULL,
    last_successful_sync_at  DATETIME(6)   NULL,
    last_error_at            DATETIME(6)   NULL,
    last_error               VARCHAR(500)  NULL,
    version                  BIGINT        NULL,
    created_at               DATETIME(6)   NOT NULL,
    updated_at               DATETIME(6)   NULL,
    PRIMARY KEY (mailbox_sync_state_id),
    CONSTRAINT uk_mailbox_sync_state_folder UNIQUE (mailbox, folder)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS incoming_email (
    incoming_email_id        BINARY(16)    NOT NULL,
    mailbox                  VARCHAR(255)  NOT NULL,
    folder                   VARCHAR(100)  NOT NULL,
    uid_validity             BIGINT        NOT NULL,
    uid                      BIGINT        NOT NULL,
    message_id               VARCHAR(512)  NULL,
    in_reply_to              VARCHAR(1000) NULL,
    references_header        TEXT          NULL,
    from_address             VARCHAR(320)  NULL,
    from_name                VARCHAR(255)  NULL,
    to_addresses             VARCHAR(2000) NULL,
    cc_addresses             VARCHAR(2000) NULL,
    subject                  VARCHAR(1000) NULL,
    body_text                MEDIUMTEXT    NULL,
    body_html                MEDIUMTEXT    NULL,
    body_truncated           BIT(1)        NOT NULL DEFAULT 0,
    received_at              DATETIME(6)   NULL,
    sent_at                  DATETIME(6)   NULL,
    matched_invoice_id       BINARY(16)    NULL,
    matched_client_id        BINARY(16)    NULL,
    match_outcome            VARCHAR(30)   NULL,
    match_detail             VARCHAR(500)  NULL,
    classification           VARCHAR(30)   NULL,
    classification_reason    VARCHAR(1000) NULL,
    classified_by            VARCHAR(100)  NULL,
    classified_by_user_id    BIGINT        NULL,
    processing_status        VARCHAR(20)   NOT NULL,
    ignore_reason            VARCHAR(30)   NULL,
    processing_attempts      INT           NOT NULL DEFAULT 0,
    processing_started_at    DATETIME(6)   NULL,
    next_retry_at            DATETIME(6)   NULL,
    processing_error         VARCHAR(1000) NULL,
    processed_at             DATETIME(6)   NULL,
    version                  BIGINT        NULL,
    created_at               DATETIME(6)   NOT NULL,
    updated_at               DATETIME(6)   NULL,
    PRIMARY KEY (incoming_email_id),
    CONSTRAINT uk_incoming_email_mailbox_uid UNIQUE (mailbox, folder, uid_validity, uid),
    INDEX idx_incoming_email_message_id (message_id),
    INDEX idx_incoming_email_status (processing_status),
    INDEX idx_incoming_email_invoice (matched_invoice_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS incoming_email_attachment (
    incoming_email_attachment_id BINARY(16)   NOT NULL,
    incoming_email_id        BINARY(16)    NOT NULL,
    original_file_name       VARCHAR(255)  NULL,
    stored_file_name         VARCHAR(100)  NOT NULL,
    content_type             VARCHAR(100)  NULL,
    declared_content_type    VARCHAR(255)  NULL,
    size_bytes               BIGINT        NULL,
    checksum_sha256          VARCHAR(64)   NULL,
    inline_part              BIT(1)        NOT NULL DEFAULT 0,
    accepted                 BIT(1)        NOT NULL,
    rejection_reason         VARCHAR(255)  NULL,
    content                  LONGBLOB      NULL,
    download_count           INT           NOT NULL DEFAULT 0,
    last_downloaded_at       DATETIME(6)   NULL,
    last_downloaded_by       VARCHAR(100)  NULL,
    created_at               DATETIME(6)   NOT NULL,
    PRIMARY KEY (incoming_email_attachment_id),
    INDEX idx_incoming_email_attachment_email (incoming_email_id),
    CONSTRAINT fk_incoming_email_attachment_email FOREIGN KEY (incoming_email_id)
        REFERENCES incoming_email (incoming_email_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS payment_confirmation (
    payment_confirmation_id  BINARY(16)    NOT NULL,
    invoice_id               BINARY(16)    NOT NULL,
    invoice_number           VARCHAR(30)   NULL,
    client_id                BINARY(16)    NULL,
    incoming_email_id        BINARY(16)    NOT NULL,
    reported_amount          DECIMAL(19,2) NULL,
    reported_currency        VARCHAR(10)   NULL,
    reported_payment_date    DATE          NULL,
    transaction_reference    VARCHAR(100)  NULL,
    payment_method           VARCHAR(50)   NULL,
    bank_reference           VARCHAR(100)  NULL,
    client_remarks           VARCHAR(2000) NULL,
    receipt_count            INT           NOT NULL,
    evidence_missing         BIT(1)        NOT NULL,
    status                   VARCHAR(30)   NOT NULL,
    created_at               DATETIME(6)   NOT NULL,
    updated_at               DATETIME(6)   NULL,
    PRIMARY KEY (payment_confirmation_id),
    CONSTRAINT uk_payment_confirmation_email UNIQUE (incoming_email_id),
    INDEX idx_payment_confirmation_invoice (invoice_id),
    INDEX idx_payment_confirmation_status (status),
    CONSTRAINT fk_payment_confirmation_email FOREIGN KEY (incoming_email_id)
        REFERENCES incoming_email (incoming_email_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS customer_issue (
    customer_issue_id        BINARY(16)    NOT NULL,
    invoice_id               BINARY(16)    NOT NULL,
    invoice_number           VARCHAR(30)   NULL,
    client_id                BINARY(16)    NULL,
    incoming_email_id        BINARY(16)    NOT NULL,
    category                 VARCHAR(30)   NOT NULL,
    reported_reason          VARCHAR(4000) NULL,
    priority                 VARCHAR(10)   NOT NULL,
    status                   VARCHAR(20)   NOT NULL,
    assigned_to_user_id      BIGINT        NULL,
    assigned_to_name         VARCHAR(100)  NULL,
    assigned_at              DATETIME(6)   NULL,
    resolution_status        VARCHAR(30)   NOT NULL,
    resolution_text          VARCHAR(4000) NULL,
    resolution_recorded_by   VARCHAR(100)  NULL,
    resolution_recorded_by_user_id BIGINT  NULL,
    resolution_recorded_at   DATETIME(6)   NULL,
    resolution_approved_by   VARCHAR(100)  NULL,
    resolution_approved_by_user_id BIGINT  NULL,
    resolution_approved_at   DATETIME(6)   NULL,
    response_recipient       VARCHAR(320)  NULL,
    response_message_id      VARCHAR(512)  NULL,
    response_sent_at         DATETIME(6)   NULL,
    response_failure_reason  VARCHAR(500)  NULL,
    response_attempts        INT           NOT NULL DEFAULT 0,
    closed_at                DATETIME(6)   NULL,
    closed_by                VARCHAR(100)  NULL,
    version                  BIGINT        NULL,
    created_at               DATETIME(6)   NOT NULL,
    updated_at               DATETIME(6)   NULL,
    PRIMARY KEY (customer_issue_id),
    CONSTRAINT uk_customer_issue_email UNIQUE (incoming_email_id),
    INDEX idx_customer_issue_invoice (invoice_id),
    INDEX idx_customer_issue_status (status),
    INDEX idx_customer_issue_response_message (response_message_id),
    CONSTRAINT fk_customer_issue_email FOREIGN KEY (incoming_email_id)
        REFERENCES incoming_email (incoming_email_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS customer_issue_event (
    customer_issue_event_id  BINARY(16)    NOT NULL,
    customer_issue_id        BINARY(16)    NOT NULL,
    event_type               VARCHAR(30)   NOT NULL,
    from_status              VARCHAR(20)   NULL,
    to_status                VARCHAR(20)   NULL,
    note                     VARCHAR(4000) NULL,
    actor_user_id            BIGINT        NULL,
    actor_name               VARCHAR(100)  NULL,
    occurred_at              DATETIME(6)   NOT NULL,
    PRIMARY KEY (customer_issue_event_id),
    INDEX idx_customer_issue_event_issue (customer_issue_id),
    CONSTRAINT fk_customer_issue_event_issue FOREIGN KEY (customer_issue_id)
        REFERENCES customer_issue (customer_issue_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS customer_issue_document (
    customer_issue_document_id BINARY(16)  NOT NULL,
    customer_issue_id        BINARY(16)    NOT NULL,
    original_file_name       VARCHAR(255)  NULL,
    stored_file_name         VARCHAR(100)  NOT NULL,
    content_type             VARCHAR(100)  NOT NULL,
    size_bytes               BIGINT        NOT NULL,
    checksum_sha256          VARCHAR(64)   NOT NULL,
    content                  LONGBLOB      NOT NULL,
    include_in_response      BIT(1)        NOT NULL,
    uploaded_by              VARCHAR(100)  NULL,
    uploaded_by_user_id      BIGINT        NULL,
    download_count           INT           NOT NULL DEFAULT 0,
    last_downloaded_at       DATETIME(6)   NULL,
    last_downloaded_by       VARCHAR(100)  NULL,
    created_at               DATETIME(6)   NOT NULL,
    PRIMARY KEY (customer_issue_document_id),
    INDEX idx_customer_issue_document_issue (customer_issue_id),
    CONSTRAINT fk_customer_issue_document_issue FOREIGN KEY (customer_issue_id)
        REFERENCES customer_issue (customer_issue_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
