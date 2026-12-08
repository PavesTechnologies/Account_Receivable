-- =====================================================================
-- DBA-REVIEWED SCRIPT - backfill invoice.status = 'SENT' for invoices
-- whose delivery already reached SENT
-- =====================================================================
-- NOT a Flyway migration: it lives outside db/migration on purpose (G-27
-- allows only additive Flyway scripts from V12 on, and MigrationScriptsTest
-- rejects UPDATE ... SET there). Run by hand by a DBA after reading PART A.
--
-- The problem
--   invoice_delivery rows exist with status = 'SENT' while their invoice is
--   still 'READY_TO_SEND'. Two causes, both now closed:
--
--     1. Those deliveries were recorded before
--        InvoiceDeliveryServiceImpl#markInvoiceSent existed, so nothing ever
--        moved the invoice.
--     2. invoice_status_sent_repair_dba.sql (PART C) deliberately rewrote
--        'SENT' -> 'READY_TO_SEND' at a time when 'SENT' was genuinely not
--        an InvoiceStatus constant. It has since become one, so that repair
--        is obsolete for the rows it logged in
--        dba_invoice_status_sent_repair (previous_status = 'SENT').
--
--   Either way the invoice has been delivered to the client - a SENT
--   delivery row and, in every case checked, a receivable - so 'SENT' is
--   its correct status. Leaving it READY_TO_SEND misreports it in the
--   approval workspace and the dashboards.
--
-- Prerequisites:
--   1. db/migration/V26__invoice_status_check_allows_sent.sql applied first.
--      Without it ck_invoice_status rejects 'SENT' and PART C fails loudly.
--   2. A backup / snapshot of the database taken immediately before.
--   3. SET SQL_SAFE_UPDATES = 0 (PART C updates by a non-key column).
--
-- Guarantees:
--   * No DELETE, no TRUNCATE, no DROP. No email is sent: this touches
--     invoice.status only, never invoice_delivery.
--   * Only invoices that ALREADY have a SENT delivery are touched, and only
--     from 'READY_TO_SEND'. Any other status is left alone.
--   * Every row changed is logged with its previous status in
--     dba_invoice_status_sent_backfill, which makes PART C reversible
--     (PART E).
--   * Re-runnable: a second run matches no rows and changes nothing.
-- =====================================================================

SET SQL_SAFE_UPDATES = 0;


-- =====================================================================
-- PART A - PRE-CHECKS (read-only). Record the results.
-- =====================================================================

-- A1. The constraint must already allow 'SENT' (V26). Expect the check
--     clause to contain SENT; if it does not, STOP and apply V26 first.
SELECT cc.constraint_name, cc.check_clause
FROM information_schema.check_constraints cc
JOIN information_schema.table_constraints tc
  ON tc.constraint_schema = cc.constraint_schema
 AND tc.constraint_name = cc.constraint_name
WHERE cc.constraint_schema = DATABASE() AND tc.table_name = 'invoice';

-- A2. The rows PART C will change, with the facts behind the decision:
--       has_receivable - the invoice was already treated as delivered
--       was_repaired   - it was 'SENT' before invoice_status_sent_repair_dba
--     Review this list with Finance before running PART C.
SELECT i.invoice_number,
       i.status AS current_status,
       d.sent_at,
       d.resolved_by,
       (SELECT COUNT(*) FROM receivable r WHERE r.invoice_id = i.invoice_id) AS has_receivable,
       (SELECT COUNT(*) FROM dba_invoice_status_sent_repair x
         WHERE x.invoice_id = i.invoice_id)                                  AS was_repaired
FROM invoice i
JOIN invoice_delivery d ON d.invoice_id = i.invoice_id AND d.status = 'SENT'
WHERE i.status = 'READY_TO_SEND'
ORDER BY d.sent_at;

-- A3. Any invoice with a SENT delivery whose status is neither
--     READY_TO_SEND nor SENT. PART C does NOT touch these. If this returns
--     rows, STOP and agree each one with Finance.
SELECT i.invoice_number, i.status, d.sent_at
FROM invoice i
JOIN invoice_delivery d ON d.invoice_id = i.invoice_id AND d.status = 'SENT'
WHERE i.status NOT IN ('READY_TO_SEND', 'SENT');


-- =====================================================================
-- PART B - the log table (created once; keeps PART C reversible)
-- =====================================================================
CREATE TABLE IF NOT EXISTS dba_invoice_status_sent_backfill (
    invoice_id      BINARY(16)   NOT NULL PRIMARY KEY,
    invoice_number  VARCHAR(100) NULL,
    previous_status VARCHAR(20)  NOT NULL,
    delivery_sent_at DATETIME(6) NULL,
    backfilled_at   DATETIME(6)  NOT NULL
);


-- =====================================================================
-- PART C - READY_TO_SEND -> SENT, logged first
-- =====================================================================

-- C1. Log what is about to change (skips anything logged by an earlier run).
INSERT INTO dba_invoice_status_sent_backfill
    (invoice_id, invoice_number, previous_status, delivery_sent_at, backfilled_at)
SELECT i.invoice_id, i.invoice_number, i.status, MAX(d.sent_at), NOW(6)
FROM invoice i
JOIN invoice_delivery d ON d.invoice_id = i.invoice_id AND d.status = 'SENT'
WHERE i.status = 'READY_TO_SEND'
  AND NOT EXISTS (SELECT 1 FROM dba_invoice_status_sent_backfill b
                   WHERE b.invoice_id = i.invoice_id)
GROUP BY i.invoice_id, i.invoice_number, i.status;

-- C2. Move them. The EXISTS clause is the same set as C1's.
UPDATE invoice i
SET i.status = 'SENT'
WHERE i.status = 'READY_TO_SEND'
  AND EXISTS (SELECT 1 FROM invoice_delivery d
               WHERE d.invoice_id = i.invoice_id AND d.status = 'SENT');


-- =====================================================================
-- PART D - POST-CHECKS (read-only)
-- =====================================================================

-- D1. Expect zero rows: no SENT delivery should be left on a READY_TO_SEND
--     invoice.
SELECT COUNT(*) AS still_mismatched
FROM invoice i
JOIN invoice_delivery d ON d.invoice_id = i.invoice_id AND d.status = 'SENT'
WHERE i.status = 'READY_TO_SEND';

-- D2. Expect zero rows: no invoice should be SENT without a SENT delivery.
SELECT COUNT(*) AS sent_without_delivery
FROM invoice i
WHERE i.status = 'SENT'
  AND NOT EXISTS (SELECT 1 FROM invoice_delivery d
                   WHERE d.invoice_id = i.invoice_id AND d.status = 'SENT');

-- D3. The resulting distribution.
SELECT status, COUNT(*) AS invoices FROM invoice GROUP BY status;


-- =====================================================================
-- PART E - ROLLBACK (commented out; run only to undo PART C)
-- =====================================================================
-- UPDATE invoice i
-- JOIN dba_invoice_status_sent_backfill b ON b.invoice_id = i.invoice_id
-- SET i.status = b.previous_status
-- WHERE i.status = 'SENT';
-- DELETE FROM dba_invoice_status_sent_backfill;
