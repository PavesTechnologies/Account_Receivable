-- =====================================================================
-- V34 - Customer TDS on foreign-currency invoices (INR is the source of truth)
-- =====================================================================
-- DEPENDS ON: V30 (customer_tds_deduction, invoice_expected_tds), V31 (invoice_tax_snapshot exchange-rate columns),
--             V33 (customer TDS acceptance).
--
-- Customer TDS is deducted, deposited and certified in INR. For an invoice in another currency the INR amount the
-- customer deducted is stored as entered (deducted_amount_inr) and translated into the invoice currency with the
-- exchange rate frozen on the invoice's GST snapshot at approval (exchange_rate / _id / _revision / _date are copied
-- from invoice_tax_snapshot). deducted_amount / base_amount / rate_variance_amount keep their meaning - invoice
-- currency, the amounts that settle the invoice - so outstanding, aging, ledger and reconciliation of the invoice are
-- unchanged and nothing is counted twice. There is no separate TDS exchange-rate configuration.
--
-- invoice_expected_tds gains the same INR figures for the (informational) expected TDS of a foreign-currency invoice.
--
--   * Every column is NULLABLE; no existing column, key, check or value changes; no row is deleted.
--   * Before this version TDS could only be recorded on INR invoices, so every existing deduction is INR: its INR
--     amounts are backfilled from its own amounts (rate columns stay NULL - no conversion). The application also
--     treats a NULL deducted_amount_inr on an INR row as deducted_amount, so a database where Hibernate
--     (ddl-auto=update) added the columns without this backfill reports the same figures.
--   * invoice_expected_tds rows are not backfilled: for INR invoices the INR figures equal the stored ones (the
--     application reads them so); a foreign-currency invoice's old "not computed" row is recomputed on read from its
--     frozen snapshot rate.
--
-- NOT executed by the application (Flyway is disabled by default, G-27): run by hand by a DBA, once, BEFORE deploying
-- the application version that uses it. Where Hibernate (ddl-auto=update) already added a column, skip that ADD COLUMN
-- - but still run the UPDATE (it is idempotent).
--
-- Run:  mysql --database=<ar_db> < V34__foreign_currency_customer_tds.sql
-- =====================================================================

ALTER TABLE customer_tds_deduction
    ADD COLUMN deducted_amount_inr       DECIMAL(19,2) NULL,
    ADD COLUMN base_amount_inr           DECIMAL(19,2) NULL,
    ADD COLUMN rate_variance_amount_inr  DECIMAL(19,2) NULL,
    ADD COLUMN exchange_rate             DECIMAL(19,8) NULL,
    ADD COLUMN exchange_rate_id          VARCHAR(36)   NULL,
    ADD COLUMN exchange_rate_revision    INT           NULL,
    ADD COLUMN exchange_rate_date        DATE          NULL;

-- Existing deductions are INR: their INR amounts are their own amounts.
UPDATE customer_tds_deduction
   SET deducted_amount_inr      = deducted_amount,
       base_amount_inr          = base_amount,
       rate_variance_amount_inr = rate_variance_amount
 WHERE UPPER(currency_code) = 'INR'
   AND deducted_amount_inr IS NULL;

ALTER TABLE invoice_expected_tds
    ADD COLUMN base_amount_inr           DECIMAL(19,2) NULL,
    ADD COLUMN expected_amount_inr       DECIMAL(19,2) NULL,
    ADD COLUMN exchange_rate             DECIMAL(19,8) NULL,
    ADD COLUMN exchange_rate_id          VARCHAR(36)   NULL,
    ADD COLUMN exchange_rate_revision    INT           NULL,
    ADD COLUMN exchange_rate_date        DATE          NULL;
