package com.AccountReceivableManagement.entity.collections;

import com.AccountReceivableManagement.entity_enums.collections.CommunicationChannel;
import com.AccountReceivableManagement.entity_enums.collections.PromiseState;
import com.AccountReceivableManagement.entity_enums.collections.PromiseStatus;
import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * A customer's payment commitment schedule for one sent invoice (its installments are
 * {@link PaymentPromiseInstallment}). A promise is NOT a payment: it never changes a balance, the ledger or aging.
 * <p>
 * Fulfilment is derived, never stored, while the schedule is OPEN: posted allocations to the invoice now minus
 * {@code baselineAllocated} (what was already allocated when the schedule was created), applied to the installments in
 * promised-date order. When the schedule is cancelled or superseded its result is frozen ({@code finalFulfilledAmount},
 * {@code finalStatus}) so a payment is never attributed to two schedules. {@code uk_payment_promise_active} on
 * {@code active_key} (the invoice id while OPEN) allows one open schedule per invoice.
 */
@Entity
@Table(
        name = "payment_promise",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_payment_promise_active", columnNames = "active_key"),
                @UniqueConstraint(name = "uk_payment_promise_idempotency", columnNames = "idempotency_key")
        },
        indexes = {
                @Index(name = "idx_payment_promise_client", columnList = "client_id"),
                @Index(name = "idx_payment_promise_invoice", columnList = "invoice_id"),
                @Index(name = "idx_payment_promise_assignee", columnList = "assigned_to_user_id")
        }
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaymentPromise {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "payment_promise_id")
    private UUID paymentPromiseId;

    @Column(name = "client_id", nullable = false)
    private UUID clientId;

    @Column(name = "client_name", length = 255)
    private String clientName;

    @Column(name = "invoice_id", nullable = false)
    private UUID invoiceId;

    @Column(name = "receivable_id", nullable = false)
    private UUID receivableId;

    @Column(name = "invoice_number", length = 30)
    private String invoiceNumber;

    @Column(name = "currency_code", nullable = false, length = 10)
    private String currencyCode;

    /** The invoice's outstanding balance when the schedule was created - the ceiling of its installments. */
    @Column(name = "captured_outstanding", nullable = false, precision = 19, scale = 2)
    private BigDecimal capturedOutstanding;

    /** Posted allocations already on the invoice at creation - never counted as fulfilling this schedule. */
    @Column(name = "baseline_allocated", nullable = false, precision = 19, scale = 2)
    private BigDecimal baselineAllocated;

    @Enumerated(EnumType.STRING)
    @Column(name = "commitment_source", nullable = false, length = 20, columnDefinition = "VARCHAR(20)")
    private CommunicationChannel commitmentSource;

    /** The incoming client email containing the promise, when one is linked. */
    @Column(name = "incoming_email_id")
    private UUID incomingEmailId;

    @Column(name = "communication_reference", length = 255)
    private String communicationReference;

    @Column(name = "notes", length = 2000)
    private String notes;

    @Column(name = "assigned_to_user_id")
    private Long assignedToUserId;

    @Column(name = "assigned_to_name", length = 100)
    private String assignedToName;

    @Enumerated(EnumType.STRING)
    @Column(name = "state", nullable = false, length = 20, columnDefinition = "VARCHAR(20)")
    private PromiseState state;

    @Column(name = "active_key")
    private UUID activeKey;

    @Column(name = "idempotency_key", length = 100)
    private String idempotencyKey;

    @Column(name = "final_fulfilled_amount", precision = 19, scale = 2)
    private BigDecimal finalFulfilledAmount;

    @Enumerated(EnumType.STRING)
    @Column(name = "final_status", length = 30, columnDefinition = "VARCHAR(30)")
    private PromiseStatus finalStatus;

    /**
     * The derived status last written to the audit history (STATUS_CHANGED events). Bookkeeping for the audit trail
     * only; the status shown is always recomputed.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "last_observed_status", length = 30, columnDefinition = "VARCHAR(30)")
    private PromiseStatus lastObservedStatus;

    @Column(name = "closed_at")
    private LocalDateTime closedAt;

    @Column(name = "closed_by", length = 100)
    private String closedBy;

    @Column(name = "close_reason", length = 1000)
    private String closeReason;

    @Column(name = "created_by", length = 100)
    private String createdBy;

    @Column(name = "created_by_user_id")
    private Long createdByUserId;

    @Column(name = "updated_by", length = 100)
    private String updatedBy;

    @Version
    @Column(name = "version")
    private Long version;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @PrePersist
    public void prePersist() {
        createdAt = LocalDateTime.now();
        updatedAt = createdAt;
    }

    @PreUpdate
    public void preUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
