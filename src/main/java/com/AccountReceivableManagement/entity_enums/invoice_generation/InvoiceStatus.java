package com.AccountReceivableManagement.entity_enums.invoice_generation;

/**
 * Invoice business status.
 * <pre>
 * GENERATED ─submit─▶ PENDING_APPROVAL ─approve─▶ APPROVED ─document finalized─▶ READY_TO_SEND ─delivered─▶ SENT
 *                          └─reject─▶ REJECTED ─(correction, resubmit)─▶ PENDING_APPROVAL
 * </pre>
 * Approval and document finalization are separate: APPROVED is an approved
 * invoice whose document has not (yet) been finalized - e.g. generation
 * failed, or it was approved before finalization existed. READY_TO_SEND is
 * an approved invoice whose PDF is stored ({@code InvoiceDocument}) and can
 * be sent. SENT is an approved invoice delivered to the client: set in the
 * same transaction that records its {@code InvoiceDelivery} as SENT (or
 * SIMULATED under local-demo), so the two never disagree. Every attempt is
 * still recorded on {@code InvoiceDelivery}. A SENT invoice keeps its
 * document and counts as approved everywhere APPROVED/READY_TO_SEND do.
 */
public enum InvoiceStatus {
    GENERATED,
    PENDING_APPROVAL,
    APPROVED,
    REJECTED,
    READY_TO_SEND,
    SENT
}
