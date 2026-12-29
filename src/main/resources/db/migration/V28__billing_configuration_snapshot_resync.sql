-- Billing Snapshots follow a changed effective window.
--
-- When a configuration's Effective From / Effective To changes, the snapshots the new window leaves
-- stale are cancelled with the edit, and the periods of the new window have to be acquired again.
-- Acquisition only runs against an APPROVED configuration, and an edit sends the configuration back
-- for approval, so the owed re-acquisition is carried on the configuration until that approval.
--
-- Null / 0 means nothing is owed, which is the correct state for every existing row.
--
-- NOTE: where Hibernate (ddl-auto=update) has already added this column, do NOT run it
-- (check information_schema.columns first).

ALTER TABLE billing_configuration
    ADD COLUMN snapshot_resync_pending BIT(1) NULL;
