-- =====================================================================
-- V33 - Customer TDS: Finance acceptance of TDS claims and TDS verification follow-ups
-- =====================================================================
-- DEPENDS ON: V23 (customer_follow_up), V30 (customer_tds_deduction).
--
-- customer_tds_deduction gains the Finance decision on a customer's TDS claim. With
-- ar.tax-compliance.tds-acceptance-required=true a recorded deduction is a claim (status PENDING_ACCEPTANCE) that
-- settles nothing until another user accepts it (status ACTIVE, accepted_* filled) or rejects it (status REJECTED,
-- rejected_* filled). Status values are text in the existing VARCHAR columns: no column type changes.
--   * accepted_at is when the deduction started to settle the invoice (as-of aging / ledger / DSO). Every EXISTING
--     ACTIVE or REVERSED row was accepted when it was recorded (the behaviour before this script), so it is backfilled
--     from recorded_at / recorded_by. The application also reads COALESCE(accepted_at, recorded_at), so a database
--     where Hibernate (ddl-auto=update) added the columns without this backfill reports the same figures.
--   * No row is deleted; no amount, status or historical value changes.
--
-- customer_follow_up gains a category (NULL = PAYMENT, every existing follow-up) and the TDS deduction a TDS
-- verification follow-up (TDS_CERTIFICATE / TDS_TAX_CREDIT / TDS_DISCREPANCY) is about. open_key holds
-- 'TDS:<deduction>:<category>' while such a follow-up is open (NULL otherwise): the unique key allows one open item per
-- deduction and category - no duplicate TDS follow-ups. Payment reminders are a separate module and are not touched.
--
-- NOT executed by the application (Flyway is disabled by default, G-27): run by hand by a DBA, once, BEFORE deploying
-- the application version that uses it. Where Hibernate (ddl-auto=update) already added a column or key, skip that
-- line - but still run the UPDATE (it is idempotent).
--
-- Run:  mysql --database=<ar_db> < V33__customer_tds_acceptance_and_follow_ups.sql
-- =====================================================================

ALTER TABLE customer_tds_deduction
    ADD COLUMN accepted_at          DATETIME(6)   NULL,
    ADD COLUMN accepted_by          VARCHAR(100)  NULL,
    ADD COLUMN accepted_by_user_id  BIGINT        NULL,
    ADD COLUMN acceptance_note      VARCHAR(1000) NULL,
    ADD COLUMN rejected_at          DATETIME(6)   NULL,
    ADD COLUMN rejected_by          VARCHAR(100)  NULL,
    ADD COLUMN rejected_by_user_id  BIGINT        NULL,
    ADD COLUMN rejection_reason     VARCHAR(1000) NULL;

-- Existing deductions were accepted on recording.
UPDATE customer_tds_deduction
   SET accepted_at = recorded_at,
       accepted_by = recorded_by,
       accepted_by_user_id = recorded_by_user_id
 WHERE accepted_at IS NULL
   AND status IN ('ACTIVE', 'REVERSED');

ALTER TABLE customer_follow_up
    ADD COLUMN category          VARCHAR(30)  NULL,
    ADD COLUMN tds_deduction_id  BINARY(16)   NULL,
    ADD COLUMN open_key          VARCHAR(80)  NULL,
    ADD CONSTRAINT uk_customer_follow_up_open_key UNIQUE (open_key),
    ADD INDEX idx_follow_up_tds_deduction (tds_deduction_id);
