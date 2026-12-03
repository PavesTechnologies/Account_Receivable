package com.AccountReceivableManagement.service_Imple.incoming_email;

import com.AccountReceivableManagement.dto.incoming_email.IncomingEmailDtos;
import com.AccountReceivableManagement.entity.incoming_email.CustomerIssue;
import com.AccountReceivableManagement.entity.incoming_email.CustomerIssueDocument;
import com.AccountReceivableManagement.entity.incoming_email.CustomerIssueEvent;
import com.AccountReceivableManagement.entity.incoming_email.IncomingEmail;
import com.AccountReceivableManagement.entity.incoming_email.IncomingEmailAttachment;
import com.AccountReceivableManagement.entity.incoming_email.PaymentConfirmation;
import com.AccountReceivableManagement.entity.invoice_generation.Invoice;
import com.AccountReceivableManagement.repo.collections.CustomerFollowUpCommunicationRepository;
import com.AccountReceivableManagement.repo.incoming_email.IncomingEmailAttachmentRepository;
import com.AccountReceivableManagement.repo.invoice_generation.InvoiceRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/** Entity-to-DTO mapping shared by the incoming email, payment confirmation and customer issue services. */
@Component
public class IncomingEmailViews {

    private final InvoiceRepository invoiceRepository;
    private final IncomingEmailAttachmentRepository attachmentRepository;
    /** Null only where no follow-up email can exist (callers that do not need the follow-up link). */
    private final CustomerFollowUpCommunicationRepository communicationRepository;

    public IncomingEmailViews(InvoiceRepository invoiceRepository,
                              IncomingEmailAttachmentRepository attachmentRepository) {
        this(invoiceRepository, attachmentRepository, null);
    }

    @Autowired
    public IncomingEmailViews(InvoiceRepository invoiceRepository,
                              IncomingEmailAttachmentRepository attachmentRepository,
                              CustomerFollowUpCommunicationRepository communicationRepository) {
        this.invoiceRepository = invoiceRepository;
        this.attachmentRepository = attachmentRepository;
        this.communicationRepository = communicationRepository;
    }

    /** The follow-up email an incoming email replies to, or null. */
    public IncomingEmailDtos.FollowUpReply followUpReply(IncomingEmail e) {
        if (e.getRelatedFollowUpCommunicationId() == null || communicationRepository == null) {
            return null;
        }
        return communicationRepository.findById(e.getRelatedFollowUpCommunicationId())
                .map(c -> new IncomingEmailDtos.FollowUpReply(c.getCustomerFollowUpCommunicationId(),
                        c.getMessageId(), c.getMessageId(), c.getCustomerFollowUpId(), c.getClientId(),
                        c.getClientName(), c.getInvoiceId(), c.getInvoiceNumber(), c.getPaymentPromiseId(),
                        c.getSubject(), c.getSentAt()))
                .orElse(null);
    }

    public IncomingEmailDtos.InvoiceRef invoiceRef(UUID invoiceId) {
        if (invoiceId == null) {
            return null;
        }
        return invoiceRepository.findById(invoiceId).map(IncomingEmailViews::invoiceRef).orElse(null);
    }

    static IncomingEmailDtos.InvoiceRef invoiceRef(Invoice invoice) {
        return new IncomingEmailDtos.InvoiceRef(invoice.getInvoiceId(), invoice.getInvoiceNumber(),
                invoice.getClientId(), invoice.getClientName(), invoice.getCurrencyCode(), invoice.getGrandTotal(),
                invoice.getDueDate(), invoice.getStatus() != null ? invoice.getStatus().name() : null);
    }

    public List<IncomingEmailDtos.Attachment> attachments(UUID incomingEmailId, boolean acceptedOnly) {
        return attachmentRepository.findByIncomingEmailIdOrderByCreatedAtAsc(incomingEmailId).stream()
                .filter(a -> !acceptedOnly || Boolean.TRUE.equals(a.getAccepted()))
                .map(IncomingEmailViews::attachment)
                .toList();
    }

    static IncomingEmailDtos.Attachment attachment(IncomingEmailAttachment a) {
        return new IncomingEmailDtos.Attachment(a.getIncomingEmailAttachmentId(), a.getOriginalFileName(),
                a.getContentType(), a.getSizeBytes(), Boolean.TRUE.equals(a.getAccepted()), a.getRejectionReason(),
                Boolean.TRUE.equals(a.getInlinePart()));
    }

    public IncomingEmailDtos.IncomingEmailSummary summary(IncomingEmail e) {
        String invoiceNumber = e.getMatchedInvoiceId() == null ? null
                : invoiceRepository.findById(e.getMatchedInvoiceId()).map(Invoice::getInvoiceNumber).orElse(null);
        return new IncomingEmailDtos.IncomingEmailSummary(e.getIncomingEmailId(), e.getFromAddress(), e.getFromName(),
                e.getSubject(), e.getReceivedAt(), e.getProcessingStatus(), e.getClassification(), e.getMatchOutcome(),
                e.getMatchedInvoiceId(), invoiceNumber,
                (int) attachmentRepository.countByIncomingEmailIdAndAcceptedTrue(e.getIncomingEmailId()),
                followUpReply(e));
    }

    static IncomingEmailDtos.PaymentConfirmationSummary confirmation(PaymentConfirmation p) {
        return new IncomingEmailDtos.PaymentConfirmationSummary(p.getPaymentConfirmationId(), p.getInvoiceId(),
                p.getInvoiceNumber(), p.getClientId(), p.getReportedAmount(), p.getReportedCurrency(),
                p.getReportedPaymentDate(), p.getTransactionReference(),
                p.getReceiptCount() != null ? p.getReceiptCount() : 0, Boolean.TRUE.equals(p.getEvidenceMissing()),
                p.getStatus(), p.getCreatedAt());
    }

    static IncomingEmailDtos.CustomerIssueSummary issue(CustomerIssue i) {
        return new IncomingEmailDtos.CustomerIssueSummary(i.getCustomerIssueId(), i.getInvoiceId(),
                i.getInvoiceNumber(), i.getClientId(), i.getCategory(), i.getPriority(), i.getStatus(),
                i.getResolutionStatus(), i.getAssignedToUserId(), i.getAssignedToName(), i.getCreatedAt(),
                i.getUpdatedAt());
    }

    static IncomingEmailDtos.IssueEvent event(CustomerIssueEvent e) {
        return new IncomingEmailDtos.IssueEvent(e.getEventType(), e.getFromStatus(), e.getToStatus(), e.getNote(),
                e.getActorName(), e.getOccurredAt());
    }

    static IncomingEmailDtos.IssueDocument document(CustomerIssueDocument d) {
        return new IncomingEmailDtos.IssueDocument(d.getCustomerIssueDocumentId(), d.getOriginalFileName(),
                d.getContentType(), d.getSizeBytes(), Boolean.TRUE.equals(d.getIncludeInResponse()),
                d.getUploadedBy(), d.getCreatedAt());
    }
}
