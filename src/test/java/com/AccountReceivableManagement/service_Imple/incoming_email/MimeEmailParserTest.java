package com.AccountReceivableManagement.service_Imple.incoming_email;

import com.AccountReceivableManagement.entity_enums.incoming_email.IgnoreReason;
import jakarta.activation.DataHandler;
import jakarta.mail.Message;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import jakarta.mail.util.ByteArrayDataSource;
import org.junit.jupiter.api.Test;

import java.util.Date;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

class MimeEmailParserTest {

    private static final String OWN = "ar-mailbox@example.com";
    private final Session session = Session.getInstance(new Properties());

    private MimeMessage base(String from, String subject) throws Exception {
        MimeMessage m = new MimeMessage(session);
        m.setFrom(new InternetAddress(from, "Client Accounts"));
        m.setRecipients(Message.RecipientType.TO, OWN);
        m.setRecipients(Message.RecipientType.CC, "Finance@Client.example");
        m.setSubject(subject);
        m.setSentDate(new Date());
        m.setHeader("In-Reply-To", "<invoice-1@mail.example>");
        m.setHeader("References", "<root@mail.example> <invoice-1@mail.example>");
        return m;
    }

    @Test
    void multipartReply_textHtmlAlternatives_nestedParts_andMultipleAttachments() throws Exception {
        MimeMessage m = base("Payer@Client.example", "Re: Invoice INV-20261124100000-ABC123");

        MimeMultipart alternative = new MimeMultipart("alternative");
        MimeBodyPart text = new MimeBodyPart();
        text.setText("We have completed the payment.", "UTF-8");
        MimeBodyPart html = new MimeBodyPart();
        html.setContent("<p>We have completed the payment.</p>", "text/html; charset=UTF-8");
        alternative.addBodyPart(text);
        alternative.addBodyPart(html);
        MimeBodyPart body = new MimeBodyPart();
        body.setContent(alternative);

        MimeMultipart mixed = new MimeMultipart("mixed");
        mixed.addBodyPart(body);
        mixed.addBodyPart(attachment("receipt.pdf", AttachmentInspectorTest.PDF, "application/pdf"));
        mixed.addBodyPart(attachment("bank-slip.png", AttachmentInspectorTest.PNG, "image/png"));
        m.setContent(mixed);
        m.saveChanges();

        ParsedEmail parsed = MimeEmailParser.parse(m, 7L, 42L, OWN, 10_000, 1024, 10);

        assertThat(parsed.uidValidity()).isEqualTo(7L);
        assertThat(parsed.uid()).isEqualTo(42L);
        assertThat(parsed.fromAddress()).isEqualTo("payer@client.example");
        assertThat(parsed.fromName()).isEqualTo("Client Accounts");
        assertThat(parsed.ccAddresses()).isEqualTo("finance@client.example");
        assertThat(parsed.messageId()).isNotBlank();
        assertThat(parsed.inReplyTo()).isEqualTo("<invoice-1@mail.example>");
        assertThat(parsed.references()).contains("<root@mail.example>");
        assertThat(parsed.bodyText()).contains("We have completed the payment.");
        assertThat(parsed.bodyHtml()).contains("<p>");
        assertThat(parsed.attachments()).extracting(ParsedEmail.Attachment::fileName)
                .containsExactly("receipt.pdf", "bank-slip.png");
        assertThat(parsed.attachments().get(0).content()).isEqualTo(AttachmentInspectorTest.PDF);
        assertThat(parsed.headerIgnoreReason()).isNull();
    }

    @Test
    void oversizedAttachment_isRecordedWithoutBeingKeptInMemory() throws Exception {
        MimeMessage m = base("payer@client.example", "Re: invoice");
        MimeMultipart mixed = new MimeMultipart("mixed");
        MimeBodyPart text = new MimeBodyPart();
        text.setText("See receipt.");
        mixed.addBodyPart(text);
        mixed.addBodyPart(attachment("big.pdf", new byte[4096], "application/pdf"));
        m.setContent(mixed);
        m.saveChanges();

        ParsedEmail parsed = MimeEmailParser.parse(m, 1L, 1L, OWN, 10_000, 1024, 10);

        assertThat(parsed.attachments()).singleElement().satisfies(a -> {
            assertThat(a.content()).isNull();
            assertThat(a.size()).isGreaterThan(1024);
        });
    }

    @Test
    void bounceAutoReplyAndOwnMessages_areRecognisedFromHeaders_andContentIsNotRead() throws Exception {
        MimeMessage bounce = base("mailer-daemon@googlemail.com", "Delivery Status Notification (Failure)");
        bounce.setText("Address not found");
        bounce.saveChanges();
        assertThat(MimeEmailParser.parse(bounce, 1, 1, OWN, 1000, 1024, 10).headerIgnoreReason())
                .isEqualTo(IgnoreReason.BOUNCE);

        MimeMessage ooo = base("payer@client.example", "Automatic reply: Invoice");
        ooo.setHeader("Auto-Submitted", "auto-replied");
        ooo.setText("I am out of office");
        ooo.saveChanges();
        ParsedEmail parsedOoo = MimeEmailParser.parse(ooo, 1, 2, OWN, 1000, 1024, 10);
        assertThat(parsedOoo.headerIgnoreReason()).isEqualTo(IgnoreReason.AUTO_REPLY);
        assertThat(parsedOoo.bodyText()).isNull();

        MimeMessage own = base(OWN, "Invoice INV-1");
        own.setText("Please find the invoice");
        own.saveChanges();
        assertThat(MimeEmailParser.parse(own, 1, 3, OWN, 1000, 1024, 10).headerIgnoreReason())
                .isEqualTo(IgnoreReason.SELF_SENT);
    }

    private static MimeBodyPart attachment(String name, byte[] content, String type) throws Exception {
        MimeBodyPart part = new MimeBodyPart();
        part.setDataHandler(new DataHandler(new ByteArrayDataSource(content, type)));
        part.setFileName(name);
        part.setDisposition(MimeBodyPart.ATTACHMENT);
        return part;
    }
}
