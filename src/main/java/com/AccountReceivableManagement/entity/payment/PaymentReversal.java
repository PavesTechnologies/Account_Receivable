package com.AccountReceivableManagement.entity.payment;

import com.AccountReceivableManagement.entity_enums.payment.PaymentReversalStatus;
import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * The auditable reversal of a posted payment (returned, bounced or recorded in error). The original payment and its
 * allocations are kept and marked REVERSED. {@code uk_payment_reversal_active} on {@code active_key} (the payment id
 * while the reversal is pending or completed, null once rejected) allows at most one live reversal per payment, so a
 * reversal can never be posted twice.
 */
@Entity
@Table(
        name = "payment_reversal",
        uniqueConstraints = @UniqueConstraint(name = "uk_payment_reversal_active", columnNames = "active_key"),
        indexes = @Index(name = "idx_payment_reversal_payment", columnList = "payment_id")
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaymentReversal {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "payment_reversal_id")
    private UUID paymentReversalId;

    @Column(name = "payment_id", nullable = false)
    private UUID paymentId;

    @Column(name = "active_key")
    private UUID activeKey;

    @Column(name = "reason", nullable = false, length = 1000)
    private String reason;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20, columnDefinition = "VARCHAR(20)")
    private PaymentReversalStatus status;

    @Column(name = "requested_by", length = 100)
    private String requestedBy;

    @Column(name = "requested_by_user_id")
    private Long requestedByUserId;

    @Column(name = "requested_at", nullable = false)
    private LocalDateTime requestedAt;

    @Column(name = "decided_by", length = 100)
    private String decidedBy;

    @Column(name = "decided_by_user_id")
    private Long decidedByUserId;

    @Column(name = "decided_at")
    private LocalDateTime decidedAt;

    @Column(name = "decision_comment", length = 1000)
    private String decisionComment;

    /** Total of the allocations released by this reversal. */
    @Column(name = "reversed_allocation_amount", precision = 19, scale = 2)
    private BigDecimal reversedAllocationAmount;

    @Column(name = "completed_at")
    private LocalDateTime completedAt;

    @Version
    @Column(name = "version")
    private Long version;
}
