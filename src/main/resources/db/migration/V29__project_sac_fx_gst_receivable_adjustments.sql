-- =====================================================================
-- V29 - Project-level SAC, INR values of GST snapshots, credit notes /
--       debit notes / write-offs (receivable adjustments)
-- =====================================================================
-- DEPENDS ON: V28 (invoice_tax_snapshot), billing_configuration,
-- billing_configuration_snapshot.
--
-- ADDITIVE ONLY: 11 nullable columns on 3 existing tables, 1 new table.
-- No existing column, index or row is changed; existing rows keep NULL:
--   * billing_configuration.sac_code - optional project SAC; NULL keeps the
--     customer / company default SAC (the V28 behaviour).
--   * billing_configuration_snapshot.previous_sac_code - rollback of edits.
--   * invoice_tax_snapshot.*_inr / exchange_rate - GST in INR. Reports treat
--     a NULL INR value of an INR document as its own amount.
--   * receivable_adjustment - only APPROVED rows change a balance.
--
-- NOT executed by the application (Flyway is disabled by default, G-27):
-- run by hand by a DBA. Not idempotent for the ALTER TABLE: run once.
--
-- Run:  mysql --database=<ar_db> < V29__project_sac_fx_gst_receivable_adjustments.sql
-- =====================================================================

ALTER TABLE billing_configuration
    ADD COLUMN sac_code VARCHAR(10) NULL;

ALTER TABLE billing_configuration_snapshot
    ADD COLUMN previous_sac_code VARCHAR(10) NULL;

ALTER TABLE invoice_tax_snapshot
    ADD COLUMN exchange_rate       DECIMAL(19,8) NULL,
    ADD COLUMN exchange_rate_date  DATE          NULL,
    ADD COLUMN taxable_amount_inr  DECIMAL(19,2) NULL,
    ADD COLUMN cgst_amount_inr     DECIMAL(19,2) NULL,
    ADD COLUMN sgst_amount_inr     DECIMAL(19,2) NULL,
    ADD COLUMN igst_amount_inr     DECIMAL(19,2) NULL,
    ADD COLUMN cess_amount_inr     DECIMAL(19,2) NULL,
    ADD COLUMN total_gst_inr       DECIMAL(19,2) NULL,
    ADD COLUMN grand_total_inr     DECIMAL(19,2) NULL;

CREATE TABLE IF NOT EXISTS receivable_adjustment (
    receivable_adjustment_id  BINARY(16)    NOT NULL,
    adjustment_number         VARCHAR(40)   NOT NULL,
    adjustment_type           VARCHAR(20)   NOT NULL,
    invoice_id                BINARY(16)    NOT NULL,
    receivable_id             BINARY(16)    NOT NULL,
    invoice_number            VARCHAR(30)   NULL,
    client_id                 BINARY(16)    NOT NULL,
    client_name               VARCHAR(255)  NULL,
    currency_code             VARCHAR(10)   NOT NULL,
    document_date             DATE          NOT NULL,
    reason                    VARCHAR(1000) NOT NULL,
    taxable_amount            DECIMAL(19,2) NOT NULL,
    cgst_amount               DECIMAL(19,2) NOT NULL,
    sgst_amount               DECIMAL(19,2) NOT NULL,
    igst_amount               DECIMAL(19,2) NOT NULL,
    cess_amount               DECIMAL(19,2) NOT NULL,
    total_gst                 DECIMAL(19,2) NOT NULL,
    total_amount              DECIMAL(19,2) NOT NULL,
    gst_basis                 VARCHAR(30)   NOT NULL,
    status                    VARCHAR(20)   NOT NULL,
    idempotency_key           VARCHAR(100)  NULL,
    created_by                VARCHAR(100)  NULL,
    created_by_user_id        BIGINT        NULL,
    created_at                DATETIME(6)   NOT NULL,
    approved_by               VARCHAR(100)  NULL,
    approved_by_user_id       BIGINT        NULL,
    approved_at               DATETIME(6)   NULL,
    approval_comment          VARCHAR(1000) NULL,
    rejected_by               VARCHAR(100)  NULL,
    rejected_at               DATETIME(6)   NULL,
    rejection_reason          VARCHAR(1000) NULL,
    cancelled_by              VARCHAR(100)  NULL,
    cancelled_by_user_id      BIGINT        NULL,
    cancelled_at              DATETIME(6)   NULL,
    cancellation_reason       VARCHAR(1000) NULL,
    version                   BIGINT        NULL,
    PRIMARY KEY (receivable_adjustment_id),
    CONSTRAINT uk_receivable_adjustment_number UNIQUE (adjustment_number),
    CONSTRAINT uk_receivable_adjustment_idempotency UNIQUE (idempotency_key),
    CONSTRAINT chk_receivable_adjustment_amounts CHECK (taxable_amount > 0 AND total_amount > 0),
    CONSTRAINT fk_receivable_adjustment_invoice FOREIGN KEY (invoice_id) REFERENCES invoice (invoice_id),
    CONSTRAINT fk_receivable_adjustment_receivable FOREIGN KEY (receivable_id) REFERENCES receivable (receivable_id),
    INDEX idx_receivable_adjustment_receivable (receivable_id, status),
    INDEX idx_receivable_adjustment_invoice (invoice_id),
    INDEX idx_receivable_adjustment_client (client_id),
    INDEX idx_receivable_adjustment_effective (receivable_id, approved_at, cancelled_at)
);
