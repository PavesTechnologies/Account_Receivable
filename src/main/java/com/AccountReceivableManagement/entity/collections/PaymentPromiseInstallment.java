package com.AccountReceivableManagement.entity.collections;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * One promised amount and date of a commitment schedule. Editing a schedule supersedes its installments (they stay,
 * {@code active=false}, with {@code supersededAt}) and adds new ones - nothing is deleted.
 */
@Entity
@Table(
        name = "payment_promise_installment",
        indexes = @Index(name = "idx_promise_installment_promise", columnList = "payment_promise_id, active")
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaymentPromiseInstallment {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "payment_promise_installment_id")
    private UUID paymentPromiseInstallmentId;

    @Column(name = "payment_promise_id", nullable = false)
    private UUID paymentPromiseId;

    @Column(name = "sequence_no", nullable = false)
    private Integer sequenceNo;

    @Column(name = "promised_date", nullable = false)
    private LocalDate promisedDate;

    @Column(name = "promised_amount", nullable = false, precision = 19, scale = 2)
    private BigDecimal promisedAmount;

    @Column(name = "active", nullable = false)
    private Boolean active;

    @Column(name = "superseded_at")
    private LocalDateTime supersededAt;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @PrePersist
    public void prePersist() {
        createdAt = LocalDateTime.now();
    }
}
