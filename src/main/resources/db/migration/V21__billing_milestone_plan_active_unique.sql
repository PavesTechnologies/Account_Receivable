-- =========================================================
-- billing_milestone_plan: one ACTIVE plan per configuration            (manual script - NOT applied automatically)
--   1. idx_bmp_billing_configuration            : plain index on billing_configuration_id (backs the foreign key)
--   2. UK_... on billing_configuration_id alone : DROPPED (Hibernate-generated, from @JoinColumn(unique = true))
--   3. active_billing_configuration_id          : new generated column = billing_configuration_id while is_active, else NULL
--   4. uk_bmp_active_billing_configuration      : UNIQUE on that column -> at most one ACTIVE plan per configuration
-- =========================================================
-- Why
--   A Milestone Plan is deleted by DEACTIVATING it (BillingMilestonePlanServiceImpl.delete sets is_active = 0 and keeps the
--   row, together with its payment entries, as history). The mapping, however, declared the foreign key column unique, so
--   Hibernate (ddl-auto=update) created a plain UNIQUE KEY on billing_configuration_id that counts the deactivated rows too.
--   The result, on every database that has one:
--        POST /api/billing-milestone-plan/{configId}/milestone-plan
--            -> SQLIntegrityConstraintViolationException: Duplicate entry '<configId bytes>' for key
--               'billing_milestone_plan.UK_bw79irfnnmnp5do3k3y924bp5'      (an unhandled 500)
--        GET  /api/billing-milestone-plan/{configId}/milestone-plan
--            -> 404 "Milestone Plan Configuration not found for this billing configuration."   (it reads the ACTIVE plan)
--   i.e. a configuration whose plan has been deleted can never get a new one, and the two endpoints contradict each other.
--   The application's own rule has always been the right one: at most one plan per configuration *that is active*
--   (existsByBillingConfigurationAndIsActiveTrue, which answers with a readable validation message). MySQL has no partial
--   unique index, so that rule is expressed here as a UNIQUE index over a generated column that is NULL for every
--   deactivated row - and MySQL allows any number of NULLs in a unique index.
--
--   The entity no longer declares unique = true, so ddl-auto=update does not re-create the dropped constraint. Apply this
--   script and deploy the new application version together (either order is safe - see ORDER OF ROLL-OUT).
--
-- Effect on existing data
--   * No row is inserted, updated or deleted, and no column is dropped. Only indexes and one generated column are added.
--   * active_billing_configuration_id is VIRTUAL: it occupies no row space and is computed when read. Hibernate does not
--     know the column (it is not mapped) and never writes it; adding it is a metadata-only change on MySQL 8.
--   * Building the two indexes is an in-place operation on a table that holds one row per Milestone Plan configuration.
--   * The script ABORTS, changing nothing, if the data already breaks the new rule (two active plans for one
--     configuration). That cannot happen under the old constraint; the check is there for databases that never had it.
--
-- MySQL 8.  NOTE: manual script - the application has no migration runner (spring.flyway.enabled defaults to false).
--
-- BEHAVIOUR  (RE-RUNNABLE: every step checks the current state first; running it twice changes nothing the second time)
--   * a plain index on billing_configuration_id is missing  -> created (FIRST: it takes over from the unique key as the
--     index backing the foreign key, which MySQL refuses to leave unindexed - errno 1553)
--   * a UNIQUE index on billing_configuration_id alone exists -> dropped (whatever its generated name)
--   * active_billing_configuration_id missing               -> added;  uk_bmp_active_billing_configuration missing -> added
--   * all four already in place                             -> no-op
--   * wrong database (table missing), an unexpected column type, two active plans for one configuration, or
--     active_billing_configuration_id present but not a generated column
--                                                           -> FAILS with SQLSTATE 45000; the failing step changes nothing.
--   EXCLUSIVE EXECUTION REQUIRED: run it from ONE session at a time, with every AR instance stopped. The script takes no
--   lock of its own, and two concurrent runs can drop each other's helper procedure. DDL commits implicitly in MySQL, so
--   the steps are not one transaction; if a later step fails, fix the cause and simply run the script again.
--   If it fails after CREATE PROCEDURE the helper may remain; it is dropped by the first statement of the next run, or:
--        DROP PROCEDURE IF EXISTS billing_milestone_plan_active_unique_v21;
--
-- Run:  mysql --database=<ar_db> < V21__billing_milestone_plan_active_unique.sql   (stops at the first error; no --force)
-- Required privileges on <ar_db>: SELECT, ALTER and INDEX on billing_milestone_plan, plus CREATE ROUTINE and ALTER ROUTINE
-- (the latter is needed even for DROP PROCEDURE IF EXISTS). INSERT/UPDATE/DELETE are not needed.
-- CAUTION: an account WITHOUT SELECT does not get a privilege error - information_schema hides the objects from it, so the
-- script aborts safely with a misleading "not found" message. Check the account's privileges before concluding the wrong
-- database was selected.
--
-- ---------------------------------------------------------
-- ORDER OF ROLL-OUT
-- ---------------------------------------------------------
--   Either order is safe; applying V21 first is preferred, as it is what unblocks the failing POST.
--   * V21 before the new application version: the old version keeps working unchanged (it never writes a second active
--     plan - its own check forbids that - and the new unique index enforces exactly the same thing). Creating a plan for a
--     configuration whose previous plan was deleted starts working immediately.
--   * The new application version before V21: nothing breaks, but creating a plan for such a configuration keeps failing
--     with the duplicate-key 500 until V21 is applied. ddl-auto=update does NOT drop the old constraint by itself.
--
-- ---------------------------------------------------------
-- PRE-MIGRATION CHECKLIST (do before running)
-- ---------------------------------------------------------
--  1. Confirm the TARGET database:   SELECT DATABASE();   -- must be the intended AR database
--  2. STOP every AR instance that has this schema open (the ALTERs take metadata locks; devtools restarts also run DDL).
--  3. Backup:   mysqldump --single-transaction <ar_db> billing_milestone_plan > pre_V21.sql
--  4. Record the current state (save the output):
--        SHOW CREATE TABLE billing_milestone_plan;
--        SELECT index_name, non_unique, seq_in_index, column_name FROM information_schema.statistics
--         WHERE table_schema = DATABASE() AND table_name = 'billing_milestone_plan' ORDER BY index_name, seq_in_index;
--        SELECT COUNT(*), SUM(is_active = 1) FROM billing_milestone_plan;
--     The configurations that are currently blocked (a deactivated plan and no active one - these are the ones whose
--     POST fails with the duplicate-key error and whose GET answers 404):
--        SELECT billing_configuration_id, COUNT(*) AS plans FROM billing_milestone_plan
--         GROUP BY billing_configuration_id HAVING SUM(is_active = 1) = 0;
--
-- ---------------------------------------------------------
-- POST-MIGRATION VERIFICATION
-- ---------------------------------------------------------
--        SELECT index_name, non_unique, seq_in_index, column_name FROM information_schema.statistics
--         WHERE table_schema = DATABASE() AND table_name = 'billing_milestone_plan' ORDER BY index_name, seq_in_index;
--        -- expect: PRIMARY (milestone_plan_id); idx_bmp_billing_configuration (billing_configuration_id, non_unique 1);
--        --         uk_bmp_active_billing_configuration (active_billing_configuration_id, non_unique 0);
--        --         NO unique index on billing_configuration_id alone
--        SELECT column_name, column_type, generation_expression, extra FROM information_schema.columns
--         WHERE table_schema = DATABASE() AND table_name = 'billing_milestone_plan'
--           AND column_name = 'active_billing_configuration_id';
--        -- expect: the same type as billing_configuration_id, a generation expression, extra = VIRTUAL GENERATED
--        SELECT COUNT(*), SUM(is_active = 1), COUNT(active_billing_configuration_id) FROM billing_milestone_plan;
--        -- expect: the total from checklist step 4, unchanged; the second and third numbers equal
--  Then, in the application: deleting a Milestone Plan and creating a new one for the same billing configuration must
--  succeed, and a second active plan must still be refused with "Milestone Plan configuration already exists."
--
-- ---------------------------------------------------------
-- ROLLBACK
-- ---------------------------------------------------------
--  Only needed together with a rollback of the application to a version that declares unique = true; that version
--  re-creates the old constraint itself on startup (ddl-auto=update) - but ONLY while no configuration has more than one
--  plan row. Check first, and remove the surplus rows (and their payment entries) before rolling back:
--        SELECT billing_configuration_id, COUNT(*) FROM billing_milestone_plan GROUP BY billing_configuration_id HAVING COUNT(*) > 1;
--  To undo this script in place:
--        ALTER TABLE billing_milestone_plan DROP INDEX uk_bmp_active_billing_configuration,
--                                           DROP COLUMN active_billing_configuration_id;
--        -- optional, and only with the query above returning no rows:
--        ALTER TABLE billing_milestone_plan ADD UNIQUE KEY uk_bmp_billing_configuration (billing_configuration_id),
--                                           DROP INDEX idx_bmp_billing_configuration;
-- =========================================================

