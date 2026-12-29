-- =====================================================================
-- V35 - Deductee PAN on imported Form 168 / 26AS / AIS lines (tax-credit verification)
-- =====================================================================
-- DEPENDS ON: V30 (form26as_entry).
--
-- A tax-credit import reconciles customer TDS only when its lines carry the company's PAN
-- (ar.tax-compliance.deductee-pan) and booking status F (Final). The PAN of each imported line is kept for audit.
-- The new entry status PENDING_VERIFICATION (20 characters) fits the existing VARCHAR(20) status column.
--
--   * Additive: one NULLABLE column; no existing column, key, check or value changes; no row is deleted.
--   * Existing lines (the 7-column format without PAN) keep NULL - they never verified a PAN.
--
-- NOT executed by the application (Flyway is disabled by default, G-27): run by hand by a DBA, once, BEFORE deploying
-- the application version that uses it. Where Hibernate (ddl-auto=update) already added the column, skip it.
--
-- Run:  mysql --database=<ar_db> < V35__form26as_entry_deductee_pan.sql
-- =====================================================================

ALTER TABLE form26as_entry
    ADD COLUMN deductee_pan VARCHAR(10) NULL;
