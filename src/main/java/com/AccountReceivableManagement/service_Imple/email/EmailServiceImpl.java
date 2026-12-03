package com.AccountReceivableManagement.service_Imple.email;

import com.AccountReceivableManagement.service_interface.email.EmailService;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;

/**
 * Thin wrapper around Spring's {@link JavaMailSender}, configured for Gmail
 * SMTP via {@code spring.mail.*} properties (host/port/credentials all come
 * from environment variables - see application.properties and
 * .env.example). Never logs the message body, recipient list beyond what
 * SLF4J already redacts by convention, or any credential value.
 */
@Slf4j
@Service
public class EmailServiceImpl implements EmailService {

    private final JavaMailSender mailSender;

    private final String fromAddress;

    public EmailServiceImpl(
            JavaMailSender mailSender,
            @Value("${spring.mail.username}") String fromAddress
    ) {
        this.mailSender = mailSender;
        this.fromAddress = fromAddress;
    }

    @Override
    public String sendEmailWithAttachment(
            String to,
            String subject,
            String body,
            byte[] attachmentBytes,
            String attachmentFilename,
            String attachmentContentType
    ) {

        try {
            MimeMessage mimeMessage = mailSender.createMimeMessage();
            MimeMessageHelper helper =
                    new MimeMessageHelper(mimeMessage, true);

            helper.setFrom(fromAddress);
            helper.setTo(to);
            helper.setSubject(subject);
            helper.setText(body, false);

            if (attachmentBytes != null && attachmentBytes.length > 0) {
                helper.addAttachment(
                        attachmentFilename,
                        new ByteArrayResource(attachmentBytes),
                        attachmentContentType
                );
            }

            // Explicit saveChanges() guarantees a Message-ID is generated
            // before we read it, independent of whether the send()
            // implementation itself performs this step.
            mimeMessage.saveChanges();

            mailSender.send(mimeMessage);

            return mimeMessage.getMessageID();

        } catch (MessagingException | MailException ex) {

            log.error(
                    "Invoice email delivery failed for recipient domain [{}]: {}",
                    maskRecipient(to),
                    // The class only: provider messages can list the full
                    // recipient addresses (e.g. "Invalid Addresses").
                    ex.getClass().getSimpleName()
            );

            throw new EmailDeliveryException(
                    "Failed to send invoice email through the configured mail provider.",
                    ex
            );
        }
    }

    @Override
    public String sendReply(
            String to,
            String subject,
            String body,
            String inReplyTo,
            String references,
            java.util.List<EmailAttachment> attachments
    ) {

        try {
            MimeMessage mimeMessage = mailSender.createMimeMessage();
            boolean multipart = attachments != null && !attachments.isEmpty();
            MimeMessageHelper helper = new MimeMessageHelper(mimeMessage, multipart);

            helper.setFrom(fromAddress);
            helper.setTo(to);
            helper.setSubject(subject);
            helper.setText(body, false);

            if (multipart) {
                for (EmailAttachment attachment : attachments) {
                    helper.addAttachment(attachment.fileName(),
                            new ByteArrayResource(attachment.content()), attachment.contentType());
                }
            }

            // Thread headers so the client's mail program shows the response in the same conversation.
            if (inReplyTo != null && !inReplyTo.isBlank()) {
                mimeMessage.setHeader("In-Reply-To", inReplyTo);
            }
            if (references != null && !references.isBlank()) {
                mimeMessage.setHeader("References", references);
            }

            mimeMessage.saveChanges();

            mailSender.send(mimeMessage);

            return mimeMessage.getMessageID();

        } catch (MessagingException | MailException ex) {

            log.error("Reply email delivery failed for recipient domain [{}]: {}",
                    maskRecipient(to), ex.getClass().getSimpleName());

            throw new EmailDeliveryException(
                    "Failed to send the email through the configured mail provider.",
                    ex
            );
        }
    }

    @Override
    public String sendMessage(
            String messageId,
            String to,
            java.util.List<String> cc,
            String subject,
            String body
    ) {

        try {
            Session session = mailSender instanceof JavaMailSenderImpl impl
                    ? impl.getSession() : Session.getInstance(new java.util.Properties());
            MimeMessage mimeMessage = new FixedIdMimeMessage(session, messageId);
            MimeMessageHelper helper = new MimeMessageHelper(mimeMessage, false, "UTF-8");

            helper.setFrom(fromAddress);
            helper.setTo(to);
            if (cc != null && !cc.isEmpty()) {
                helper.setCc(cc.toArray(String[]::new));
            }
            helper.setSubject(subject);
            helper.setText(body, false);

            mimeMessage.saveChanges();

            mailSender.send(mimeMessage);

            return mimeMessage.getMessageID();

        } catch (MessagingException | MailException ex) {

            log.error("Follow-up email delivery failed for recipient domain [{}]: {}",
                    maskRecipient(to), ex.getClass().getSimpleName());

            throw new EmailDeliveryException(
                    "Failed to send the email through the configured mail provider.",
                    ex
            );
        }
    }

    /** {@code <uuid.follow-up@sender-domain>}: unique, and in the sender's own domain as RFC 5322 recommends. */
    @Override
    public String newMessageId() {
        int at = fromAddress != null ? fromAddress.lastIndexOf('@') : -1;
        String domain = at >= 0 && at < fromAddress.length() - 1
                ? fromAddress.substring(at + 1).trim() : "accounts-receivable.invalid";
        return "<" + java.util.UUID.randomUUID() + ".follow-up@" + domain + ">";
    }

    /**
     * A message whose Message-ID is fixed by the caller: {@code saveChanges()} (by us or by the mail sender) would
     * otherwise replace it, and the id recorded before sending must be the one the customer's reply refers to.
     */
    static final class FixedIdMimeMessage extends MimeMessage {

        private final String messageId;

        FixedIdMimeMessage(Session session, String messageId) {
            super(session);
            this.messageId = messageId;
        }

        @Override
        protected void updateMessageID() throws MessagingException {
            setHeader("Message-ID", messageId);
        }
    }

    /**
     * Logs only the recipient's domain, never the full address, so
     * application logs never accumulate a plaintext record of client email
     * addresses.
     */
    private String maskRecipient(String to) {
        if (to == null) {
            return "unknown";
        }
        int at = to.indexOf('@');
        return at >= 0 ? "***" + to.substring(at) : "***";
    }
}
