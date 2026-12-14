-- A replaced rate card points at its replacement.
--
-- Editing a T&M rate card is a close-and-replace: the edited row is deactivated and a new row carries the
-- new values, with a new id. A client still holding the old id - a billing setup wizard whose rate card
-- list predates the edit - was told "Rate Card not found." on its next update or delete, and could not
-- remove the card at all. The link lets the old id be resolved to the row it became.
--
-- Null means an active card, or one that was deleted rather than replaced. Existing superseded rows stay
-- null: their replacement is only recorded in billing_configuration_audit (SUPERSEDED / REPLACED), which
-- is text, so they are not backfilled here. Refreshing the rate card list gives those clients live ids.
--
-- No foreign key: a rate card row is never hard-deleted, and a self-referencing constraint would only add
-- a failure mode to the replacement insert.
--
-- NOTE: where Hibernate (ddl-auto=update) has already added this column, do NOT run it
-- (check information_schema.columns first).

ALTER TABLE billing_tm_rate_card
    ADD COLUMN superseded_by_rate_card_id BINARY(16) NULL;
