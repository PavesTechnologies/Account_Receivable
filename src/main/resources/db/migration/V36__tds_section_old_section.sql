-- =====================================================================
-- V36 - Old-section reference on the TDS section master (Income-tax Act, 1961 equivalent)
-- =====================================================================
-- DEPENDS ON: the tds_section_configuration table (tax compliance, Level 1A).
--
-- Each TDS section version may record its Income-tax Act, 1961 equivalent (e.g. 194J for 393(1) Table 6(iii)),
-- shown on the TDS Configuration screen and accepted by the Excel import. Reference only: no calculation reads it.
--
--   * Additive: one NULLABLE column; no existing column, key, check or value changes; no row is deleted.
--   * Existing sections keep NULL until a new version records the reference.
--
-- NOT executed by the application (Flyway is disabled by default, G-27): run by hand by a DBA, once, BEFORE deploying
-- the application version that uses it. Where Hibernate (ddl-auto=update) already added the column, skip it.
--
-- Run:  mysql --database=<ar_db> < V36__tds_section_old_section.sql
-- =====================================================================

ALTER TABLE tds_section_configuration
    ADD COLUMN old_section VARCHAR(20) NULL;
