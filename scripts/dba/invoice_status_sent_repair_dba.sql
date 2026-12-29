-- =====================================================================
-- DBA-REVIEWED SCRIPT - repair invoice.status = 'SENT'
-- =====================================================================
-- NOT a Flyway migration: it lives outside db/migration on purpose (G-27
-- allows only additive Flyway scripts from V12 on, and MigrationScriptsTest
-- rejects UPDATE ... SET there). Run by hand by a DBA, part by part, after
-- reading each result.
--
-- The problem
--   invoice.status holds 'SENT', which is not a constant of
--   entity_enums.invoice_generation.InvoiceStatus and never has been (the
--   lifecycle is GENERATED / PENDING_APPROVAL / APPROVED / REJECTED /
--   READY_TO_SEND). Hibernate calls Enum.valueOf on every read, so ONE such
--   row throws
--       No enum constant ...InvoiceStatus.SENT
--   and fails every query that loads an Invoice entity - the approval
--   workspace, the dashboard, receivables and the operations reports alike,
--   not only the endpoint that first reported it.
--
--   Sending is deliberately NOT an invoice status in this system: it is
--   recorded on invoice_delivery, where SENT is a valid
--   InvoiceDeliveryStatus. See the class comments on InvoiceStatus and
--   InvoiceDelivery. Nothing in the application writes 'SENT' to
--   invoice.status, so these rows came from outside it.
--
-- What this does, in this order:
--   PART A  read-only pre-checks                (nothing changes)
--   PART B  widen invoice.status if still ENUM  (guarded; loses nothing)
--   PART C  'SENT' -> 'READY_TO_SEND'           (logged, reversible)
--   PART D  backfill the missing delivery rows  (skips invoices that have one)
--   PART E  CHECK constraint                    (stops it recurring)
--   PART F  read-only post-checks
--   PART G  rollback / recovery                 (commented out)
--
-- Prerequisites:
--   1. A backup / snapshot of the database taken immediately before.
--   2. MySQL 8.0.16 or later (PART E - earlier versions parse CHECK and
--      ignore it, which would leave you believing you are protected).
--   3. Session: SET SQL_SAFE_UPDATES = 0 if the client enables safe updates
--      (PART C updates by a non-key column).
--
-- Guarantees:
--   * No DELETE, no TRUNCATE, no DROP. The only UPDATE rewrites exactly the
--     invalid value 'SENT' and nothing else; any OTHER invalid value A2
--     finds is reported for a human decision, never guessed at.
--   * Every repaired invoice is logged in dba_invoice_status_sent_repair
--     with its previous status, which makes PART C and PART D reversible.
--   * Re-runnable: a second run changes nothing that was already done.
-- =====================================================================

SET SQL_SAFE_UPDATES = 0;


-- =====================================================================
-- PART A - PRE-CHECKS (read-only). Record the results.
-- =====================================================================

-- A0. Server version - expect 8.0.16 or later for PART E.
SELECT VERSION() AS mysql_version;

-- A1. What is invoice.status physically?
--     varchar(20)  - expected; PART B is a no-op.
--     enum(...)    - the value list is frozen and shown here. If it does NOT
--                    contain READY_TO_SEND, PART C would fail on it, which is
--                    exactly what PART B fixes first.
SELECT column_name, column_type, is_nullable
FROM information_schema.columns
WHERE table_schema = DATABASE() AND table_name = 'invoice' AND column_name = 'status';

-- A2. Every status value present. Anything outside the five valid ones breaks
--     every read of an Invoice. This script repairs 'SENT' only - if another
--     invalid value appears here, STOP and agree its correct status with
--     Finance before going on.
SELECT status,
       COUNT(*) AS invoices,
       status IN ('GENERATED', 'PENDING_APPROVAL', 'APPROVED', 'REJECTED', 'READY_TO_SEND') AS is_valid
FROM invoice
GROUP BY status
ORDER BY is_valid, invoices DESC;

-- A3. The rows PART C will repair, with the facts behind the decision:
--       has_document  - its PDF was finalized (what READY_TO_SEND means)
--       delivery_rows - whether the send is already recorded properly
--     An invoice with has_document = 0 is still repaired (its status must be
--     readable), but note it: READY_TO_SEND without a stored document means
--     the document step was never completed and may need re-generating.
SELECT v.invoice_number,
       v.status,
       v.generated_at,
       v.email AS frozen_client_email,
       (SELECT COUNT(*) FROM invoice_document d WHERE d.invoice_id = v.invoice_id)  AS has_document,
       (SELECT COUNT(*) FROM invoice_delivery  l WHERE l.invoice_id = v.invoice_id) AS delivery_rows,
       (SELECT GROUP_CONCAT(DISTINCT l.status)
          FROM invoice_delivery l WHERE l.invoice_id = v.invoice_id)                AS delivery_statuses
