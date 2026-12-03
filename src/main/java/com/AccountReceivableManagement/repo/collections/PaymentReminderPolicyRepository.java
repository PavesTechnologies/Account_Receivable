package com.AccountReceivableManagement.repo.collections;

import com.AccountReceivableManagement.entity.collections.PaymentReminderPolicy;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface PaymentReminderPolicyRepository extends JpaRepository<PaymentReminderPolicy, UUID> {

    Optional<PaymentReminderPolicy> findByPolicyKey(String policyKey);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM PaymentReminderPolicy p WHERE p.policyKey = :key")
    Optional<PaymentReminderPolicy> findByPolicyKeyForUpdate(@Param("key") String key);
}
