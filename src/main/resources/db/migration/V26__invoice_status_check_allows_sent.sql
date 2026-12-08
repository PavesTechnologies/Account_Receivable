-- =====================================================================
-- V26 - allow invoice.status = 'SENT'
-- =====================================================================
-- ck_invoice_status was added by scripts/dba/invoice_status_sent_repair_dba.sql
-- (PART E) at a time when 'SENT' was genuinely not an InvoiceStatus: the
-- lifecycle ended at READY_TO_SEND and delivery was recorded only on
-- invoice_delivery. That script's own closing note says:
--
--     "when InvoiceStatus gains a constant later, this constraint must be
--      dropped and re-added with the new value in the list, in the same
--      release that deploys the code - otherwise writing the new status
--      fails."
--
-- InvoiceStatus has since gained SENT, and that step was missed. The
-- consequence is not cosmetic: InvoiceDeliveryServiceImpl#markInvoiceSent
-- sets invoice.status = 'SENT' inside the SAME transaction that records the
-- delivery as SENT, so the constraint rejected the write, the transaction
-- rolled back, and the delivery row stayed PENDING - after the email had
-- already reached the client. Every later send was then refused by the G-19
-- guard, and resolving the delivery to SENT hit the same constraint again.
--
-- This migration widens the allowed set. It can never fail on existing data:
-- the new list is a strict superset of the old one, and no row can already
-- hold a value the old constraint rejected.
--
-- Guarded and re-runnable: a database that never had the constraint (one
-- where the DBA repair script was never run) ends up with the correct one,
-- and a second run changes nothing.
-- =====================================================================

-- Drop the stale constraint only if it is actually there.
SET @drop_ddl := IF((SELECT COUNT(*) FROM information_schema.table_constraints
                     WHERE constraint_schema = DATABASE() AND table_name = 'invoice'
                       AND constraint_name = 'ck_invoice_status') = 1,
                    'ALTER TABLE invoice DROP CHECK ck_invoice_status',
                    'DO 0');
PREPARE stmt FROM @drop_ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- Re-add it with the full InvoiceStatus lifecycle, SENT included.
-- Keep this list in step with
-- com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceStatus:
-- a constant added there needs another migration like this one, in the same
-- release. A loud failure at deploy time is the intended trade-off.
ALTER TABLE invoice
    ADD CONSTRAINT ck_invoice_status CHECK (status IN
        ('GENERATED', 'PENDING_APPROVAL', 'APPROVED', 'REJECTED', 'READY_TO_SEND', 'SENT'));
