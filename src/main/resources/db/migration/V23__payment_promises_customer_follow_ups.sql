-- =====================================================================
-- V23 - Promise-to-Pay & customer follow-ups
-- =====================================================================
-- DEPENDS ON: V21 (receivable/payment tables used for reads), V20
-- (incoming_email, referenced optionally). Run after V20, V21, V22.
--
-- ADDITIVE ONLY: five new tables. No existing table, column or row is
-- touched. A promise is not a payment: these tables are never read by the
-- balance, ledger or aging calculations.
--
-- Revised before first execution (review round 1): added
-- payment_promise.last_observed_status and the index
-- idx_payment_allocation_receivable is reused for fulfilment attribution
-- (allocations made while a schedule is open; see PaymentPromiseService).
-- Status values now include FULFILLED_LATE (fits VARCHAR(30)); event types
-- include STATUS_CHANGED (fits VARCHAR(20)).
--
--   payment_promise               one commitment schedule per row
--     uk_payment_promise_active   one OPEN schedule per invoice (active_key = invoice id while OPEN)
--     uk_payment_promise_idempotency
--   payment_promise_installment   promised amount + date; superseded rows kept (active = 0)
--   payment_promise_event         append-only audit history
--   customer_follow_up            planned/completed communication tasks (never deleted)
--     uk_customer_follow_up_idempotency
--   customer_follow_up_event      append-only audit history (reschedules keep the previous date)
--
-- NOT executed by the application (Flyway disabled by default). Run by hand
-- by a DBA, or let Hibernate ddl-auto=update create the tables locally.
-- Rollback: DROP the five tables (child tables first); no other data is affected.
--
-- Run:  mysql --database=<ar_db> < V23__payment_promises_customer_follow_ups.sql
-- =====================================================================

