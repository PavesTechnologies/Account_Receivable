package com.AccountReceivableManagement.entity.payment;

import com.AccountReceivableManagement.entity_enums.payment.PaymentAllocationStatus;
import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Part of a posted payment applied to one invoice (its receivable). Only ACTIVE allocations reduce the invoice's
 * outstanding balance; unallocating or reversing keeps the row (UNALLOCATED / REVERSED) as history - nothing is
 * deleted. A payment may have many allocations and an invoice may receive many.
 */
@Entity
@Table(
        name = "payment_allocation",
        indexes = {
                @Index(name = "idx_payment_allocation_payment", columnList = "payment_id"),
                @Index(name = "idx_payment_allocation_receivable", columnList = "receivable_id"),
                @Index(name = "idx_payment_allocation_invoice", columnList = "invoice_id"),
                // As-of reconstruction (V22): allocations in effect at a reporting date.
                @Index(name = "idx_payment_allocation_effective",
                        columnList = "receivable_id, allocated_at, unallocated_at")
        },
        uniqueConstraints = @UniqueConstraint(name = "uk_payment_allocation_request",
                columnNames = {"payment_id", "invoice_id", "idempotency_key"})
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaymentAllocation {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "payment_allocation_id")
    private UUID paymentAllocationId;

    @Column(name = "payment_id", nullable = false)
    private UUID paymentId;

    @Column(name = "invoice_id", nullable = false)
    private UUID invoiceId;

    @Column(name = "receivable_id", nullable = false)
    private UUID receivableId;

    @Column(name = "invoice_number", length = 30)
    private String invoiceNumber;

    @Column(name = "amount", nullable = false, precision = 19, scale = 2)
    private BigDecimal amount;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20, columnDefinition = "VARCHAR(20)")
    private PaymentAllocationStatus status;

    /** Client request key: repeating the same allocation request does not allocate twice. */
    @Column(name = "idempotency_key", length = 100)
    private String idempotencyKey;

    @Column(name = "allocated_by", length = 100)
    private String allocatedBy;

    @Column(name = "allocated_by_user_id")
    private Long allocatedByUserId;

    @Column(name = "allocated_at", nullable = false)
    private LocalDateTime allocatedAt;

    @Column(name = "unallocated_by", length = 100)
    private String unallocatedBy;

    @Column(name = "unallocated_at")
    private LocalDateTime unallocatedAt;

    @Column(name = "unallocation_reason", length = 1000)
    private String unallocationReason;

    /** Set when the allocation was reversed with its payment. */
    @Column(name = "payment_reversal_id")
    private UUID paymentReversalId;

    @Version
    @Column(name = "version")
    private Long version;
}
