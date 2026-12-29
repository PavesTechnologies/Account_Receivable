-- =====================================================================
-- DBA-REVIEWED SCRIPT - PARTS C and D only, extracted from
-- V19_incremental_tm_billing_batches_dba.sql (companion of migration V19)
-- =====================================================================
-- Purpose: let one billing period hold more than one acquisition batch.
-- These two key swaps are the whole of what blocks incremental Time &
-- Material billing; the application code is already deployed and working.
--
-- Symptom this removes:
--   POST /api/billing-data-acquisition/configurations/{id}/batches returns
--   "This billing period already has a Billing Snapshot and the database does
--    not yet allow additional billing batches per period ... Nothing was
--    created."
--   (the application recognising uk_billing_snapshot_project_period /
--    uk_billing_acq_config_period on the insert and reporting it cleanly)
--
-- What this script does, in order:
--   STEP 1  read-only pre-checks          (nothing changes - read every result)
--   STEP 2  billing_acquisition key swap  (PART C of the full script)
--   STEP 3  billing_snapshot key drop     (PART D of the full script)
--   STEP 4  read-only post-checks
--   STEP 5  rollback notes                (commented out; read before STEP 3)
--
-- NOT INCLUDED (deliberately - run the full script if you need them):
--   PART B  batch_sequence backfill - optional. The application reads a NULL
--           batch_sequence as batch 1 (BillingSnapshotRepository
--           .findMaxBatchSequence uses MAX(COALESCE(batch_sequence, 1))), so
--           legacy snapshots keep working and the next batch is numbered 2.
--           Run PART B only to make the data explicit.
--   PART E  legacy expense claim backfill - only needed if expense billing was
--           used before incremental billing. Unrelated to these keys.
--
-- Prerequisites:
--   1. V19__incremental_tm_billing_batches.sql applied (STEP 1.1 confirms).
--   2. The application build containing incremental billing is deployed.
--      The previous build also keeps working until STEP 3 has run.
--   3. A backup / snapshot of the database taken immediately before.
--   4. MySQL 8.0.21 or later.
--
-- Guarantees:
--   * No DELETE, no TRUNCATE, no UPDATE. This script only adds and drops keys.
--   * Each old key is dropped only after its replacement exists, so duplicate
--     prevention never lapses.
--   * Every DDL step is guarded by its own pre-condition and is re-runnable;
--     a re-run changes nothing that was already done.
--   * Each ALTER TABLE is atomic in MySQL 8: if it fails, it changed nothing.
--     MySQL commits DDL implicitly, so the steps are independent units.
--   * Double billing of a source record stays prevented throughout by
--     uk_billing_snapshot_item_billed_source, which this script never touches.
--
-- READ THIS BEFORE STEP 3: dropping uk_billing_snapshot_project_period is
-- effectively one-way. It can be restored only while no project + period has
-- more than one snapshot - that is, only until the first second batch is
-- created. See STEP 5.
-- =====================================================================


-- =====================================================================
-- STEP 1 - PRE-CHECKS (read-only). Record every result before continuing.
-- =====================================================================

-- 1.0  Server version - expect 8.0.21 or later.
SELECT VERSION() AS mysql_version, @@sql_require_primary_key AS require_primary_key,
       @@enforce_gtid_consistency AS gtid_consistency;

-- 1.1  V19 applied? Expect 5 rows: batch_sequence and idempotency_key columns,
--      and the uk_billing_snapshot_period_batch, uk_billing_snapshot_config_idempotency
--      and idx_billing_acq_config_period indexes (index rows repeat per column).
--      STOP if the replacement keys are missing - STEP 2/3 would leave the
--      database with no duplicate prevention at all.
SELECT 'column' AS object_type, table_name, column_name AS object_name
FROM information_schema.columns
WHERE table_schema = DATABASE() AND table_name = 'billing_snapshot'
  AND column_name IN ('batch_sequence', 'idempotency_key')
UNION ALL
SELECT DISTINCT 'index', table_name, index_name
FROM information_schema.statistics
WHERE table_schema = DATABASE()
  AND index_name IN ('uk_billing_snapshot_period_batch', 'uk_billing_snapshot_config_idempotency',
                     'idx_billing_acq_config_period');

