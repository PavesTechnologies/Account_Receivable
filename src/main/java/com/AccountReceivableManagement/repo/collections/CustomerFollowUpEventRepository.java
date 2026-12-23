package com.AccountReceivableManagement.repo.collections;

import com.AccountReceivableManagement.entity.collections.CustomerFollowUpEvent;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface CustomerFollowUpEventRepository extends JpaRepository<CustomerFollowUpEvent, UUID> {

    List<CustomerFollowUpEvent> findByCustomerFollowUpIdOrderByOccurredAtAsc(UUID customerFollowUpId);

    /** The latest event of a type on a follow-up (e.g. when a TDS acceptance review was escalated). */
    java.util.Optional<CustomerFollowUpEvent> findFirstByCustomerFollowUpIdAndEventTypeOrderByOccurredAtDesc(
            UUID customerFollowUpId, com.AccountReceivableManagement.entity_enums.collections.FollowUpEventType eventType);
}