FROM invoice v
WHERE v.status = 'SENT'
ORDER BY v.generated_at DESC;

-- A4. The same class of corruption on the other enum-backed status columns.
--     MUST return zero rows; anything here needs its own decision and is NOT
--     touched by this script.
SELECT 'billing_snapshot.status' AS column_ref, status AS value, COUNT(*) AS rows_affected
FROM billing_snapshot
WHERE status NOT IN ('IN_PROGRESS', 'READY_FOR_TAX', 'IN_TAX', 'TAX_COMPLETED', 'INVOICED', 'CANCELLED')
GROUP BY status
UNION ALL
SELECT 'invoice_delivery.status', status, COUNT(*)
FROM invoice_delivery
WHERE status NOT IN ('PENDING', 'SENT', 'FAILED', 'UNCERTAIN', 'SIMULATED')
GROUP BY status;

-- A5. Baseline counts - keep for PART F.
SELECT (SELECT COUNT(*) FROM invoice)                            AS invoices,
       (SELECT COUNT(*) FROM invoice WHERE status = 'SENT')      AS invoices_to_repair,
       (SELECT COUNT(*) FROM invoice_delivery)                   AS delivery_rows,
       (SELECT COUNT(*) FROM invoice_document)                   AS documents;


-- =====================================================================
-- PART B - widen invoice.status if it is still a native MySQL ENUM
-- =====================================================================
-- Invoice.status declares columnDefinition = "VARCHAR(20)", but a table
-- created before that was added carries a native ENUM frozen to the
-- constants of that day - and ddl-auto=update never widens one. Converting
-- ENUM -> VARCHAR(20) keeps every existing row byte for byte (this is the
-- one widening MigrationScriptsTest allows for exactly this reason).
-- A no-op when the column is already VARCHAR.
SET @ddl := IF((SELECT data_type FROM information_schema.columns
                WHERE table_schema = DATABASE() AND table_name = 'invoice'
                  AND column_name = 'status') = 'enum',
               'ALTER TABLE invoice MODIFY COLUMN status VARCHAR(20) NOT NULL',
               'DO 0');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- B1. Confirm: expect varchar(20).
SELECT column_name, column_type
FROM information_schema.columns
WHERE table_schema = DATABASE() AND table_name = 'invoice' AND column_name = 'status';


-- =====================================================================
-- PART C - 'SENT' -> 'READY_TO_SEND' (logged)
-- =====================================================================
-- READY_TO_SEND is the correct terminal approval status: approved, document
-- finalized, ready to go to the client. The fact that it WAS sent is not lost
-- - PART D records it on invoice_delivery, where this system keeps it.
--
-- C1. Log table (not a JPA entity; Hibernate ignores it). Column types are
--     copied from invoice, so it matches the UUID storage in use; the
--     explicit primary key satisfies sql_require_primary_key.
CREATE TABLE IF NOT EXISTS dba_invoice_status_sent_repair (PRIMARY KEY (invoice_id)) AS
SELECT v.invoice_id,
       v.invoice_number,
       v.status AS previous_status,
       CAST(NULL AS DATETIME(6)) AS repaired_at,
       CAST(0 AS SIGNED) AS delivery_backfilled
FROM invoice v
WHERE 1 = 0;

-- C2. Log and repair in one transaction. If the UPDATE fails, ROLLBACK and
--     re-run C2 (the log insert is undone with it).
START TRANSACTION;

SET @repair_run_at := NOW(6);

INSERT INTO dba_invoice_status_sent_repair
    (invoice_id, invoice_number, previous_status, repaired_at, delivery_backfilled)
SELECT v.invoice_id, v.invoice_number, v.status, @repair_run_at, 0
FROM invoice v
LEFT JOIN dba_invoice_status_sent_repair r ON r.invoice_id = v.invoice_id
WHERE v.status = 'SENT'
  AND r.invoice_id IS NULL;

UPDATE invoice v
JOIN dba_invoice_status_sent_repair r
  ON r.invoice_id = v.invoice_id
 AND r.repaired_at = @repair_run_at
