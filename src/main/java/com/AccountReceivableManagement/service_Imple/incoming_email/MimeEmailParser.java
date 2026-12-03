package com.AccountReceivableManagement.service_Imple.incoming_email;

import com.AccountReceivableManagement.entity_enums.incoming_email.IgnoreReason;
import jakarta.mail.Address;
import jakarta.mail.BodyPart;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeUtility;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Reads a {@link MimeMessage} into a {@link ParsedEmail}: headers, plain-text and HTML bodies (alternatives, nested
 * multiparts and forwarded {@code message/rfc822} parts are walked), and attachments with a hard size cap - a part
 * larger than the cap is not read into memory, only recorded. Bounces, auto-replies and messages sent by the AR
 * mailbox itself are recognised from headers alone; their content is not kept. Reading uses the folder's mode - the
 * poller opens it READ_ONLY, so nothing in the mailbox (including the read/unread flag) changes.
 */
public final class MimeEmailParser {

    private static final Pattern BOUNCE_SUBJECT = Pattern.compile(
            "^(delivery status notification|undeliver|mail delivery (failed|subsystem)|returned mail|"
                    + "delivery failure|failure notice)", Pattern.CASE_INSENSITIVE);
    private static final Pattern AUTO_REPLY_SUBJECT = Pattern.compile(
            "^(automatic reply|auto(matic)?[- ]?reply|auto(matic)?[- ]?response|out of (the )?office)",
            Pattern.CASE_INSENSITIVE);

    private MimeEmailParser() {
    }

    public static ParsedEmail parse(MimeMessage message, long uidValidity, long uid, String ownMailbox,
                                    int maxBodyChars, long maxAttachmentBytes, int maxAttachments)
            throws MessagingException, IOException {

        InternetAddress from = firstAddress(message.getFrom());
        String fromAddress = from != null && from.getAddress() != null
                ? from.getAddress().trim().toLowerCase(Locale.ROOT) : null;
        String subject = message.getSubject();

        IgnoreReason ignore = headerIgnoreReason(message, fromAddress, subject, ownMailbox);

        Bodies bodies = new Bodies();
        List<ParsedEmail.Attachment> attachments = new ArrayList<>();
        if (ignore == null) {
            walk(message, bodies, attachments, maxAttachmentBytes, maxAttachments, 0);
        }

        String text = bodies.text.length() > 0 ? bodies.text.toString() : null;
        String html = bodies.html.length() > 0 ? bodies.html.toString() : null;
        boolean truncated = false;
        if (text != null && text.length() > maxBodyChars) {
            text = text.substring(0, maxBodyChars);
            truncated = true;
        }
        if (html != null && html.length() > maxBodyChars) {
            html = html.substring(0, maxBodyChars);
            truncated = true;
        }

        return new ParsedEmail(
                uidValidity,
                uid,
                trimToNull(message.getMessageID()),
                joinHeader(message, "In-Reply-To"),
                joinHeader(message, "References"),
                fromAddress,
                from != null ? truncate(from.getPersonal(), 255) : null,
                addresses(message.getRecipients(Message.RecipientType.TO)),
                addresses(message.getRecipients(Message.RecipientType.CC)),
                truncate(subject, 1000),
                text,
                html,
                truncated,
                toLocal(message.getReceivedDate() != null ? message.getReceivedDate() : message.getSentDate()),
                toLocal(message.getSentDate()),
                attachments,
                ignore,
                null);
    }

    /** Bounce / auto-reply / own message, from headers only; {@code null} for a possible client reply. */
    static IgnoreReason headerIgnoreReason(MimeMessage message, String fromAddress, String subject,
                                           String ownMailbox) throws MessagingException {
        if (fromAddress != null && ownMailbox != null && fromAddress.equalsIgnoreCase(ownMailbox)) {
            return IgnoreReason.SELF_SENT;
        }
        String contentType = message.getContentType();
        if ((fromAddress != null && (fromAddress.startsWith("mailer-daemon@") || fromAddress.startsWith("postmaster@")))
                || (contentType != null && contentType.toLowerCase(Locale.ROOT).startsWith("multipart/report"))
                || (subject != null && BOUNCE_SUBJECT.matcher(subject.trim()).find())) {
            return IgnoreReason.BOUNCE;
        }
        String autoSubmitted = message.getHeader("Auto-Submitted", null);
        String precedence = message.getHeader("Precedence", null);
        if ((autoSubmitted != null && !autoSubmitted.trim().equalsIgnoreCase("no"))
                || message.getHeader("X-Autoreply") != null
                || message.getHeader("X-Autorespond") != null
                || (precedence != null && precedence.trim().toLowerCase(Locale.ROOT)
                .matches("auto_reply|bulk|junk|list"))
                || (subject != null && AUTO_REPLY_SUBJECT.matcher(subject.trim()).find())) {
            return IgnoreReason.AUTO_REPLY;
        }
        return null;
    }

