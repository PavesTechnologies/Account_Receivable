-- =====================================================================
-- V37 - Exchange-rate validity period: effective_from / effective_to
-- =====================================================================
-- DEPENDS ON: V9_1 (currency_exchange_rate), V32 (its approval workflow). V32 must be fully applied first, including
-- its NULL relaxation of approved_by / approved_at (check it before running this script; see the checks below).
--
-- A rate was valid on exactly one day (effective_date). It now has a validity period, both days inclusive:
--   * effective_from / effective_to are ADDED. effective_date is KEPT (nothing is dropped or renamed): it stays the
--     start of the period (the application always writes effective_from into it), so the unique key
--     uk_currency_exchange_rate_pair_date (one row per pair and start date) and every report that reads it keep working.
--   * every EXISTING row becomes the one-day period of its own date: effective_from = effective_to = effective_date.
--     That is exactly the meaning it had before, so no invoice, GST snapshot or lookup changes. Only the two new, still
--     empty columns are written; no existing value is changed and no row is deleted. Approval history
--     (status, approved_by / approved_at, revision, tax_audit_event) is untouched.
--   * the columns stay NULLable so an application instance that predates this release can still insert rows during a
--     rolling deploy; the application treats a NULL as the one-day period of effective_date.
--   * a CHECK keeps effective_to on or after effective_from (MySQL 8.0.16+ enforces CHECK constraints).
--   * a lookup index for "approved rate of this pair whose period contains the invoice date".
--
-- Overlap between APPROVED periods of the same pair is refused by the application at submission and, under a
-- SELECT ... FOR UPDATE lock on the pair's rows, at approval (MySQL has no exclusion constraint).
--
-- NOT executed by the application (Flyway is disabled by default, G-27): run by hand by a DBA, once. Where Hibernate
-- (ddl-auto=update) has already added effective_from / effective_to, skip the ALTER TABLE ... ADD COLUMN statement and
-- run the rest (the backfill only fills rows whose new columns are still empty, so it is safe to re-run).
--
-- Before running (read-only):
--   SELECT version, description, success FROM flyway_schema_history ORDER BY installed_rank;   -- if Flyway is used
--   SHOW COLUMNS FROM currency_exchange_rate;              -- approved_by / approved_at must be Null = YES (V32)
--   SELECT COUNT(*) FROM currency_exchange_rate;           -- compare with the row count after the script
--
-- Run:  mysql --database=<ar_db> < V37__exchange_rate_effective_range.sql
-- =====================================================================

ALTER TABLE currency_exchange_rate
    ADD COLUMN effective_from DATE NULL,
    ADD COLUMN effective_to   DATE NULL;

-- reviewed backfill (MigrationScriptsTest.REVIEWED_BACKFILLS): fills only the new, empty columns from effective_date
UPDATE currency_exchange_rate SET effective_from = effective_date, effective_to = effective_date WHERE effective_from IS NULL AND effective_to IS NULL;

ALTER TABLE currency_exchange_rate
    ADD CONSTRAINT chk_currency_exchange_rate_effective_range
        CHECK (effective_from IS NULL OR effective_to IS NULL OR effective_to >= effective_from);

CREATE INDEX idx_currency_exchange_rate_range
    ON currency_exchange_rate (source_currency, target_currency, status, effective_from, effective_to);

-- After running (read-only): every row has a one-day period equal to its old date, and nothing else changed.
--   SELECT COUNT(*) FROM currency_exchange_rate
--    WHERE effective_from IS NULL OR effective_to IS NULL
--       OR effective_from <> effective_date OR effective_to < effective_from;              -- expect 0
