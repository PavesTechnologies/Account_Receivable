package com.AccountReceivableManagement.service_Imple.incoming_email;

import com.AccountReceivableManagement.entity_enums.incoming_email.IgnoreReason;

import java.time.LocalDateTime;
import java.util.List;

/**
 * One mailbox message read into memory (headers, bodies, attachment bytes) so it can be stored after the IMAP
 * connection is closed. {@code headerIgnoreReason} is set when the headers alone show it is not a client reply
 * (bounce, auto-reply, sent by this mailbox); its bodies and attachments are then not kept.
 */
public record ParsedEmail(
        long uidValidity,
        long uid,
        String messageId,
        String inReplyTo,
        String references,
        String fromAddress,
        String fromName,
        String toAddresses,
        String ccAddresses,
        String subject,
        String bodyText,
        String bodyHtml,
        boolean bodyTruncated,
        LocalDateTime receivedAt,
        LocalDateTime sentAt,
        List<Attachment> attachments,
        IgnoreReason headerIgnoreReason,
        String readError
) {

    /** A message that could not be read: recorded for manual review instead of blocking the mailbox. */
    static ParsedEmail unreadable(long uidValidity, long uid, String messageId, String error) {
        return new ParsedEmail(uidValidity, uid, messageId, null, null, null, null, null, null, null, null, null,
                false, null, null, List.of(), null, error);
    }

    /** {@code content} is null when the part was too large to read (it is recorded as rejected). */
    public record Attachment(String fileName, String declaredContentType, byte[] content, long size, boolean inline) {
    }
}
