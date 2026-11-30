package com.AccountReceivableManagement.service_Imple.incoming_email;

import com.AccountReceivableManagement.config.properties.ImapProperties;
import com.AccountReceivableManagement.dto.incoming_email.IncomingEmailDtos;
import com.AccountReceivableManagement.entity.incoming_email.CustomerIssue;
import com.AccountReceivableManagement.entity.incoming_email.CustomerIssueDocument;
import com.AccountReceivableManagement.entity.incoming_email.CustomerIssueEvent;
import com.AccountReceivableManagement.entity.incoming_email.IncomingEmail;
import com.AccountReceivableManagement.entity.invoice_generation.Invoice;
import com.AccountReceivableManagement.entity_enums.incoming_email.CustomerIssueEventType;
import com.AccountReceivableManagement.entity_enums.incoming_email.CustomerIssueStatus;
import com.AccountReceivableManagement.entity_enums.incoming_email.IssueResolutionStatus;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.repo.incoming_email.CustomerIssueDocumentRepository;
import com.AccountReceivableManagement.repo.incoming_email.CustomerIssueEventRepository;
import com.AccountReceivableManagement.repo.incoming_email.CustomerIssueRepository;
import com.AccountReceivableManagement.repo.incoming_email.IncomingEmailRepository;
import com.AccountReceivableManagement.repo.invoice_generation.InvoiceRepository;
import com.AccountReceivableManagement.security.Actor;
import com.AccountReceivableManagement.security.FinancialAction;
import com.AccountReceivableManagement.security.FinancialActionAuthorizer;
import com.AccountReceivableManagement.service_Imple.email.EmailDeliveryException;
import com.AccountReceivableManagement.service_interface.email.EmailService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Investigation and resolution of invoice-linked customer issues. The resolution follows the existing FE/FM practice:
 * recorded by Finance, approved by a Finance Manager other than its author (maker-checker; configurable through
 * {@code ar.mail.imap.resolution.approval-required}), then sent through the existing SMTP {@link EmailService} as a
 * reply in the client's thread. Issue status (investigation) and resolution status (response delivery) are separate;
 * the issue is CLOSED only by an explicit action. Every change is recorded in the issue history.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CustomerIssueService {

    private static final Set<CustomerIssueStatus> INVESTIGATION = Set.of(CustomerIssueStatus.OPEN,
            CustomerIssueStatus.ASSIGNED, CustomerIssueStatus.UNDER_REVIEW, CustomerIssueStatus.ACTION_REQUIRED);

    private final CustomerIssueRepository issueRepository;
    private final CustomerIssueEventRepository eventRepository;
    private final CustomerIssueDocumentRepository documentRepository;
    private final IncomingEmailRepository incomingEmailRepository;
    private final InvoiceRepository invoiceRepository;
    private final InvoiceReplyMatcher matcher;
    private final EmailService emailService;
    private final FinancialActionAuthorizer authorizer;
    private final ImapProperties properties;
    private final IncomingEmailViews views;

    // ------------------------------------------------------------------ read

    @Transactional(readOnly = true)
    public List<IncomingEmailDtos.CustomerIssueSummary> list(CustomerIssueStatus status, UUID invoiceId,
                                                             Long assignedTo, int limit) {
        return issueRepository.search(status, invoiceId, assignedTo, PageRequest.of(0, Math.max(1, Math.min(limit, 200))))
                .stream().map(IncomingEmailViews::issue).toList();
    }

    @Transactional(readOnly = true)
    public IncomingEmailDtos.CustomerIssueDetail detail(UUID id) {
        CustomerIssue i = issueRepository.findById(id)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Customer issue not found."));
        return new IncomingEmailDtos.CustomerIssueDetail(IncomingEmailViews.issue(i), i.getReportedReason(),
                i.getResolutionText(), i.getResolutionRecordedBy(), i.getResolutionRecordedAt(),
                i.getResolutionApprovedBy(), i.getResolutionApprovedAt(), i.getResponseRecipient(),
                i.getResponseSentAt(), i.getResponseFailureReason(), i.getResponseAttempts(), i.getClosedAt(),
                i.getClosedBy(), properties.getResolution().isApprovalRequired(), views.invoiceRef(i.getInvoiceId()),
                incomingEmailRepository.findById(i.getIncomingEmailId()).map(views::summary).orElse(null),
                views.attachments(i.getIncomingEmailId(), false),
                documentRepository.findByCustomerIssueIdOrderByCreatedAtAsc(id).stream()
                        .map(IncomingEmailViews::document).toList(),
                eventRepository.findByCustomerIssueIdOrderByOccurredAtAsc(id).stream()
                        .map(IncomingEmailViews::event).toList());
    }

    // ------------------------------------------------------------------ investigation

    @Transactional
    public IncomingEmailDtos.CustomerIssueDetail assign(UUID id, IncomingEmailDtos.AssignRequest request) {
        CustomerIssue issue = lockOpen(id);
        Actor actor = authorizer.currentActor();
        CustomerIssueStatus from = issue.getStatus();
        issue.setAssignedToUserId(request.assigneeUserId());
        issue.setAssignedToName(request.assigneeName().trim());
        issue.setAssignedAt(LocalDateTime.now());
        if (from == CustomerIssueStatus.OPEN) {
            issue.setStatus(CustomerIssueStatus.ASSIGNED);
        }
        issueRepository.save(issue);
        record(issue, CustomerIssueEventType.ASSIGNED, from, issue.getStatus(),
                "Assigned to " + issue.getAssignedToName() + note(request.note()), actor);
        return detail(id);
    }

    @Transactional
    public IncomingEmailDtos.CustomerIssueDetail update(UUID id, IncomingEmailDtos.UpdateRequest request) {
        CustomerIssue issue = lockOpen(id);
        Actor actor = authorizer.currentActor();
        CustomerIssueStatus from = issue.getStatus();
        StringBuilder change = new StringBuilder();
        if (request.status() != null && request.status() != from) {
            if (!INVESTIGATION.contains(request.status())) {
                throw new GlobalExceptionHandler.ValidationException("Status " + request.status()
                        + " is set by its own action (record resolution, send response or close).");
            }
            if (issue.getResolutionStatus() == IssueResolutionStatus.RESPONSE_SENT) {
                throw new GlobalExceptionHandler.ValidationException(
                        "The resolution was already sent to the client; close the issue instead.");
            }
            issue.setStatus(request.status());
        }
        if (request.priority() != null && request.priority() != issue.getPriority()) {
            change.append(" Priority ").append(issue.getPriority()).append(" -> ").append(request.priority()).append('.');
            issue.setPriority(request.priority());
        }
        if (request.category() != null && request.category() != issue.getCategory()) {
            change.append(" Category ").append(issue.getCategory()).append(" -> ").append(request.category()).append('.');
            issue.setCategory(request.category());
        }
        issueRepository.save(issue);
        record(issue, CustomerIssueEventType.STATUS_CHANGED, from, issue.getStatus(),
                (change.toString().trim() + note(request.note())).trim(), actor);
        return detail(id);
    }

    @Transactional
    public IncomingEmailDtos.CustomerIssueDetail addNote(UUID id, IncomingEmailDtos.NoteRequest request) {
        CustomerIssue issue = issueRepository.findById(id)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Customer issue not found."));
        record(issue, CustomerIssueEventType.NOTE_ADDED, null, null, request.note().trim(), authorizer.currentActor());
        return detail(id);
    }

    @Transactional
    public IncomingEmailDtos.CustomerIssueDetail addDocument(UUID id, MultipartFile file, boolean includeInResponse) {
        CustomerIssue issue = lockOpen(id);
        if (file == null || file.isEmpty()) {
            throw new GlobalExceptionHandler.ValidationException("Select a file to upload.");
        }
        byte[] content;
        try {
            content = file.getBytes();
        } catch (IOException ex) {
            throw new GlobalExceptionHandler.ValidationException("The file could not be read.");
        }
        String name = AttachmentInspector.sanitize(file.getOriginalFilename());
        AttachmentInspector.Verdict verdict = AttachmentInspector.inspect(name, content, properties.getMaxAttachmentBytes());
        if (!verdict.accepted()) {
            throw new GlobalExceptionHandler.ValidationException(verdict.rejectionReason());
        }
        Actor actor = authorizer.currentActor();
        documentRepository.save(CustomerIssueDocument.builder()
                .customerIssueId(id)
                .originalFileName(name)
                .storedFileName(AttachmentInspector.storedName(verdict.contentType()))
                .contentType(verdict.contentType())
                .sizeBytes((long) content.length)
                .checksumSha256(AttachmentInspector.sha256(content))
                .content(content)
                .includeInResponse(includeInResponse)
                .uploadedBy(actor.label())
                .uploadedByUserId(actor.userId())
                .build());
        record(issue, CustomerIssueEventType.DOCUMENT_ADDED, null, null,
                "Document " + name + (includeInResponse ? " (to be sent with the response)" : " (internal)"), actor);
        return detail(id);
    }

    @Transactional
    public IncomingEmailService.StoredFile downloadDocument(UUID id, UUID documentId) {
        CustomerIssueDocument d = documentRepository.findByCustomerIssueDocumentIdAndCustomerIssueId(documentId, id)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Document not found."));
        Actor actor = authorizer.currentActor();
        d.setDownloadCount((d.getDownloadCount() != null ? d.getDownloadCount() : 0) + 1);
        d.setLastDownloadedAt(LocalDateTime.now());
        d.setLastDownloadedBy(actor.label());
        documentRepository.save(d);
        log.info("[CustomerIssue] document {} of issue {} downloaded by user {}", documentId, id, actor.userId());
        return new IncomingEmailService.StoredFile(d.getOriginalFileName(), d.getContentType(), d.getContent());
    }

    // ------------------------------------------------------------------ resolution

    /** Records (or revises) the resolution text. A revision after approval needs approval again. */
    @Transactional
    public IncomingEmailDtos.CustomerIssueDetail recordResolution(UUID id, IncomingEmailDtos.ResolutionRequest request) {
        CustomerIssue issue = lockOpen(id);
        if (issue.getResolutionStatus() == IssueResolutionStatus.RESPONSE_SENT) {
            throw new GlobalExceptionHandler.ValidationException(
                    "The resolution was already sent to the client and can no longer be changed.");
        }
        Actor actor = authorizer.currentActor();
        CustomerIssueStatus from = issue.getStatus();
        issue.setResolutionText(request.resolutionText().trim());
        issue.setResolutionRecordedBy(actor.label());
        issue.setResolutionRecordedByUserId(actor.userId());
        issue.setResolutionRecordedAt(LocalDateTime.now());
        issue.setResolutionApprovedBy(null);
        issue.setResolutionApprovedByUserId(null);
        issue.setResolutionApprovedAt(null);
        boolean approvalRequired = properties.getResolution().isApprovalRequired();
        issue.setResolutionStatus(approvalRequired
                ? IssueResolutionStatus.RESOLUTION_DRAFT : IssueResolutionStatus.RESOLUTION_APPROVED);
        issue.setStatus(CustomerIssueStatus.RESOLVED);
        issueRepository.save(issue);
        record(issue, CustomerIssueEventType.RESOLUTION_RECORDED, from, issue.getStatus(),
                approvalRequired ? "Resolution recorded; awaiting Finance Manager approval."
                        : "Resolution recorded (approval not required by configuration).", actor);
        return detail(id);
    }

    /** Finance Manager approval of the resolution - never by its author (maker-checker). */
    @Transactional
    public IncomingEmailDtos.CustomerIssueDetail approveResolution(UUID id) {
        Actor approver = authorizer.requirePermission(FinancialAction.CUSTOMER_ISSUE_RESOLUTION_APPROVAL);
        CustomerIssue issue = lockOpen(id);
        if (issue.getResolutionStatus() != IssueResolutionStatus.RESOLUTION_DRAFT) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Only a recorded, not yet approved resolution can be approved (current: " + issue.getResolutionStatus() + ").");
        }
        authorizer.requireDifferentFromMaker(issue.getResolutionRecordedByUserId(), approver, "resolution");
        issue.setResolutionStatus(IssueResolutionStatus.RESOLUTION_APPROVED);
        issue.setResolutionApprovedBy(approver.label());
        issue.setResolutionApprovedByUserId(approver.userId());
        issue.setResolutionApprovedAt(LocalDateTime.now());
        issueRepository.save(issue);
        record(issue, CustomerIssueEventType.RESOLUTION_APPROVED, null, null, "Resolution approved.", approver);
        return detail(id);
    }

    /**
     * Sends the approved resolution to the client through the existing SMTP service, as a reply in the client's
     * thread, with the documents marked for the response. The issue row stays locked for the send, so one
     * resolution is never sent twice concurrently. A failure is recorded (DELIVERY_FAILED) and may be retried.
     */
    @Transactional
    public IncomingEmailDtos.CustomerIssueDetail sendResponse(UUID id) {
        Actor sender = authorizer.requirePermission(FinancialAction.CUSTOMER_COMMUNICATION);
        CustomerIssue issue = lockOpen(id);
        if (issue.getResolutionStatus() != IssueResolutionStatus.RESOLUTION_APPROVED
                && issue.getResolutionStatus() != IssueResolutionStatus.DELIVERY_FAILED) {
            throw new GlobalExceptionHandler.ValidationException(issue.getResolutionStatus() == IssueResolutionStatus.RESPONSE_SENT
                    ? "The resolution was already sent to the client."
                    : "The resolution must be recorded and approved before it can be sent (current: "
                    + issue.getResolutionStatus() + ").");
        }
        IncomingEmail email = incomingEmailRepository.findById(issue.getIncomingEmailId())
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Original client email not found."));
        Invoice invoice = invoiceRepository.findById(issue.getInvoiceId())
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Invoice not found."));
        String recipient = email.getFromAddress();
        if (!matcher.isKnownSender(invoice, recipient)) {
            throw new GlobalExceptionHandler.ValidationException("The client's reply came from an address that is not "
                    + "registered for this invoice's client, so the response cannot be sent to it automatically.");
        }

        List<EmailService.EmailAttachment> attachments = documentRepository
                .findByCustomerIssueIdOrderByCreatedAtAsc(id).stream()
                .filter(d -> Boolean.TRUE.equals(d.getIncludeInResponse()))
                .map(d -> new EmailService.EmailAttachment(d.getOriginalFileName(), d.getContent(), d.getContentType()))
                .toList();
        String subject = replySubject(email.getSubject(), invoice.getInvoiceNumber());
        String references = ((email.getReferencesHeader() != null ? email.getReferencesHeader() + " " : "")
                + (email.getMessageId() != null ? email.getMessageId() : "")).trim();
        String body = issue.getResolutionText() + "\n\n--\nRegarding invoice " + invoice.getInvoiceNumber() + ".";

        CustomerIssueStatus from = issue.getStatus();
        issue.setResponseAttempts((issue.getResponseAttempts() != null ? issue.getResponseAttempts() : 0) + 1);
        issue.setResponseRecipient(recipient);
        try {
            String messageId = emailService.sendReply(recipient, subject, body, email.getMessageId(),
                    references.isEmpty() ? null : references, attachments);
            issue.setResponseMessageId(messageId);
            issue.setResponseSentAt(LocalDateTime.now());
            issue.setResponseFailureReason(null);
            issue.setResolutionStatus(IssueResolutionStatus.RESPONSE_SENT);
            issue.setStatus(CustomerIssueStatus.RESPONSE_SENT);
            issueRepository.save(issue);
            record(issue, CustomerIssueEventType.RESPONSE_SENT, from, issue.getStatus(),
                    "Resolution sent with " + attachments.size() + " document(s)"
                            + (emailService.isSimulated() ? " (SIMULATED - local-demo, nothing left the machine)." : "."),
                    sender);
        } catch (EmailDeliveryException ex) {
            issue.setResolutionStatus(IssueResolutionStatus.DELIVERY_FAILED);
            issue.setResponseFailureReason("The mail provider did not accept the email; it can be sent again.");
            issueRepository.save(issue);
            record(issue, CustomerIssueEventType.RESPONSE_FAILED, null, null,
                    "Sending failed: " + ex.getMessage(), sender);
        }
        return detail(id);
    }

    @Transactional
    public IncomingEmailDtos.CustomerIssueDetail close(UUID id, IncomingEmailDtos.CloseRequest request) {
        CustomerIssue issue = lockOpen(id);
        boolean noteGiven = request != null && request.note() != null && !request.note().isBlank();
        if (issue.getResolutionStatus() != IssueResolutionStatus.RESPONSE_SENT && !noteGiven) {
            throw new GlobalExceptionHandler.ValidationException(
                    "No resolution was sent to the client; give a reason to close the issue anyway.");
        }
        Actor actor = authorizer.currentActor();
        CustomerIssueStatus from = issue.getStatus();
        issue.setStatus(CustomerIssueStatus.CLOSED);
        issue.setClosedAt(LocalDateTime.now());
        issue.setClosedBy(actor.label());
        issueRepository.save(issue);
        record(issue, CustomerIssueEventType.CLOSED, from, CustomerIssueStatus.CLOSED,
                noteGiven ? request.note().trim() : "Closed after the resolution was sent.", actor);
        return detail(id);
    }

    // ------------------------------------------------------------------ helpers

    private CustomerIssue lockOpen(UUID id) {
        CustomerIssue issue = issueRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Customer issue not found."));
        if (issue.getStatus() == CustomerIssueStatus.CLOSED) {
            throw new GlobalExceptionHandler.ValidationException("The issue is closed.");
        }
        return issue;
    }

    private void record(CustomerIssue issue, CustomerIssueEventType type, CustomerIssueStatus from,
                        CustomerIssueStatus to, String note, Actor actor) {
        eventRepository.save(CustomerIssueEvent.builder()
                .customerIssueId(issue.getCustomerIssueId())
                .eventType(type)
                .fromStatus(from)
                .toStatus(to)
                .note(note == null || note.isBlank() ? null : (note.length() > 4000 ? note.substring(0, 4000) : note))
                .actorUserId(actor.userId())
                .actorName(actor.label())
                .build());
    }

    static String replySubject(String original, String invoiceNumber) {
        String base = original != null && !original.isBlank() ? original.trim() : "Invoice " + invoiceNumber;
        return base.regionMatches(true, 0, "Re:", 0, 3) ? base : "Re: " + base;
    }

    private static String note(String note) {
        return note == null || note.isBlank() ? "" : ". " + note.trim();
    }
}
