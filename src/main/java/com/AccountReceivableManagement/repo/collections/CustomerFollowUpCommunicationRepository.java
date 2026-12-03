package com.AccountReceivableManagement.repo.collections;

import com.AccountReceivableManagement.entity.collections.CustomerFollowUpCommunication;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CustomerFollowUpCommunicationRepository extends JpaRepository<CustomerFollowUpCommunication, UUID> {

    Optional<CustomerFollowUpCommunication> findByIdempotencyKey(String idempotencyKey);

    List<CustomerFollowUpCommunication> findByCustomerFollowUpIdOrderByCreatedAtDesc(UUID customerFollowUpId);

    /** Outgoing follow-up emails a reply refers to ({@code In-Reply-To} / {@code References}). */
    List<CustomerFollowUpCommunication> findByMessageIdIn(Collection<String> messageIds);
}