CREATE TABLE IF NOT EXISTS payment_promise (
    payment_promise_id       BINARY(16)    NOT NULL,
    client_id                BINARY(16)    NOT NULL,
    client_name              VARCHAR(255)  NULL,
    invoice_id               BINARY(16)    NOT NULL,
    receivable_id            BINARY(16)    NOT NULL,
    invoice_number           VARCHAR(30)   NULL,
    currency_code            VARCHAR(10)   NOT NULL,
    captured_outstanding     DECIMAL(19,2) NOT NULL,
    baseline_allocated       DECIMAL(19,2) NOT NULL,
    commitment_source        VARCHAR(20)   NOT NULL,
    incoming_email_id        BINARY(16)    NULL,
    communication_reference  VARCHAR(255)  NULL,
    notes                    VARCHAR(2000) NULL,
    assigned_to_user_id      BIGINT        NULL,
    assigned_to_name         VARCHAR(100)  NULL,
    state                    VARCHAR(20)   NOT NULL,
    active_key               BINARY(16)    NULL,
    idempotency_key          VARCHAR(100)  NULL,
    final_fulfilled_amount   DECIMAL(19,2) NULL,
    final_status             VARCHAR(30)   NULL,
    last_observed_status     VARCHAR(30)   NULL,
    closed_at                DATETIME(6)   NULL,
    closed_by                VARCHAR(100)  NULL,
    close_reason             VARCHAR(1000) NULL,
    created_by               VARCHAR(100)  NULL,
    created_by_user_id       BIGINT        NULL,
    updated_by               VARCHAR(100)  NULL,
    version                  BIGINT        NULL,
    created_at               DATETIME(6)   NOT NULL,
    updated_at               DATETIME(6)   NULL,
    PRIMARY KEY (payment_promise_id),
    CONSTRAINT uk_payment_promise_active UNIQUE (active_key),
    CONSTRAINT uk_payment_promise_idempotency UNIQUE (idempotency_key),
    INDEX idx_payment_promise_client (client_id),
    INDEX idx_payment_promise_invoice (invoice_id),
    INDEX idx_payment_promise_assignee (assigned_to_user_id),
    CONSTRAINT fk_payment_promise_client FOREIGN KEY (client_id) REFERENCES client (client_id),
    CONSTRAINT fk_payment_promise_invoice FOREIGN KEY (invoice_id) REFERENCES invoice (invoice_id),
    CONSTRAINT fk_payment_promise_receivable FOREIGN KEY (receivable_id) REFERENCES receivable (receivable_id),
    CONSTRAINT fk_payment_promise_email FOREIGN KEY (incoming_email_id) REFERENCES incoming_email (incoming_email_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS payment_promise_installment (
    payment_promise_installment_id BINARY(16) NOT NULL,
    payment_promise_id       BINARY(16)    NOT NULL,
    sequence_no              INT           NOT NULL,
    promised_date            DATE          NOT NULL,
    promised_amount          DECIMAL(19,2) NOT NULL,
    active                   BIT(1)        NOT NULL,
    superseded_at            DATETIME(6)   NULL,
    created_at               DATETIME(6)   NOT NULL,
    PRIMARY KEY (payment_promise_installment_id),
    INDEX idx_promise_installment_promise (payment_promise_id, active),
    CONSTRAINT fk_promise_installment_promise FOREIGN KEY (payment_promise_id)
        REFERENCES payment_promise (payment_promise_id),
    CONSTRAINT ck_promise_installment_amount CHECK (promised_amount > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS payment_promise_event (
    payment_promise_event_id BINARY(16)    NOT NULL,
    payment_promise_id       BINARY(16)    NOT NULL,
    event_type               VARCHAR(20)   NOT NULL,
    note                     VARCHAR(4000) NULL,
    actor_user_id            BIGINT        NULL,
    actor_name               VARCHAR(100)  NULL,
    occurred_at              DATETIME(6)   NOT NULL,
    PRIMARY KEY (payment_promise_event_id),
    INDEX idx_promise_event_promise (payment_promise_id),
    CONSTRAINT fk_promise_event_promise FOREIGN KEY (payment_promise_id)
        REFERENCES payment_promise (payment_promise_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS customer_follow_up (
    customer_follow_up_id    BINARY(16)    NOT NULL,
    client_id                BINARY(16)    NOT NULL,
    client_name              VARCHAR(255)  NULL,
    invoice_id               BINARY(16)    NULL,
    invoice_number           VARCHAR(30)   NULL,
    payment_promise_id       BINARY(16)    NULL,
    assigned_to_user_id      BIGINT        NULL,
    assigned_to_name         VARCHAR(100)  NULL,
    scheduled_date           DATE          NOT NULL,
    communication_channel    VARCHAR(20)   NOT NULL,
    subject                  VARCHAR(255)  NOT NULL,
    notes                    VARCHAR(4000) NULL,
    outcome                  VARCHAR(4000) NULL,
    status                   VARCHAR(20)   NOT NULL,
    completed_at             DATETIME(6)   NULL,
    completed_by             VARCHAR(100)  NULL,
    cancelled_at             DATETIME(6)   NULL,
    cancelled_by             VARCHAR(100)  NULL,
    cancel_reason            VARCHAR(1000) NULL,
    idempotency_key          VARCHAR(100)  NULL,
    created_by               VARCHAR(100)  NULL,
    created_by_user_id       BIGINT        NULL,
    updated_by               VARCHAR(100)  NULL,
    version                  BIGINT        NULL,
    created_at               DATETIME(6)   NOT NULL,
    updated_at               DATETIME(6)   NULL,
    PRIMARY KEY (customer_follow_up_id),
    CONSTRAINT uk_customer_follow_up_idempotency UNIQUE (idempotency_key),
    INDEX idx_follow_up_client (client_id),
    INDEX idx_follow_up_status_date (status, scheduled_date),
    INDEX idx_follow_up_assignee (assigned_to_user_id),
    INDEX idx_follow_up_promise (payment_promise_id),
    CONSTRAINT fk_follow_up_client FOREIGN KEY (client_id) REFERENCES client (client_id),
    CONSTRAINT fk_follow_up_invoice FOREIGN KEY (invoice_id) REFERENCES invoice (invoice_id),
    CONSTRAINT fk_follow_up_promise FOREIGN KEY (payment_promise_id) REFERENCES payment_promise (payment_promise_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS customer_follow_up_event (
    customer_follow_up_event_id BINARY(16) NOT NULL,
    customer_follow_up_id    BINARY(16)    NOT NULL,
    event_type               VARCHAR(20)   NOT NULL,
    note                     VARCHAR(4000) NULL,
    actor_user_id            BIGINT        NULL,
    actor_name               VARCHAR(100)  NULL,
    occurred_at              DATETIME(6)   NOT NULL,
    PRIMARY KEY (customer_follow_up_event_id),
    INDEX idx_follow_up_event_follow_up (customer_follow_up_id),
    CONSTRAINT fk_follow_up_event_follow_up FOREIGN KEY (customer_follow_up_id)
        REFERENCES customer_follow_up (customer_follow_up_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