    private static final class Bodies {
        final StringBuilder text = new StringBuilder();
        final StringBuilder html = new StringBuilder();
    }

    private static void walk(Part part, Bodies bodies, List<ParsedEmail.Attachment> attachments,
                             long maxAttachmentBytes, int maxAttachments, int depth)
            throws MessagingException, IOException {
        if (depth > 10) {
            return; // pathological nesting
        }
        if (part.isMimeType("multipart/*")) {
            Multipart multipart = (Multipart) part.getContent();
            for (int i = 0; i < multipart.getCount(); i++) {
                BodyPart child = multipart.getBodyPart(i);
                walk(child, bodies, attachments, maxAttachmentBytes, maxAttachments, depth + 1);
            }
            return;
        }
        if (part.isMimeType("message/rfc822")) {
            Object nested = part.getContent();
            if (nested instanceof Part nestedPart) {
                walk(nestedPart, bodies, attachments, maxAttachmentBytes, maxAttachments, depth + 1);
            }
            return;
        }

        String fileName = decode(part.getFileName());
        String disposition = part.getDisposition();
        boolean isAttachment = fileName != null || Part.ATTACHMENT.equalsIgnoreCase(disposition);

        if (!isAttachment && part.isMimeType("text/plain") && bodies.text.isEmpty()) {
            bodies.text.append(String.valueOf(part.getContent()));
            return;
        }
        if (!isAttachment && part.isMimeType("text/html") && bodies.html.isEmpty()) {
            bodies.html.append(String.valueOf(part.getContent()));
            return;
        }
        if (!isAttachment) {
            return; // inline parts without a name (e.g. calendar data) are not attachments
        }
        if (attachments.size() >= maxAttachments) {
            return;
        }

        byte[] content = readBounded(part.getInputStream(), maxAttachmentBytes);
        long size = content != null ? content.length : maxAttachmentBytes + 1;
        String declared = part.getContentType() != null ? truncate(part.getContentType().split(";")[0].trim(), 255) : null;
        attachments.add(new ParsedEmail.Attachment(fileName, declared, content, size,
                Part.INLINE.equalsIgnoreCase(disposition)));
    }

    /** At most {@code max} bytes; {@code null} when the part is larger (it is then not kept in memory). */
    static byte[] readBounded(InputStream in, long max) throws IOException {
        try (in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            long total = 0;
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > max) {
                    return null;
                }
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        }
    }

    private static InternetAddress firstAddress(Address[] addresses) {
        if (addresses == null) {
            return null;
        }
        for (Address address : addresses) {
            if (address instanceof InternetAddress internet) {
                return internet;
            }
        }
        return null;
    }

    private static String addresses(Address[] addresses) {
        if (addresses == null || addresses.length == 0) {
            return null;
        }
        String joined = Arrays.stream(addresses)
                .filter(InternetAddress.class::isInstance)
                .map(a -> ((InternetAddress) a).getAddress())
                .filter(a -> a != null && !a.isBlank())
                .map(a -> a.trim().toLowerCase(Locale.ROOT))
                .collect(Collectors.joining(", "));
        return truncate(joined, 2000);
    }

    private static String joinHeader(MimeMessage message, String name) throws MessagingException {
        String[] values = message.getHeader(name);
        if (values == null || values.length == 0) {
            return null;
        }
        return trimToNull(String.join(" ", values).replaceAll("\\s+", " "));
    }

    private static String decode(String value) {
        if (value == null) {
            return null;
        }
        try {
            return MimeUtility.decodeText(value);
        } catch (UnsupportedEncodingException ex) {
            return value;
        }
    }

    private static LocalDateTime toLocal(Date date) {
        return date == null ? null : LocalDateTime.ofInstant(date.toInstant(), ZoneId.systemDefault());
    }

    private static String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
