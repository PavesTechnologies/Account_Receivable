package com.AccountReceivableManagement.repo.collections;

import com.AccountReceivableManagement.entity.collections.PaymentPromiseEvent;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface PaymentPromiseEventRepository extends JpaRepository<PaymentPromiseEvent, UUID> {

    List<PaymentPromiseEvent> findByPaymentPromiseIdOrderByOccurredAtAsc(UUID paymentPromiseId);
}
