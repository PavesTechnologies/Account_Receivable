package com.AccountReceivableManagement.service_Imple.incoming_email;

import com.AccountReceivableManagement.config.properties.ImapProperties;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.FetchProfile;
import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Store;
import jakarta.mail.UIDFolder;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.search.ComparisonTerm;
import jakarta.mail.search.ReceivedDateTerm;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Properties;

/**
 * IMAP access to the AR mailbox over SSL/TLS ({@code imaps}). Every call opens its own connection, opens the folder
 * READ_ONLY (nothing in the mailbox - flags included - is ever changed, nothing is deleted), reads what it needs into
 * memory and closes everything before returning, so no IMAP connection is held while business processing runs.
 * Credentials are never logged; errors are reported in a sanitized form.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ImapMailboxClient {

    private final ImapProperties properties;

    /**
     * Messages fetched in one poll, in UID order, the folder's UIDVALIDITY, and the highest UID that existed when the
     * poll started (UIDNEXT - 1, read before searching) - the checkpoint when nothing more is pending.
     */
    public record FetchResult(long uidValidity, List<ParsedEmail> emails, boolean moreAvailable, long highestUid) {
    }

    public record ConnectionCheck(boolean connected, Integer messageCount, String error) {
    }

    /**
     * New messages after {@code lastUid}, or - on the first sync, or when {@code knownUidValidity} no longer matches
     * (the folder was renumbered) - messages received in the last {@code initialLookbackDays} days.
     */
    public FetchResult fetchNew(Long knownUidValidity, Long lastUid) throws MessagingException {
        Store store = connect();
        try {
            Folder folder = store.getFolder(properties.getFolder());
            folder.open(Folder.READ_ONLY);
            try {
                UIDFolder uidFolder = (UIDFolder) folder;
                long uidValidity = uidFolder.getUIDValidity();
                // Read before searching: a message arriving during this poll has a higher UID and is fetched next time.
                long highestUid = folder instanceof org.eclipse.angus.mail.imap.IMAPFolder imap
                        ? imap.getUIDNext() - 1 : -1L;
                boolean resync = knownUidValidity == null || knownUidValidity != uidValidity || lastUid == null;
                long after = resync ? 0L : lastUid;

                Message[] candidates;
                if (resync) {
                    Date since = Date.from(LocalDate.now().minusDays(properties.getInitialLookbackDays())
                            .atStartOfDay(ZoneId.systemDefault()).toInstant());
                    candidates = folder.search(new ReceivedDateTerm(ComparisonTerm.GE, since));
                } else {
                    candidates = uidFolder.getMessagesByUID(after + 1, UIDFolder.MAXUID);
                }

                FetchProfile profile = new FetchProfile();
                profile.add(UIDFolder.FetchProfileItem.UID);
                folder.fetch(candidates, profile);

                // getMessagesByUID(n, MAX) returns the last message even when nothing is newer - filter by UID.
                List<Message> fresh = new ArrayList<>(Arrays.stream(candidates)
                        .filter(m -> uidOf(uidFolder, m) > after)
                        .filter(m -> highestUid < 0 || uidOf(uidFolder, m) <= highestUid)
                        .sorted(Comparator.comparingLong(m -> uidOf(uidFolder, m)))
                        .toList());
                boolean more = fresh.size() > properties.getMaxMessagesPerPoll();
                List<Message> batch = fresh.subList(0, Math.min(fresh.size(), properties.getMaxMessagesPerPoll()));

                List<ParsedEmail> parsed = new ArrayList<>(batch.size());
                for (Message message : batch) {
                    long uid = uidOf(uidFolder, message);
                    try {
                        parsed.add(MimeEmailParser.parse((MimeMessage) message, uidValidity, uid,
                                properties.mailboxIdentity(), properties.getMaxBodyChars(),
                                properties.getMaxAttachmentBytes(), properties.getMaxAttachmentsPerEmail()));
                    } catch (Exception ex) {
                        // One unreadable message must not block the mailbox: record it for manual review.
                        log.warn("[ImapPoll] message uid={} could not be read: {}", uid, ex.getClass().getSimpleName());
                        parsed.add(ParsedEmail.unreadable(uidValidity, uid, safeMessageId(message),
                                "The message could not be read from the mailbox (" + ex.getClass().getSimpleName() + ")."));
                    }
                }
                return new FetchResult(uidValidity, parsed, more, highestUid);
            } finally {
                closeQuietly(folder);
            }
        } finally {
            closeQuietly(store);
        }
    }

    /** Connects, opens the folder read-only and counts its messages. Never returns credentials. */
    public ConnectionCheck testConnection() {
        if (!properties.isConfigured()) {
            return new ConnectionCheck(false, null, "IMAP username or password is not configured.");
        }
        try {
            Store store = connect();
            try {
                Folder folder = store.getFolder(properties.getFolder());
                folder.open(Folder.READ_ONLY);
                try {
                    return new ConnectionCheck(true, folder.getMessageCount(), null);
                } finally {
                    closeQuietly(folder);
                }
            } finally {
                closeQuietly(store);
            }
        } catch (MessagingException ex) {
            return new ConnectionCheck(false, null, sanitize(ex));
        }
    }

    /** Sanitized description of an IMAP failure: never the password, server banner or message content. */
    public static String sanitize(Exception ex) {
        if (ex instanceof AuthenticationFailedException) {
            return "Authentication failed: check the mailbox username and app password (MAIL_USERNAME / MAIL_PASSWORD).";
        }
        if (ex instanceof jakarta.mail.FolderNotFoundException) {
            return "The configured mail folder does not exist.";
        }
        Throwable root = ex;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        if (root instanceof java.net.UnknownHostException) {
            return "The IMAP host could not be resolved.";
        }
        if (root instanceof java.net.SocketTimeoutException) {
            return "The IMAP server did not respond in time.";
        }
        if (root instanceof java.net.ConnectException) {
            return "The IMAP server could not be reached.";
        }
        if (root instanceof javax.net.ssl.SSLException) {
            return "The secure (SSL/TLS) connection to the IMAP server failed.";
        }
        return "IMAP error (" + ex.getClass().getSimpleName() + ").";
    }

    private Store connect() throws MessagingException {
        if (!properties.isSsl()) {
            throw new MessagingException("Plain IMAP is not supported; ar.mail.imap.ssl must be true.");
        }
        Properties session = new Properties();
        session.put("mail.store.protocol", "imaps");
        session.put("mail.imaps.host", properties.getHost());
        session.put("mail.imaps.port", String.valueOf(properties.getPort()));
        session.put("mail.imaps.ssl.enable", "true");
        session.put("mail.imaps.ssl.checkserveridentity", "true");
        session.put("mail.imaps.connectiontimeout", String.valueOf(properties.getConnectionTimeout().toMillis()));
        session.put("mail.imaps.timeout", String.valueOf(properties.getReadTimeout().toMillis()));
        session.put("mail.imaps.writetimeout", String.valueOf(properties.getReadTimeout().toMillis()));
        Store store = Session.getInstance(session).getStore("imaps");
        store.connect(properties.getHost(), properties.getPort(), properties.getUsername().trim(),
                properties.getPassword().trim());
        return store;
    }

    private static long uidOf(UIDFolder folder, Message message) {
        try {
            return folder.getUID(message);
        } catch (MessagingException ex) {
            return -1L;
        }
    }

    private static String safeMessageId(Message message) {
        try {
            return message instanceof MimeMessage mime ? mime.getMessageID() : null;
        } catch (MessagingException ex) {
            return null;
        }
    }

    private static void closeQuietly(Folder folder) {
        try {
            if (folder != null && folder.isOpen()) {
                folder.close(false); // false: never expunge
            }
        } catch (MessagingException ignored) {
            // closing only
        }
    }

    private static void closeQuietly(Store store) {
        try {
            if (store != null) {
                store.close();
            }
        } catch (MessagingException ignored) {
            // closing only
        }
    }
}
