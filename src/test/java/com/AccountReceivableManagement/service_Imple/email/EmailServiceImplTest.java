package com.AccountReceivableManagement.service_Imple.email;

import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;

import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

/**
 * Verifies the email-sending wrapper's success/failure contract using a
 * mocked {@link JavaMailSender} - no actual Gmail/SMTP network call is
 * made, per the "no real network calls in automated tests" requirement.
 */
@ExtendWith(MockitoExtension.class)
class EmailServiceImplTest {

    @Mock
    private JavaMailSender mailSender;

    private EmailServiceImpl emailService;

    @BeforeEach
    void setUp() {
        emailService = new EmailServiceImpl(mailSender, "sender@example.com");
    }

    private MimeMessage realMimeMessage() {
        return new MimeMessage(Session.getDefaultInstance(new Properties()));
    }

    @Test
    void sendEmailWithAttachment_mailSenderSucceeds_returnsMessageId() {
        MimeMessage mimeMessage = realMimeMessage();
        when(mailSender.createMimeMessage()).thenReturn(mimeMessage);
        doNothing().when(mailSender).send(any(MimeMessage.class));

        String messageId = emailService.sendEmailWithAttachment(
                "client@example.com",
                "Invoice INV-1",
                "Body text",
                new byte[]{1, 2, 3},
                "invoice-INV-1.pdf",
                "application/pdf"
        );

        assertThat(messageId).isNotBlank();
        verify(mailSender).send(mimeMessage);
    }

    @Test
    void sendEmailWithAttachment_mailSenderThrows_wrapsInEmailDeliveryException() {
        MimeMessage mimeMessage = realMimeMessage();
        when(mailSender.createMimeMessage()).thenReturn(mimeMessage);
        doThrow(new MailSendException("SMTP authentication failed"))
                .when(mailSender).send(any(MimeMessage.class));

        assertThatThrownBy(() -> emailService.sendEmailWithAttachment(
                "client@example.com",
                "Invoice INV-1",
                "Body text",
                new byte[]{1, 2, 3},
                "invoice-INV-1.pdf",
                "application/pdf"
        )).isInstanceOf(EmailDeliveryException.class);
    }

    @Test
    void sendEmailWithAttachment_noAttachment_stillSendsPlainMessage() {
        MimeMessage mimeMessage = realMimeMessage();
        when(mailSender.createMimeMessage()).thenReturn(mimeMessage);
        doNothing().when(mailSender).send(any(MimeMessage.class));

        String messageId = emailService.sendEmailWithAttachment(
                "client@example.com",
                "Invoice INV-1",
                "Body text",
                null,
                null,
                null
        );

        assertThat(messageId).isNotBlank();
        verify(mailSender).send(mimeMessage);
    }

    @Test
    void sendMessage_keepsTheCallersMessageId_throughSaveChanges_andSetsCc() throws Exception {
        org.mockito.ArgumentCaptor<MimeMessage> sent = org.mockito.ArgumentCaptor.forClass(MimeMessage.class);
        doNothing().when(mailSender).send(sent.capture());
        String id = emailService.newMessageId();

        String returned = emailService.sendMessage(id, "ap@client.example", java.util.List.of("billing@client.example"),
                "Payment follow-up - Invoice INV-1", "Dear Customer,\nPlease confirm.");

        assertThat(id).startsWith("<").endsWith("@example.com>").contains(".follow-up");
        assertThat(returned).isEqualTo(id);
        MimeMessage message = sent.getValue();
        message.saveChanges(); // as the mail sender does before transport - must not replace the id
        assertThat(message.getMessageID()).isEqualTo(id);
        assertThat(message.getHeader("Cc", ",")).isEqualTo("billing@client.example");
        assertThat(message.getSubject()).isEqualTo("Payment follow-up - Invoice INV-1");
    }

    @Test
    void sendMessage_mailSenderThrows_wrapsInEmailDeliveryException() {
        doThrow(new MailSendException("SMTP authentication failed")).when(mailSender).send(any(MimeMessage.class));
        assertThatThrownBy(() -> emailService.sendMessage(emailService.newMessageId(), "ap@client.example",
                java.util.List.of(), "Subject", "Body")).isInstanceOf(EmailDeliveryException.class);
    }

    // G-31: the failure log names the recipient domain only, never the address -
    // provider messages can list it (e.g. "Invalid Addresses").
    @Test
    void sendEmailWithAttachment_failure_logsNoRecipientAddress() {
        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger)
                org.slf4j.LoggerFactory.getLogger(EmailServiceImpl.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> captured =
                new ch.qos.logback.core.read.ListAppender<>();
        captured.start();
        logger.addAppender(captured);
        try {
            MimeMessage mimeMessage = realMimeMessage();
            when(mailSender.createMimeMessage()).thenReturn(mimeMessage);
            doThrow(new MailSendException("Invalid Addresses: ap.team@client.example"))
                    .when(mailSender).send(any(MimeMessage.class));

            assertThatThrownBy(() -> emailService.sendEmailWithAttachment("ap.team@client.example",
                    "Invoice INV-1", "Body", new byte[]{1}, "invoice.pdf", "application/pdf"))
                    .isInstanceOf(EmailDeliveryException.class)
                    .hasMessageNotContaining("ap.team");

            assertThat(captured.list).isNotEmpty();
            assertThat(captured.list).allSatisfy(event -> {
                assertThat(event.getFormattedMessage()).doesNotContain("ap.team");
                assertThat(event.getFormattedMessage()).contains("@client.example");
            });
        } finally {
            logger.detachAppender(captured);
        }
    }
}
