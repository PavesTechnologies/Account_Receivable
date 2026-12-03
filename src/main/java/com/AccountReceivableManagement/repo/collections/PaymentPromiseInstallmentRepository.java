package com.AccountReceivableManagement.repo.collections;

import com.AccountReceivableManagement.entity.collections.PaymentPromiseInstallment;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface PaymentPromiseInstallmentRepository extends JpaRepository<PaymentPromiseInstallment, UUID> {

    List<PaymentPromiseInstallment> findByPaymentPromiseIdAndActiveTrueOrderByPromisedDateAscSequenceNoAsc(UUID promiseId);

    /** Active installments of many schedules in one query (lists and summaries). */
    List<PaymentPromiseInstallment> findByPaymentPromiseIdInAndActiveTrue(Collection<UUID> promiseIds);
}
