package com.AccountReceivableManagement.repo.incoming_email;

import com.AccountReceivableManagement.entity.incoming_email.CustomerIssueEvent;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface CustomerIssueEventRepository extends JpaRepository<CustomerIssueEvent, UUID> {

    List<CustomerIssueEvent> findByCustomerIssueIdOrderByOccurredAtAsc(UUID customerIssueId);
}
