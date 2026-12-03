-- =========================================================
-- Snapshot item - TMS resource id
-- =========================================================
-- billing_snapshot_item.resource_name holds a DISPLAY string TMS resolves
-- through its own project-member directory; where that lookup misses, TMS
-- sends the placeholder "Unknown Resource" (and "Unknown" for role) and AR
-- stores it verbatim. The name is then no longer an identifier.
--
-- resource_id is the stable TMS key for the person who logged the time. It
-- was already acquired (TimesheetDto.resourceId) but dropped at persistence,
-- so a stored line could not be traced back to a resource at all once the
-- name was a placeholder. Written once at acquisition, never recomputed.
--
-- Additive: nullable, no default, no backfill. Lines acquired before this
-- column existed stay NULL - their resource id was never captured.
-- NOTE: manual script - the application has no migration runner. Where Hibernate ddl-auto=update already
-- created this column, do NOT run it.
-- =========================================================

ALTER TABLE billing_snapshot_item
    ADD COLUMN resource_id BIGINT NULL;
