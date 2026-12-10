-- =====================================================================
-- V27 - Billing Configuration Audit Trail
-- =====================================================================
-- ADDITIVE ONLY: one new table. No existing table, column or row is touched.
--
--   billing_configuration_audit   append-only, field-level history of a billing configuration and its child
--                                 records (T&M rate cards, discount periods). One row per changed field, plus
--                                 one field-less row per whole-record action (CREATED / SUPERSEDED / REPLACED /
--                                 DEACTIVATED / DELETED / UPDATED).
--     idx_billing_config_audit_config   whole history of one billing setup, in order
--     idx_billing_config_audit_entity   history of one audited record (one rate card, say)
--
-- Distinct from billing_configuration_snapshot / billing_configuration_change_detail (V2), which hold the single
-- latest pre-edit state so a rejected edit can be restored: those rows are overwritten and restored, these are
-- never updated.
--
-- No foreign keys on purpose: a superseded or deleted rate card must not take its audit trail with it.
-- `action` is VARCHAR, not a native ENUM, so a new action never needs a DDL change.
--
-- CREATE TABLE IF NOT EXISTS: safe after Hibernate (ddl-auto=update) already created the table, and safe to re-run.
-- NOT executed by the application (Flyway disabled by default). Run by hand by a DBA:
--   mysql --database=<ar_db> < V27__billing_configuration_audit.sql
-- Rollback (no other data is affected):
--   DROP TABLE billing_configuration_audit;
-- =====================================================================

CREATE TABLE IF NOT EXISTS billing_configuration_audit (
    audit_id                        BINARY(16)    NOT NULL,
    billing_configuration_id        BINARY(16)    NOT NULL,
    entity_type                     VARCHAR(60)   NOT NULL,
    entity_id                       BINARY(16)    NOT NULL,
    action                          VARCHAR(30)   NOT NULL,
    field_name                      VARCHAR(100)  NULL,
    old_value                       VARCHAR(1000) NULL,
    new_value                       VARCHAR(1000) NULL,
    remarks                         VARCHAR(500)  NULL,
    performed_by                    VARCHAR(150)  NOT NULL,
    performed_by_user_id            BIGINT        NULL,
    performed_at                    DATETIME(6)   NOT NULL,
    PRIMARY KEY (audit_id),
    INDEX idx_billing_config_audit_config (billing_configuration_id, performed_at),
    INDEX idx_billing_config_audit_entity (entity_type, entity_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
