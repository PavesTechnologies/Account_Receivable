-- =====================================================================
-- V22 - Customer ledger & receivables aging: supporting indexes
-- =====================================================================
-- DEPENDS ON: V21 (payment_allocation). Run after V20 and V21.
--
-- INDEXES ONLY - no table, column, constraint or row is added or changed.
-- The ledger and aging reports are computed from existing data:
--   receivable          (invoice amount, due date, dispatch = created_at)
--   payment_allocation  (allocated_at / unallocated_at = when an amount
--                        started / stopped reducing an invoice balance)
--   payment, payment_reversal (references, approvers)
--
--   idx_receivable_created_at          as-of eligibility (invoice dispatched by the reporting date)
--   idx_receivable_client_due          customer-wise due-date (aging) scans
--   idx_payment_allocation_effective   allocations in effect at a reporting date, per receivable
--
-- Rollback: DROP INDEX ... ON ... for the three indexes; no data is affected.
-- NOT executed by the application. Run by hand by a DBA (or let Hibernate
-- ddl-auto=update create them locally).
--
-- Run:  mysql --database=<ar_db> < V22__receivables_aging_ledger_indexes.sql
-- =====================================================================

CREATE INDEX idx_receivable_created_at ON receivable (created_at);
CREATE INDEX idx_receivable_client_due ON receivable (client_id, due_date);
CREATE INDEX idx_payment_allocation_effective ON payment_allocation (receivable_id, allocated_at, unallocated_at);
