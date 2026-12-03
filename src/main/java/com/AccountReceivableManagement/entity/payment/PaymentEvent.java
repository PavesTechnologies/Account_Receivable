package com.AccountReceivableManagement.entity.payment;

import com.AccountReceivableManagement.entity_enums.payment.PaymentEventType;
import com.AccountReceivableManagement.entity_enums.payment.PaymentStatus;
import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Append-only audit history of a payment: who created, verified, approved, rejected, posted, allocated, unallocated
 * or reversed it, when, with which amounts and invoices, and the business remark. Never updated or deleted.
 */
@Entity
@Table(
        name = "payment_event",
        indexes = {
                @Index(name = "idx_payment_event_payment", columnList = "payment_id"),
                @Index(name = "idx_payment_event_invoice", columnList = "invoice_id")
        }
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaymentEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "payment_event_id")
    private UUID paymentEventId;

    @Column(name = "payment_id", nullable = false)
    private UUID paymentId;

    @Enumerated(EnumType.STRING)
    @Column(name = "event_type", nullable = false, length = 30, columnDefinition = "VARCHAR(30)")
    private PaymentEventType eventType;

    @Enumerated(EnumType.STRING)
    @Column(name = "from_status", length = 20, columnDefinition = "VARCHAR(20)")
    private PaymentStatus fromStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "to_status", length = 20, columnDefinition = "VARCHAR(20)")
    private PaymentStatus toStatus;

    @Column(name = "amount", precision = 19, scale = 2)
    private BigDecimal amount;

    @Column(name = "invoice_id")
    private UUID invoiceId;

    @Column(name = "note", length = 2000)
    private String note;

    @Column(name = "actor_user_id")
    private Long actorUserId;

    @Column(name = "actor_name", length = 100)
    private String actorName;

    @Column(name = "occurred_at", nullable = false)
    private LocalDateTime occurredAt;

    @PrePersist
    public void prePersist() {
        if (occurredAt == null) {
            occurredAt = LocalDateTime.now();
        }
    }
}
