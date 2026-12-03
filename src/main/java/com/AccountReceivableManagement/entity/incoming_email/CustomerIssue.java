package com.AccountReceivableManagement.entity.incoming_email;

import com.AccountReceivableManagement.entity_enums.incoming_email.CustomerIssueCategory;
import com.AccountReceivableManagement.entity_enums.incoming_email.CustomerIssueStatus;
import com.AccountReceivableManagement.entity_enums.incoming_email.IssuePriority;
import com.AccountReceivableManagement.entity_enums.incoming_email.IssueResolutionStatus;
import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * An invoice-linked issue raised by a client reply saying the invoice is not paid (and why). Investigated and resolved
 * by Finance; the resolution response goes out through the existing SMTP service. The issue status (investigation)
 * and the resolution status (response) are separate: an issue is CLOSED only by an explicit action, never because
 * SMTP accepted the response. At most one per incoming email ({@code uk_customer_issue_email}).
 */
@Entity
@Table(
        name = "customer_issue",
        uniqueConstraints = @UniqueConstraint(name = "uk_customer_issue_email", columnNames = "incoming_email_id"),
        indexes = {
                @Index(name = "idx_customer_issue_invoice", columnList = "invoice_id"),
                @Index(name = "idx_customer_issue_status", columnList = "status")
        }
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CustomerIssue {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "customer_issue_id")
    private UUID customerIssueId;

    @Column(name = "invoice_id", nullable = false)
    private UUID invoiceId;

    @Column(name = "invoice_number", length = 30)
    private String invoiceNumber;

    @Column(name = "client_id")
    private UUID clientId;

    @Column(name = "incoming_email_id", nullable = false)
    private UUID incomingEmailId;

    @Enumerated(EnumType.STRING)
    @Column(name = "category", nullable = false, length = 30, columnDefinition = "VARCHAR(30)")
    private CustomerIssueCategory category;

    /** The client's own words (quoted earlier messages removed). */
    @Column(name = "reported_reason", length = 4000)
    private String reportedReason;

    @Enumerated(EnumType.STRING)
    @Column(name = "priority", nullable = false, length = 10, columnDefinition = "VARCHAR(10)")
    private IssuePriority priority;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20, columnDefinition = "VARCHAR(20)")
    private CustomerIssueStatus status;

    @Column(name = "assigned_to_user_id")
    private Long assignedToUserId;

    @Column(name = "assigned_to_name", length = 100)
    private String assignedToName;

    @Column(name = "assigned_at")
    private LocalDateTime assignedAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "resolution_status", nullable = false, length = 30, columnDefinition = "VARCHAR(30)")
    private IssueResolutionStatus resolutionStatus;

    /** The approved text sent to the client. */
    @Column(name = "resolution_text", length = 4000)
    private String resolutionText;

    @Column(name = "resolution_recorded_by", length = 100)
    private String resolutionRecordedBy;

    @Column(name = "resolution_recorded_by_user_id")
    private Long resolutionRecordedByUserId;

    @Column(name = "resolution_recorded_at")
    private LocalDateTime resolutionRecordedAt;

    @Column(name = "resolution_approved_by", length = 100)
    private String resolutionApprovedBy;

    @Column(name = "resolution_approved_by_user_id")
    private Long resolutionApprovedByUserId;

    @Column(name = "resolution_approved_at")
    private LocalDateTime resolutionApprovedAt;

    @Column(name = "response_recipient", length = 320)
    private String responseRecipient;

    @Column(name = "response_message_id", length = 512)
    private String responseMessageId;

    @Column(name = "response_sent_at")
    private LocalDateTime responseSentAt;

    @Column(name = "response_failure_reason", length = 500)
    private String responseFailureReason;

    @Column(name = "response_attempts", nullable = false)
    @Builder.Default
    private Integer responseAttempts = 0;

    @Column(name = "closed_at")
    private LocalDateTime closedAt;

    @Column(name = "closed_by", length = 100)
    private String closedBy;

    @Version
    @Column(name = "version")
    private Long version;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @PrePersist
    public void prePersist() {
        createdAt = LocalDateTime.now();
        updatedAt = createdAt;
        if (responseAttempts == null) {
            responseAttempts = 0;
        }
    }

    @PreUpdate
    public void preUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
