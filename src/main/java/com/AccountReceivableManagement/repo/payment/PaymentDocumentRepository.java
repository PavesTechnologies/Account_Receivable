package com.AccountReceivableManagement.repo.payment;

import com.AccountReceivableManagement.entity.payment.PaymentDocument;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PaymentDocumentRepository extends JpaRepository<PaymentDocument, UUID> {

    List<PaymentDocument> findByPaymentIdOrderByCreatedAtAsc(UUID paymentId);

    Optional<PaymentDocument> findByPaymentDocumentIdAndPaymentId(UUID documentId, UUID paymentId);
}