SET v.status = 'READY_TO_SEND'
WHERE v.status = 'SENT';

-- Expect: logged_now = last_statement_rows.
SELECT (SELECT COUNT(*) FROM dba_invoice_status_sent_repair WHERE repaired_at = @repair_run_at) AS logged_now,
       ROW_COUNT() AS last_statement_rows;

COMMIT;


-- =====================================================================
-- PART D - record the send where this system keeps it
-- =====================================================================
-- One invoice_delivery row per repaired invoice that has no SENT/SIMULATED
-- row yet, so the send is not forgotten and the invoice is not offered for an
-- ordinary re-send. Invoices that already carry one are SKIPPED.
--
-- Deliberately NOT fabricated:
--   provider_message_id stays NULL - it is the Message-ID of a message this
--                       system actually transmitted, and this one it did not.
--   sent_at             NULL, because the real send time is unknown. The row
--                       says the send happened, not when.
--   recipient_email     the invoice's own frozen client email where there is
--                       one; otherwise the marker below, never a guess.
-- resolution_reason states plainly that this row was reconstructed.
--
-- D0. invoice_delivery_id must be BINARY(16) for UUID_TO_BIN below (Hibernate 6
--     maps java.util.UUID to BINARY(16) on MySQL). If this environment differs,
--     adjust the id expression in D1 before running it.
SELECT column_name, column_type
FROM information_schema.columns
WHERE table_schema = DATABASE() AND table_name = 'invoice_delivery'
  AND column_name = 'invoice_delivery_id';

-- D1. Re-derive the run marker, so PART D also works in a fresh session (a new
--     connection loses the @repair_run_at that PART C set).
SET @repair_run_at := COALESCE(@repair_run_at,
                               (SELECT MAX(repaired_at) FROM dba_invoice_status_sent_repair));

START TRANSACTION;

INSERT INTO invoice_delivery
    (invoice_delivery_id, invoice_id, recipient_email, status, sent_at, failed_at,
     failure_reason, retry_count, provider_message_id, requested_by, requested_by_user_id,
     resolved_at, resolved_by, resolution_reason, created_at, updated_at)
SELECT UUID_TO_BIN(UUID()),
       v.invoice_id,
       COALESCE(NULLIF(v.email, ''), 'unknown-recipient@backfill.invalid'),
       'SENT',
       NULL,
       NULL,
       NULL,
       0,
       NULL,
       'DBA-REPAIR',
       NULL,
       @repair_run_at,
       'DBA-REPAIR',
       CONCAT('Reconstructed from invoice.status = ''SENT'', which is not an InvoiceStatus. ',
              'The send predates this row; its time and recipient were not recorded by this system.'),
       NOW(6),
       NOW(6)
FROM invoice v
JOIN dba_invoice_status_sent_repair r ON r.invoice_id = v.invoice_id
WHERE NOT EXISTS (
        SELECT 1 FROM invoice_delivery l
        WHERE l.invoice_id = v.invoice_id
          AND l.status IN ('SENT', 'SIMULATED'));

-- Mark which invoices got a reconstructed row, so PART G can remove exactly those.
UPDATE dba_invoice_status_sent_repair r
JOIN invoice_delivery l
  ON l.invoice_id = r.invoice_id
 AND l.requested_by = 'DBA-REPAIR'
 AND l.resolved_at = @repair_run_at
SET r.delivery_backfilled = 1;

SELECT (SELECT COUNT(*) FROM dba_invoice_status_sent_repair WHERE delivery_backfilled = 1) AS deliveries_backfilled,
       (SELECT COUNT(*) FROM dba_invoice_status_sent_repair WHERE delivery_backfilled = 0) AS already_recorded;

COMMIT;


-- =====================================================================
-- PART E - stop it happening again
-- =====================================================================
-- invoice.status is VARCHAR, so the database itself accepted 'SENT'. A CHECK
-- constraint makes whatever wrote it fail loudly at the point of writing,
-- instead of silently poisoning every later read.
--
-- Fails (changing nothing) while any invalid value remains - re-read A2 then.
-- Guarded so a re-run is a no-op.
SET @ddl := IF((SELECT COUNT(*) FROM information_schema.table_constraints
                WHERE constraint_schema = DATABASE() AND table_name = 'invoice'
                  AND constraint_name = 'ck_invoice_status') = 0,
               'ALTER TABLE invoice ADD CONSTRAINT ck_invoice_status CHECK (status IN
                   (''GENERATED'', ''PENDING_APPROVAL'', ''APPROVED'', ''REJECTED'', ''READY_TO_SEND''))',
               'DO 0');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- NOTE: when InvoiceStatus gains a constant later, this constraint must be
