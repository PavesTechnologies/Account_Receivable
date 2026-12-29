-- =====================================================================
-- V32 - Exchange-rate approval workflow and the frozen GST conversion record
-- =====================================================================
-- DEPENDS ON: V9_1 (currency_exchange_rate), V30 (invoice_tax_snapshot), V31 (its INR columns).
-- Numbered V32 because V28 / V29 are taken by the snapshot-resync and T&M rate-card-link scripts and V30 / V31 by the
-- GST / TDS / LUT scripts. (V20 and V21 each exist twice in this folder - a separate, older problem.)
--
-- currency_exchange_rate was storage only: every row was entered already approved by whoever typed it. It now has a
-- maker-checker lifecycle (DRAFT -> PENDING_APPROVAL -> APPROVED | REJECTED, APPROVED -> INACTIVE -> DRAFT):
--   * every EXISTING row becomes APPROVED, keeping its approved_by / approved_at (status defaults to 'APPROVED'), so
--     nothing that used a rate before changes. No row is updated or deleted by this script.
--   * approved_by and approved_at become NULLable: a draft, pending or rejected rate has no approver yet. (Relaxing
--     NOT NULL loses no data. Hibernate's ddl-auto=update never does this, so it must be run before the application
--     that creates draft rates is started.)
--   * the unique key uk_currency_exchange_rate_pair_date is KEPT: one row per (pair, date), ever. A correction reuses
--     the row (INACTIVE -> reopened as DRAFT with revision + 1) and is in the audit history (tax_audit_event).
--
-- invoice_tax_snapshot records which rate row (and revision) a GST document was converted with, so a later change to
-- the master can never alter an approved invoice. The columns are nullable: documents frozen before this script keep
-- their INR amounts and exchange_rate; INR documents need no rate row.
--
-- NOT executed by the application (Flyway is disabled by default, G-27): run by hand by a DBA, once, BEFORE deploying
-- the application version that uses it. Where Hibernate (ddl-auto=update) already added a column, skip that line.
--
-- Run:  mysql --database=<ar_db> < V32__exchange_rate_approval_workflow.sql
-- =====================================================================

ALTER TABLE currency_exchange_rate
    ADD COLUMN status                VARCHAR(20)   NOT NULL DEFAULT 'APPROVED',
    ADD COLUMN rate_source_type      VARCHAR(30)   NOT NULL DEFAULT 'MANUAL',
    ADD COLUMN source_reference      VARCHAR(500)  NULL,
    ADD COLUMN remarks               VARCHAR(1000) NULL,
    ADD COLUMN revision              INT           NOT NULL DEFAULT 1,
    ADD COLUMN created_by            VARCHAR(100)  NULL,
    ADD COLUMN created_by_user_id    BIGINT        NULL,
    ADD COLUMN submitted_by          VARCHAR(100)  NULL,
    ADD COLUMN submitted_by_user_id  BIGINT        NULL,
    ADD COLUMN submitted_at          DATETIME(6)   NULL,
    ADD COLUMN approved_by_user_id   BIGINT        NULL,
    ADD COLUMN rejected_by           VARCHAR(100)  NULL,
    ADD COLUMN rejected_at           DATETIME(6)   NULL,
    ADD COLUMN rejection_reason      VARCHAR(1000) NULL,
    ADD COLUMN deactivated_by        VARCHAR(100)  NULL,
    ADD COLUMN deactivated_at        DATETIME(6)   NULL,
    ADD COLUMN deactivation_reason   VARCHAR(1000) NULL,
    ADD COLUMN version               BIGINT        NOT NULL DEFAULT 0,
    ADD COLUMN updated_at            DATETIME(6)   NULL;

ALTER TABLE currency_exchange_rate
    MODIFY COLUMN approved_by VARCHAR(100) NULL,
    MODIFY COLUMN approved_at DATETIME(6)  NULL;

CREATE INDEX idx_currency_exchange_rate_lookup
    ON currency_exchange_rate (source_currency, target_currency, status, effective_date);

ALTER TABLE invoice_tax_snapshot
    ADD COLUMN exchange_rate_id                 VARCHAR(36)  NULL,
    ADD COLUMN exchange_rate_revision           INT          NULL,
    ADD COLUMN exchange_rate_source             VARCHAR(255) NULL,
    ADD COLUMN exchange_rate_source_type        VARCHAR(30)  NULL,
    ADD COLUMN exchange_rate_source_reference   VARCHAR(500) NULL,
    ADD COLUMN exchange_rate_policy             VARCHAR(30)  NULL,
    ADD COLUMN reporting_currency               VARCHAR(10)  NULL,
    ADD COLUMN converted_at                     DATETIME(6)  NULL,
    ADD INDEX idx_invoice_tax_snapshot_rate (exchange_rate_id),
    ADD CONSTRAINT fk_invoice_tax_snapshot_rate FOREIGN KEY (exchange_rate_id)
        REFERENCES currency_exchange_rate (exchange_rate_id);
