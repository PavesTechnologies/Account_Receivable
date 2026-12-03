package com.AccountReceivableManagement.repo.collections;

import com.AccountReceivableManagement.entity.collections.PaymentReminderRule;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface PaymentReminderRuleRepository extends JpaRepository<PaymentReminderRule, UUID> {

    List<PaymentReminderRule> findByPaymentReminderPolicyIdOrderByOffsetDaysAsc(UUID policyId);

    List<PaymentReminderRule> findByPaymentReminderPolicyIdAndActiveTrueOrderByOffsetDaysAsc(UUID policyId);
}