DROP PROCEDURE IF EXISTS billing_milestone_plan_active_unique_v21;

DELIMITER //
CREATE PROCEDURE billing_milestone_plan_active_unique_v21()
BEGIN
    DECLARE v_db           VARCHAR(64);
    DECLARE v_count        INT DEFAULT 0;
    DECLARE v_col_type     VARCHAR(255);
    DECLARE v_extra        VARCHAR(255);
    DECLARE v_dup_active   BIGINT DEFAULT 0;
    DECLARE v_idx_name     VARCHAR(64);
    DECLARE v_done         INT DEFAULT 0;
    DECLARE v_msg          VARCHAR(255);

    -- Every UNIQUE index whose single column is billing_configuration_id (the Hibernate-generated UK_..., and any
    -- hand-made equivalent). PRIMARY is excluded - it is on milestone_plan_id and never matches anyway.
    DECLARE cur_unique CURSOR FOR
        SELECT index_name
          FROM information_schema.statistics
         WHERE table_schema = v_db AND table_name = 'billing_milestone_plan'
           AND non_unique = 0 AND index_name <> 'PRIMARY'
         GROUP BY index_name
        HAVING COUNT(*) = 1 AND MAX(column_name) = 'billing_configuration_id';
    DECLARE CONTINUE HANDLER FOR NOT FOUND SET v_done = 1;

    SET v_db = DATABASE();

    -- ---------------------------------------------------------------------------------------------------------------
    -- Pre-conditions
    -- ---------------------------------------------------------------------------------------------------------------
    SELECT COUNT(*) INTO v_count
      FROM information_schema.tables
     WHERE table_schema = v_db AND table_name = 'billing_milestone_plan';
    IF v_count = 0 THEN
        SET v_msg = LEFT(CONCAT('V21 aborted: table billing_milestone_plan not found in database ', IFNULL(v_db, '(none)'),
                                ' - wrong database selected? Nothing was changed.'), 128);
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = v_msg;
    END IF;

    SELECT COUNT(*), MAX(column_type) INTO v_count, v_col_type
      FROM information_schema.columns
     WHERE table_schema = v_db AND table_name = 'billing_milestone_plan' AND column_name = 'billing_configuration_id';
    IF v_count = 0 THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'V21 aborted: column billing_milestone_plan.billing_configuration_id not found. Nothing was changed.';
    END IF;

    SELECT COUNT(*) INTO v_count
      FROM information_schema.columns
     WHERE table_schema = v_db AND table_name = 'billing_milestone_plan' AND column_name = 'is_active';
    IF v_count = 0 THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'V21 aborted: column billing_milestone_plan.is_active not found. Nothing was changed.';
    END IF;

    -- The new rule must already hold, or the unique index cannot be created. Checked BEFORE anything is changed.
    SELECT COUNT(*) INTO v_dup_active FROM (
        SELECT billing_configuration_id
          FROM billing_milestone_plan
         WHERE is_active = 1
         GROUP BY billing_configuration_id
        HAVING COUNT(*) > 1) AS dups;
    IF v_dup_active > 0 THEN
        SET v_msg = LEFT(CONCAT('V21 aborted: ', v_dup_active, ' billing configuration(s) have more than one ACTIVE ',
                                'milestone plan. Deactivate the surplus rows first. Nothing was changed.'), 128);
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = v_msg;
    END IF;

    -- ---------------------------------------------------------------------------------------------------------------
    -- STEP 1: plain index on billing_configuration_id - created FIRST, so that dropping the unique key in step 2 never
    -- leaves the foreign key on that column unindexed (MySQL errno 1553).
    -- ---------------------------------------------------------------------------------------------------------------
    SELECT COUNT(*) INTO v_count
      FROM information_schema.statistics
     WHERE table_schema = v_db AND table_name = 'billing_milestone_plan'
       AND index_name = 'idx_bmp_billing_configuration';
    IF v_count = 0 THEN
        CREATE INDEX idx_bmp_billing_configuration ON billing_milestone_plan (billing_configuration_id);
    END IF;

    -- ---------------------------------------------------------------------------------------------------------------
    -- STEP 2: drop every UNIQUE index on billing_configuration_id alone (the name is generated, hence the lookup).
    -- ---------------------------------------------------------------------------------------------------------------
    OPEN cur_unique;
    drop_loop: LOOP
        FETCH cur_unique INTO v_idx_name;
        IF v_done = 1 THEN
            LEAVE drop_loop;
        END IF;
        SET @v21_ddl = CONCAT('ALTER TABLE `', v_db, '`.`billing_milestone_plan` DROP INDEX `', v_idx_name, '`');
        PREPARE v21_stmt FROM @v21_ddl;
        EXECUTE v21_stmt;
        DEALLOCATE PREPARE v21_stmt;
    END LOOP;
    CLOSE cur_unique;
    SET v_done = 0;

    -- ---------------------------------------------------------------------------------------------------------------
    -- STEP 3: the generated column. NULL for a deactivated plan, so deactivated rows are invisible to the unique index
    -- (MySQL allows any number of NULLs there). VIRTUAL: computed on read, no row space, metadata-only to add.
    -- ---------------------------------------------------------------------------------------------------------------
    SELECT COUNT(*), MAX(column_type), MAX(extra) INTO v_count, v_col_type, v_extra
      FROM information_schema.columns
     WHERE table_schema = v_db AND table_name = 'billing_milestone_plan'
       AND column_name = 'active_billing_configuration_id';
    IF v_count = 0 THEN
        -- Same declared type as the column it mirrors (binary(16) for the UUID mapping; char(36) on a database that
        -- stores UUIDs as text), read from information_schema rather than assumed.
        SELECT column_type INTO v_col_type
          FROM information_schema.columns
         WHERE table_schema = v_db AND table_name = 'billing_milestone_plan' AND column_name = 'billing_configuration_id';
        SET @v21_ddl = CONCAT(
            'ALTER TABLE `', v_db, '`.`billing_milestone_plan` ADD COLUMN `active_billing_configuration_id` ', v_col_type,
            ' GENERATED ALWAYS AS (IF(`is_active`, `billing_configuration_id`, NULL)) VIRTUAL',
            ' COMMENT ', QUOTE(CONCAT('Generated: the configuration of this plan while it is active, else NULL. ',
                                      'Backs uk_bmp_active_billing_configuration: one ACTIVE plan per configuration. ',
                                      'Not mapped in JPA.')));
        PREPARE v21_stmt FROM @v21_ddl;
        EXECUTE v21_stmt;
        DEALLOCATE PREPARE v21_stmt;
    ELSEIF v_extra NOT LIKE '%GENERATED%' THEN
        SET v_msg = LEFT(CONCAT('V21 aborted: column active_billing_configuration_id already exists and is not a ',
                                'generated column (extra = ', IFNULL(v_extra, '(empty)'), '). Resolve manually.'), 128);
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = v_msg;
    END IF;

    -- ---------------------------------------------------------------------------------------------------------------
    -- STEP 4: the active-only unique index.
    -- ---------------------------------------------------------------------------------------------------------------
    SELECT COUNT(*) INTO v_count
      FROM information_schema.statistics
     WHERE table_schema = v_db AND table_name = 'billing_milestone_plan'
       AND index_name = 'uk_bmp_active_billing_configuration';
    IF v_count = 0 THEN
        CREATE UNIQUE INDEX uk_bmp_active_billing_configuration
            ON billing_milestone_plan (active_billing_configuration_id);
    END IF;

    -- ---------------------------------------------------------------------------------------------------------------
    -- Post-conditions
    -- ---------------------------------------------------------------------------------------------------------------
    SELECT COUNT(*) INTO v_count
      FROM information_schema.statistics
     WHERE table_schema = v_db AND table_name = 'billing_milestone_plan'
       AND index_name = 'uk_bmp_active_billing_configuration'
       AND column_name = 'active_billing_configuration_id' AND seq_in_index = 1 AND non_unique = 0;
    IF v_count <> 1 THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'V21 post-check FAILED: uk_bmp_active_billing_configuration is not in the expected state.';
    END IF;

    SELECT COUNT(*) INTO v_count
      FROM information_schema.statistics
     WHERE table_schema = v_db AND table_name = 'billing_milestone_plan'
       AND index_name = 'idx_bmp_billing_configuration'
       AND column_name = 'billing_configuration_id' AND seq_in_index = 1;
    IF v_count <> 1 THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'V21 post-check FAILED: idx_bmp_billing_configuration is not in the expected state.';
    END IF;

    -- No unique index on billing_configuration_id alone may be left.
    SELECT COUNT(*) INTO v_count FROM (
        SELECT index_name
          FROM information_schema.statistics
         WHERE table_schema = v_db AND table_name = 'billing_milestone_plan'
           AND non_unique = 0 AND index_name <> 'PRIMARY'
         GROUP BY index_name
        HAVING COUNT(*) = 1 AND MAX(column_name) = 'billing_configuration_id') AS leftover;
    IF v_count <> 0 THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'V21 post-check FAILED: a UNIQUE index on billing_configuration_id alone is still present.';
    END IF;

    -- The generated column must mark exactly the active rows.
    SELECT COUNT(*) INTO v_count
      FROM billing_milestone_plan
     WHERE (active_billing_configuration_id IS NULL) <> (is_active <> 1);
    IF v_count <> 0 THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'V21 post-check FAILED: active_billing_configuration_id does not match is_active.';
    END IF;
END//
DELIMITER ;

CALL billing_milestone_plan_active_unique_v21();
DROP PROCEDURE billing_milestone_plan_active_unique_v21;
