package com.AccountReceivableManagement.repo.collections;

import com.AccountReceivableManagement.entity.collections.PaymentReminderEvent;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface PaymentReminderEventRepository extends JpaRepository<PaymentReminderEvent, UUID> {

    List<PaymentReminderEvent> findByInvoiceIdOrderByOccurredAtAsc(UUID invoiceId);

    List<PaymentReminderEvent> findByInvoiceIdIsNullOrderByOccurredAtDesc();
}
