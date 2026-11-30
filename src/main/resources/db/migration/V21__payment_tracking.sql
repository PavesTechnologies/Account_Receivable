-- =====================================================================
-- V21 - Payment Tracking (Outstanding Receivables phase 2)
-- =====================================================================
-- DEPENDS ON: V20 (payment_confirmation must exist). Run V20 first.
--
-- ADDITIVE ONLY:
--   * payment_confirmation: 8 new nullable columns (verification result).
--   * 5 new tables: payment, payment_allocation, payment_reversal,
--     payment_event, payment_document.
-- No existing column, index or row is changed. receivable is NOT altered:
-- Payment Tracking updates its existing outstanding_balance and status
-- (OUTSTANDING / PARTIALLY_PAID / SETTLED) at run time.
--
-- NOT executed by the application (Flyway is disabled by default, G-27):
-- run by hand by a DBA, or let Hibernate (ddl-auto=update) create the same
-- objects in a local environment. Not idempotent for the ALTER TABLE: run once.
--
-- Duplicate protection (database level):
--   uk_payment_reference_key      one live payment per (client, transaction reference / UTR)
--   uk_payment_confirmation       one non-rejected payment per client confirmation
--   uk_payment_idempotency_key    one payment per create request key
--   uk_payment_allocation_request one allocation per (payment, invoice, request key)
--   uk_payment_reversal_active    at most one pending/completed reversal per payment
--
-- Run:  mysql --database=<ar_db> < V21__payment_tracking.sql
-- =====================================================================

ALTER TABLE payment_confirmation
    ADD COLUMN payment_id            BINARY(16)    NULL,
    ADD COLUMN verified_by           VARCHAR(100)  NULL,
    ADD COLUMN verified_by_user_id   BIGINT        NULL,
    ADD COLUMN verified_at           DATETIME(6)   NULL,
    ADD COLUMN verification_remarks  VARCHAR(2000) NULL,
    ADD COLUMN rejection_reason      VARCHAR(2000) NULL,
    ADD COLUMN rejected_by           VARCHAR(100)  NULL,
    ADD COLUMN rejected_at           DATETIME(6)   NULL;

