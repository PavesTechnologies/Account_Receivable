package com.AccountReceivableManagement.service_interface.email;

public interface EmailService {

    /**
     * Sends a plain-text email with one attachment through the configured
     * SMTP provider. Returns the sent message's JavaMail {@code Message-ID}
     * on success. Throws {@link EmailDeliveryException} - never a silent
     * failure - if the message cannot be sent for any reason (SMTP
     * authentication, connection, or transport failure).
     */
    String sendEmailWithAttachment(
            String to,
            String subject,
            String body,
            byte[] attachmentBytes,
            String attachmentFilename,
            String attachmentContentType
    );

    /**
     * Sends a plain-text reply in an existing email thread (customer issue resolutions) through the same SMTP
     * provider: {@code In-Reply-To}/{@code References} keep it in the client's thread, and any number of attachments
     * may be included. Returns the sent message's {@code Message-ID}; throws {@link EmailDeliveryException} on any
     * failure.
     */
    String sendReply(String to, String subject, String body, String inReplyTo, String references,
                     java.util.List<EmailAttachment> attachments);

    /** One attachment of {@link #sendReply}. */
    record EmailAttachment(String fileName, byte[] content, String contentType) {
    }

    /**
     * {@code true} only for an implementation that never delivers anything (the {@code local-demo} profile). The
     * delivery workflow then records SIMULATED instead of SENT. Real implementations keep this default.
     */
    default boolean isSimulated() {
        return false;
    }
}
