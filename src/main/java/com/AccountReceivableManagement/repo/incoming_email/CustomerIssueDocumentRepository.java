package com.AccountReceivableManagement.repo.incoming_email;

import com.AccountReceivableManagement.entity.incoming_email.CustomerIssueDocument;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CustomerIssueDocumentRepository extends JpaRepository<CustomerIssueDocument, UUID> {

    List<CustomerIssueDocument> findByCustomerIssueIdOrderByCreatedAtAsc(UUID customerIssueId);

    Optional<CustomerIssueDocument> findByCustomerIssueDocumentIdAndCustomerIssueId(UUID documentId, UUID issueId);
}