-- 1.2  Which period-level keys are still present? Before STEP 2/3 expect both
--      uk_billing_snapshot_project_period and uk_billing_acq_config_period.
--      If both are already gone, this script has been run - nothing to do.
SELECT DISTINCT table_name, index_name, non_unique
FROM information_schema.statistics
WHERE table_schema = DATABASE()
  AND index_name IN ('uk_billing_snapshot_project_period', 'uk_billing_acq_config_period',
                     'uk_billing_acq_snapshot');

-- 1.3  MUST return zero rows. Two acquisition records referencing one snapshot
--      would make STEP 2.1 fail. Resolve with Finance; do not delete here.
SELECT snapshot_id, COUNT(*) AS acquisition_records,
       GROUP_CONCAT(CONCAT(billing_period_start, '..', billing_period_end)) AS periods
FROM billing_acquisition
WHERE snapshot_id IS NOT NULL
GROUP BY snapshot_id
HAVING COUNT(*) > 1;

-- 1.4  Sanity read. If STEP 1.2 shows uk_billing_snapshot_project_period still
--      present, this MUST return zero rows - a row would mean the key is not
--      actually being enforced; stop and investigate with Finance before
--      dropping anything. If the key is already gone (a re-run of this script,
--      STEP 3 having succeeded earlier), rows here are simply the second and
--      later batches working as intended - read them, do not act on them.
SELECT project_id, billing_period_start, billing_period_end, COUNT(*) AS snapshots,
       GROUP_CONCAT(snapshot_number ORDER BY created_date) AS snapshot_numbers
FROM billing_snapshot
GROUP BY project_id, billing_period_start, billing_period_end
HAVING COUNT(*) > 1;

-- 1.5  Baseline counts - keep these for STEP 4.3. Nothing in this script
--      changes any of them.
SELECT (SELECT COUNT(*) FROM billing_snapshot)                               AS snapshots,
       (SELECT COUNT(*) FROM billing_snapshot_item)                          AS snapshot_items,
       (SELECT COUNT(*) FROM billing_acquisition)                            AS acquisition_records,
       (SELECT COUNT(*) FROM invoice)                                        AS invoices,
       (SELECT COUNT(*) FROM billing_snapshot WHERE batch_sequence IS NULL)  AS snapshots_without_batch;


-- =====================================================================
-- STEP 2 - billing_acquisition: one record per batch   (full script PART C)
-- =====================================================================

-- 2.1  Replacement key first. Does nothing if it already exists.
--      Fails (changing nothing) if STEP 1.3 returned rows.
SET @ddl := IF((SELECT COUNT(*) FROM information_schema.statistics
                WHERE table_schema = DATABASE() AND table_name = 'billing_acquisition'
                  AND index_name = 'uk_billing_acq_snapshot') = 0,
               'ALTER TABLE billing_acquisition ADD CONSTRAINT uk_billing_acq_snapshot UNIQUE (snapshot_id)',
               'DO 0');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 2.2  Old key removed ONLY when the replacement key and the plain
--      (configuration, period) index (V19 STEP 4, which serves the foreign
--      key) both exist. Does nothing otherwise.
SET @ddl := IF((SELECT COUNT(*) FROM information_schema.statistics
                WHERE table_schema = DATABASE() AND table_name = 'billing_acquisition'
                  AND index_name = 'uk_billing_acq_config_period') > 0
               AND (SELECT COUNT(*) FROM information_schema.statistics
                WHERE table_schema = DATABASE() AND table_name = 'billing_acquisition'
                  AND index_name = 'uk_billing_acq_snapshot') > 0
               AND (SELECT COUNT(*) FROM information_schema.statistics
                WHERE table_schema = DATABASE() AND table_name = 'billing_acquisition'
                  AND index_name = 'idx_billing_acq_config_period') > 0,
               'ALTER TABLE billing_acquisition DROP INDEX uk_billing_acq_config_period',
               'DO 0');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;


