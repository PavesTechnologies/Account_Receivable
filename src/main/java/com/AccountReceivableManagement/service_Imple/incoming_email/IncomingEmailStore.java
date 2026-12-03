package com.AccountReceivableManagement.service_Imple.incoming_email;

import com.AccountReceivableManagement.config.properties.ImapProperties;
import com.AccountReceivableManagement.entity.incoming_email.IncomingEmail;
import com.AccountReceivableManagement.entity.incoming_email.IncomingEmailAttachment;
import com.AccountReceivableManagement.entity_enums.incoming_email.EmailMatchOutcome;
import com.AccountReceivableManagement.entity_enums.incoming_email.IncomingEmailStatus;
import com.AccountReceivableManagement.repo.incoming_email.IncomingEmailAttachmentRepository;
import com.AccountReceivableManagement.repo.incoming_email.IncomingEmailRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * Durably records one fetched message, in its own transaction, before any business processing: the mailbox
 * checkpoint only moves past a message once this has committed. A message already stored (same mailbox, folder,
 * UIDVALIDITY and UID) is not stored again. Header-detected bounces/auto-replies/own messages are stored as IGNORED
 * metadata only; unreadable messages go straight to manual review.
 */
@Service
@RequiredArgsConstructor
public class IncomingEmailStore {

    private final IncomingEmailRepository incomingEmailRepository;
    private final IncomingEmailAttachmentRepository attachmentRepository;
    private final ImapProperties properties;

    /** @return true when stored now, false when it was already stored. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean store(ParsedEmail parsed) {
        String mailbox = properties.mailboxIdentity();
        String folder = properties.getFolder();
        if (incomingEmailRepository.existsByMailboxAndFolderAndUidValidityAndUid(
                mailbox, folder, parsed.uidValidity(), parsed.uid())) {
            return false;
        }

        IncomingEmail.IncomingEmailBuilder email = IncomingEmail.builder()
                .mailbox(mailbox)
                .folder(folder)
                .uidValidity(parsed.uidValidity())
                .uid(parsed.uid())
                .messageId(truncate(parsed.messageId(), 512))
                .inReplyTo(truncate(parsed.inReplyTo(), 1000))
                .referencesHeader(parsed.references())
                .fromAddress(truncate(parsed.fromAddress(), 320))
                .fromName(parsed.fromName())
                .toAddresses(parsed.toAddresses())
                .ccAddresses(parsed.ccAddresses())
                .subject(parsed.subject())
                .receivedAt(parsed.receivedAt() != null ? parsed.receivedAt() : LocalDateTime.now())
                .sentAt(parsed.sentAt());

        if (parsed.readError() != null) {
            IncomingEmail saved = incomingEmailRepository.save(email
                    .processingStatus(IncomingEmailStatus.MANUAL_REVIEW)
                    .matchOutcome(EmailMatchOutcome.UNMATCHED)
                    .processingError(truncate(parsed.readError(), 1000))
                    .processedAt(LocalDateTime.now())
                    .build());
            return saved != null;
        }
        if (parsed.headerIgnoreReason() != null) {
            // Not a client reply: keep only header metadata, never the content.
            incomingEmailRepository.save(email
                    .processingStatus(IncomingEmailStatus.IGNORED)
                    .ignoreReason(parsed.headerIgnoreReason())
                    .processedAt(LocalDateTime.now())
                    .build());
            return true;
        }

        IncomingEmail saved = incomingEmailRepository.save(email
                .bodyText(parsed.bodyText())
                .bodyHtml(parsed.bodyHtml())
                .bodyTruncated(parsed.bodyTruncated())
                .processingStatus(IncomingEmailStatus.RECEIVED)
                .build());

        for (ParsedEmail.Attachment part : parsed.attachments()) {
            String displayName = AttachmentInspector.sanitize(part.fileName());
            AttachmentInspector.Verdict verdict = part.content() == null
                    ? new AttachmentInspector.Verdict(false, null,
                    "File exceeds the maximum size of " + properties.getMaxAttachmentBytes() + " bytes.")
                    : AttachmentInspector.inspect(displayName, part.content(), properties.getMaxAttachmentBytes());
            attachmentRepository.save(IncomingEmailAttachment.builder()
                    .incomingEmailId(saved.getIncomingEmailId())
                    .originalFileName(displayName)
                    .storedFileName(AttachmentInspector.storedName(verdict.contentType()))
                    .declaredContentType(part.declaredContentType())
                    .contentType(verdict.contentType())
                    .sizeBytes(part.size())
                    .inlinePart(part.inline())
                    .accepted(verdict.accepted())
                    .rejectionReason(verdict.rejectionReason())
                    .checksumSha256(verdict.accepted() ? AttachmentInspector.sha256(part.content()) : null)
                    .content(verdict.accepted() ? part.content() : null)
                    .build());
        }
        return true;
    }

    private static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