-- dropped and re-added with the new value in the list, in the same release
-- that deploys the code - otherwise writing the new status fails. That is the
-- intended trade-off: a loud failure at deploy time instead of a silent one in
-- production.
--
-- THIS ALREADY HAPPENED. InvoiceStatus gained SENT (sending is now recorded on
-- the invoice as well as on invoice_delivery, in one transaction) and this step
-- was missed, which left deliveries stuck PENDING after the email had reached
-- the client. Migration V26__invoice_status_check_allows_sent.sql drops and
-- re-adds the constraint with SENT in the list.
--
-- PART E above is left as it was, because it is the correct guard for a
-- database at the schema version this script was written for; V26 then widens
-- it. Do not run PART E on its own against a current database.


-- =====================================================================
-- PART F - POST-CHECKS (read-only)
-- =====================================================================

-- F1. MUST return zero rows: no unreadable status left.
SELECT status, COUNT(*) AS invoices
FROM invoice
WHERE status NOT IN ('GENERATED', 'PENDING_APPROVAL', 'APPROVED', 'REJECTED', 'READY_TO_SEND')
GROUP BY status;

-- F2. Every repaired invoice now READY_TO_SEND, and the send recorded.
SELECT v.invoice_number,
       v.status,
       r.previous_status,
       r.delivery_backfilled,
       (SELECT GROUP_CONCAT(DISTINCT l.status)
          FROM invoice_delivery l WHERE l.invoice_id = v.invoice_id) AS delivery_statuses,
       (SELECT COUNT(*) FROM invoice_document d WHERE d.invoice_id = v.invoice_id) AS has_document
FROM dba_invoice_status_sent_repair r
JOIN invoice v ON v.invoice_id = r.invoice_id
ORDER BY v.generated_at DESC;

-- F3. Compare with A5: invoices and documents UNCHANGED; delivery_rows grew by
--     exactly the number of reconstructed rows.
SELECT (SELECT COUNT(*) FROM invoice)                                                  AS invoices,
       (SELECT COUNT(*) FROM invoice_delivery)                                         AS delivery_rows,
       (SELECT COUNT(*) FROM invoice_document)                                         AS documents,
       (SELECT COUNT(*) FROM dba_invoice_status_sent_repair)                           AS invoices_repaired,
       (SELECT COUNT(*) FROM dba_invoice_status_sent_repair WHERE delivery_backfilled = 1) AS deliveries_backfilled;

-- F4. The CHECK constraint is in place.
SELECT constraint_name, check_clause
FROM information_schema.check_constraints
WHERE constraint_schema = DATABASE() AND constraint_name = 'ck_invoice_status';

-- F5. Smoke test of the query that was failing (GET /api/v1/invoices/approval-workspace).
--     Expect a row count, not an error.
SELECT COUNT(*) AS approval_workspace_invoices
FROM invoice v
WHERE EXISTS (SELECT 1 FROM invoice_approval_history h WHERE h.invoice_id = v.invoice_id);


-- =====================================================================
-- PART G - ROLLBACK / RECOVERY (commented out - run only on a decision)
-- =====================================================================
-- G1. Drop the constraint first; the old value violates it.
-- ALTER TABLE invoice DROP CHECK ck_invoice_status;
--
-- G2. Remove only the delivery rows this script reconstructed:
-- DELETE l FROM invoice_delivery l
-- JOIN dba_invoice_status_sent_repair r ON r.invoice_id = l.invoice_id
-- WHERE r.delivery_backfilled = 1 AND l.requested_by = 'DBA-REPAIR';
--
-- G3. Put the previous status back on only the invoices this script repaired:
-- UPDATE invoice v
-- JOIN dba_invoice_status_sent_repair r ON r.invoice_id = v.invoice_id
-- SET v.status = r.previous_status
-- WHERE v.status = 'READY_TO_SEND';
--     The application cannot read 'SENT' again afterwards - this is a recovery
--     path for an aborted run, not a state to leave the database in.
--
-- G4. Then rename the log table (e.g. to dba_invoice_status_sent_repair_undone)
--     before ever re-running PART C, or its primary key rejects the same rows.
--
-- G5. PART B needs no rollback: VARCHAR(20) is what the entity declares, and
--     narrowing back to a native ENUM is what caused this class of bug.
-- =====================================================================