-- =====================================================================
-- STEP 3 - billing_snapshot: several batches per period  (full script PART D)
-- =====================================================================
-- This is the step that lets a period take a second batch, and the step that
-- is effectively one-way (STEP 5). Run it last, and only after STEP 1 and
-- STEP 2 have been read and accepted.
--
-- The old key is removed ONLY when uk_billing_snapshot_period_batch
-- (V19 STEP 2) exists, so one period + batch number stays unique.
SET @ddl := IF((SELECT COUNT(*) FROM information_schema.statistics
                WHERE table_schema = DATABASE() AND table_name = 'billing_snapshot'
                  AND index_name = 'uk_billing_snapshot_project_period') > 0
               AND (SELECT COUNT(*) FROM information_schema.statistics
                WHERE table_schema = DATABASE() AND table_name = 'billing_snapshot'
                  AND index_name = 'uk_billing_snapshot_period_batch') > 0,
               'ALTER TABLE billing_snapshot DROP INDEX uk_billing_snapshot_project_period',
               'DO 0');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;


-- =====================================================================
-- STEP 4 - POST-CHECKS (read-only)
-- =====================================================================

-- 4.1  Keys now. EXPECT PRESENT: uk_billing_snapshot_period_batch,
--      uk_billing_snapshot_config_idempotency, uk_billing_acq_snapshot,
--      idx_billing_acq_config_period, uk_billing_snapshot_item_billed_source.
--      EXPECT ABSENT: uk_billing_snapshot_project_period, uk_billing_acq_config_period.
SELECT DISTINCT table_name, index_name, non_unique
FROM information_schema.statistics
WHERE table_schema = DATABASE()
  AND table_name IN ('billing_snapshot', 'billing_acquisition', 'billing_snapshot_item')
ORDER BY table_name, index_name;

-- 4.2  Expect zero duplicate batch numbers within a period.
SELECT COUNT(*) AS duplicate_batches
FROM (SELECT 1 FROM billing_snapshot
      GROUP BY project_id, billing_period_start, billing_period_end, batch_sequence
      HAVING COUNT(*) > 1) d;

-- 4.3  Compare with STEP 1.5 - every count must be UNCHANGED. This script
--      moves no rows.
SELECT (SELECT COUNT(*) FROM billing_snapshot)                               AS snapshots,
       (SELECT COUNT(*) FROM billing_snapshot_item)                          AS snapshot_items,
       (SELECT COUNT(*) FROM billing_acquisition)                            AS acquisition_records,
       (SELECT COUNT(*) FROM invoice)                                        AS invoices,
       (SELECT COUNT(*) FROM billing_snapshot WHERE batch_sequence IS NULL)  AS snapshots_without_batch;

-- 4.4  Expect zero rows: no source record claimed by two snapshot items. This
--      is the guard that actually prevents double billing, and it is untouched.
SELECT item_type, billed_source_reference_id, COUNT(*) AS claims
FROM billing_snapshot_item
WHERE billed_source_reference_id IS NOT NULL
GROUP BY item_type, billed_source_reference_id
HAVING COUNT(*) > 1;


-- =====================================================================
-- STEP 5 - ROLLBACK (commented out - run only on a decision)
-- =====================================================================
-- The period-level keys can be restored ONLY while no project + period (and no
-- configuration + period) has more than one row. Run both checks first; any row
-- returned means a second batch now exists and the old keys cannot come back.
--
-- SELECT project_id, billing_period_start, billing_period_end, COUNT(*)
-- FROM billing_snapshot
-- GROUP BY project_id, billing_period_start, billing_period_end HAVING COUNT(*) > 1;
--
-- SELECT billing_configuration_id, billing_period_start, billing_period_end, COUNT(*)
-- FROM billing_acquisition
-- GROUP BY billing_configuration_id, billing_period_start, billing_period_end HAVING COUNT(*) > 1;
--
-- ALTER TABLE billing_snapshot ADD CONSTRAINT uk_billing_snapshot_project_period
--     UNIQUE (project_id, billing_period_start, billing_period_end);
-- ALTER TABLE billing_acquisition ADD CONSTRAINT uk_billing_acq_config_period
--     UNIQUE (billing_configuration_id, billing_period_start, billing_period_end);
--
-- The V19 additions (columns, new keys, index) need no rollback: the previous
-- application build ignores them, and NULLs never conflict.
-- =====================================================================