CREATE TABLE IF NOT EXISTS payment (
    payment_id               BINARY(16)    NOT NULL,
    client_id                BINARY(16)    NOT NULL,
    client_name              VARCHAR(255)  NULL,
    payment_date             DATE          NOT NULL,
    value_date               DATE          NULL,
    amount                   DECIMAL(19,2) NOT NULL,
    currency_code            VARCHAR(10)   NOT NULL,
    payment_method           VARCHAR(30)   NOT NULL,
    bank_account_reference   VARCHAR(100)  NULL,
    transaction_reference    VARCHAR(100)  NULL,
    reference_key            VARCHAR(160)  NULL,
    payer_name               VARCHAR(255)  NULL,
    payer_details            VARCHAR(500)  NULL,
    payment_confirmation_id  BINARY(16)    NULL,
    confirmation_key         BINARY(16)    NULL,
    remarks                  VARCHAR(2000) NULL,
    status                   VARCHAR(20)   NOT NULL,
    idempotency_key          VARCHAR(100)  NULL,
    created_by               VARCHAR(100)  NULL,
    created_by_user_id       BIGINT        NULL,
    verified_by              VARCHAR(100)  NULL,
    verified_by_user_id      BIGINT        NULL,
    verified_at              DATETIME(6)   NULL,
    verification_remarks     VARCHAR(2000) NULL,
    submitted_at             DATETIME(6)   NULL,
    approved_by              VARCHAR(100)  NULL,
    approved_by_user_id      BIGINT        NULL,
    approved_at              DATETIME(6)   NULL,
    approval_comment         VARCHAR(1000) NULL,
    rejected_by              VARCHAR(100)  NULL,
    rejected_at              DATETIME(6)   NULL,
    rejection_reason         VARCHAR(1000) NULL,
    posted_by                VARCHAR(100)  NULL,
    posted_by_user_id        BIGINT        NULL,
    posted_at                DATETIME(6)   NULL,
    reversed_at              DATETIME(6)   NULL,
    version                  BIGINT        NULL,
    created_at               DATETIME(6)   NOT NULL,
    updated_at               DATETIME(6)   NULL,
    PRIMARY KEY (payment_id),
    CONSTRAINT uk_payment_reference_key UNIQUE (reference_key),
    CONSTRAINT uk_payment_confirmation UNIQUE (confirmation_key),
    CONSTRAINT uk_payment_idempotency_key UNIQUE (idempotency_key),
    INDEX idx_payment_client (client_id),
    INDEX idx_payment_status (status),
    INDEX idx_payment_confirmation_link (payment_confirmation_id),
    CONSTRAINT fk_payment_client FOREIGN KEY (client_id) REFERENCES client (client_id),
    CONSTRAINT fk_payment_confirmation FOREIGN KEY (payment_confirmation_id)
        REFERENCES payment_confirmation (payment_confirmation_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS payment_allocation (
    payment_allocation_id    BINARY(16)    NOT NULL,
    payment_id               BINARY(16)    NOT NULL,
    invoice_id               BINARY(16)    NOT NULL,
    receivable_id            BINARY(16)    NOT NULL,
    invoice_number           VARCHAR(30)   NULL,
    amount                   DECIMAL(19,2) NOT NULL,
    status                   VARCHAR(20)   NOT NULL,
    idempotency_key          VARCHAR(100)  NULL,
    allocated_by             VARCHAR(100)  NULL,
    allocated_by_user_id     BIGINT        NULL,
    allocated_at             DATETIME(6)   NOT NULL,
    unallocated_by           VARCHAR(100)  NULL,
    unallocated_at           DATETIME(6)   NULL,
    unallocation_reason      VARCHAR(1000) NULL,
    payment_reversal_id      BINARY(16)    NULL,
    version                  BIGINT        NULL,
    PRIMARY KEY (payment_allocation_id),
    CONSTRAINT uk_payment_allocation_request UNIQUE (payment_id, invoice_id, idempotency_key),
    INDEX idx_payment_allocation_payment (payment_id),
    INDEX idx_payment_allocation_receivable (receivable_id),
    INDEX idx_payment_allocation_invoice (invoice_id),
    CONSTRAINT fk_payment_allocation_payment FOREIGN KEY (payment_id) REFERENCES payment (payment_id),
    CONSTRAINT fk_payment_allocation_receivable FOREIGN KEY (receivable_id) REFERENCES receivable (receivable_id),
    CONSTRAINT fk_payment_allocation_invoice FOREIGN KEY (invoice_id) REFERENCES invoice (invoice_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS payment_reversal (
    payment_reversal_id      BINARY(16)    NOT NULL,
    payment_id               BINARY(16)    NOT NULL,
    active_key               BINARY(16)    NULL,
    reason                   VARCHAR(1000) NOT NULL,
    status                   VARCHAR(20)   NOT NULL,
    requested_by             VARCHAR(100)  NULL,
    requested_by_user_id     BIGINT        NULL,
    requested_at             DATETIME(6)   NOT NULL,
    decided_by               VARCHAR(100)  NULL,
    decided_by_user_id       BIGINT        NULL,
    decided_at               DATETIME(6)   NULL,
    decision_comment         VARCHAR(1000) NULL,
    reversed_allocation_amount DECIMAL(19,2) NULL,
    completed_at             DATETIME(6)   NULL,
    version                  BIGINT        NULL,
    PRIMARY KEY (payment_reversal_id),
    CONSTRAINT uk_payment_reversal_active UNIQUE (active_key),
    INDEX idx_payment_reversal_payment (payment_id),
    CONSTRAINT fk_payment_reversal_payment FOREIGN KEY (payment_id) REFERENCES payment (payment_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS payment_event (
    payment_event_id         BINARY(16)    NOT NULL,
    payment_id               BINARY(16)    NOT NULL,
    event_type               VARCHAR(30)   NOT NULL,
    from_status              VARCHAR(20)   NULL,
    to_status                VARCHAR(20)   NULL,
    amount                   DECIMAL(19,2) NULL,
    invoice_id               BINARY(16)    NULL,
    note                     VARCHAR(2000) NULL,
    actor_user_id            BIGINT        NULL,
    actor_name               VARCHAR(100)  NULL,
    occurred_at              DATETIME(6)   NOT NULL,
    PRIMARY KEY (payment_event_id),
    INDEX idx_payment_event_payment (payment_id),
    INDEX idx_payment_event_invoice (invoice_id),
    CONSTRAINT fk_payment_event_payment FOREIGN KEY (payment_id) REFERENCES payment (payment_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS payment_document (
    payment_document_id      BINARY(16)    NOT NULL,
    payment_id               BINARY(16)    NOT NULL,
    original_file_name       VARCHAR(255)  NULL,
    stored_file_name         VARCHAR(100)  NOT NULL,
    content_type             VARCHAR(100)  NOT NULL,
    size_bytes               BIGINT        NOT NULL,
    checksum_sha256          VARCHAR(64)   NOT NULL,
    content                  LONGBLOB      NOT NULL,
    uploaded_by              VARCHAR(100)  NULL,
    uploaded_by_user_id      BIGINT        NULL,
    created_at               DATETIME(6)   NOT NULL,
    PRIMARY KEY (payment_document_id),
    INDEX idx_payment_document_payment (payment_id),
    CONSTRAINT fk_payment_document_payment FOREIGN KEY (payment_id) REFERENCES payment (payment_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
