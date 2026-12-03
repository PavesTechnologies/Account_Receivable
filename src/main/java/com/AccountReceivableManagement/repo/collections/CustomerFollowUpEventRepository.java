package com.AccountReceivableManagement.repo.collections;

import com.AccountReceivableManagement.entity.collections.CustomerFollowUpEvent;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface CustomerFollowUpEventRepository extends JpaRepository<CustomerFollowUpEvent, UUID> {

    List<CustomerFollowUpEvent> findByCustomerFollowUpIdOrderByOccurredAtAsc(UUID customerFollowUpId);
}
