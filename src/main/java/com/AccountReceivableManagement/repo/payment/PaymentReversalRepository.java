package com.AccountReceivableManagement.repo.payment;

import com.AccountReceivableManagement.entity.payment.PaymentReversal;
import com.AccountReceivableManagement.entity_enums.payment.PaymentReversalStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PaymentReversalRepository extends JpaRepository<PaymentReversal, UUID> {

    List<PaymentReversal> findByPaymentIdOrderByRequestedAtAsc(UUID paymentId);

    Optional<PaymentReversal> findByPaymentIdAndStatus(UUID paymentId, PaymentReversalStatus status);
}
