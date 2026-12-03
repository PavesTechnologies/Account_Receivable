package com.AccountReceivableManagement.service_Imple.incoming_email;

import com.AccountReceivableManagement.config.properties.ImapProperties;
import com.AccountReceivableManagement.entity.incoming_email.MailboxSyncState;
import com.AccountReceivableManagement.entity_enums.incoming_email.IncomingEmailStatus;
import com.AccountReceivableManagement.repo.incoming_email.IncomingEmailRepository;
import com.AccountReceivableManagement.repo.incoming_email.MailboxSyncStateRepository;
import jakarta.mail.MessagingException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.InetAddress;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Background IMAP polling. Per poll: take the mailbox lease (a conditional UPDATE - safe across instances), fetch new
 * messages (connection closed before any processing), store each in its own transaction, advance the checkpoint only
 * past messages that were stored, then process stored emails that are due (new or failed-and-due), each claimed and
 * processed in its own transaction. Disabled or unconfigured IMAP does nothing; an IMAP failure is recorded and
 * retried next poll - it never reaches SMTP, invoicing or application startup.
 */
@Slf4j
@Service
public class MailboxPollingService {

    private static final int PROCESS_BATCH = 200;

    private final ImapProperties properties;
    private final ImapMailboxClient mailboxClient;
    private final IncomingEmailStore store;
    private final IncomingEmailProcessor processor;
    private final MailboxSyncStateRepository syncStateRepository;
    private final IncomingEmailRepository incomingEmailRepository;
    private final TransactionTemplate tx;
    private final String instanceId;

    public MailboxPollingService(ImapProperties properties, ImapMailboxClient mailboxClient, IncomingEmailStore store,
                                 IncomingEmailProcessor processor, MailboxSyncStateRepository syncStateRepository,
                                 IncomingEmailRepository incomingEmailRepository,
                                 PlatformTransactionManager transactionManager) {
        this.properties = properties;
        this.mailboxClient = mailboxClient;
        this.store = store;
        this.processor = processor;
        this.syncStateRepository = syncStateRepository;
        this.incomingEmailRepository = incomingEmailRepository;
        this.tx = new TransactionTemplate(transactionManager);
        this.instanceId = hostName() + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    public record PollSummary(boolean ran, String message, int stored, int processed, int failed) {
    }

    @Scheduled(fixedDelayString = "${ar.mail.imap.poll-interval:PT60S}", initialDelayString = "PT30S")
    public void scheduledPoll() {
        if (!properties.isEnabled()) {
            return;
        }
        try {
            pollNow();
        } catch (RuntimeException ex) {
            // Never let a polling problem escape into the scheduler thread.
            log.warn("[ImapPoll] poll failed: {}", ex.getClass().getSimpleName());
        }
    }

    public PollSummary pollNow() {
        if (!properties.isEnabled()) {
            return new PollSummary(false, "IMAP is disabled (ar.mail.imap.enabled=false).", 0, 0, 0);
        }
        if (!properties.isConfigured()) {
            return new PollSummary(false, "IMAP username or password is not configured.", 0, 0, 0);
        }

        MailboxSyncState state = stateForMailbox();
        LocalDateTime now = LocalDateTime.now();
        Integer leased = tx.execute(status -> syncStateRepository.acquireLease(state.getMailboxSyncStateId(),
                instanceId, now, now.plus(properties.getLeaseDuration())));
        if (leased == null || leased == 0) {
            return new PollSummary(false, "Another instance is polling the mailbox.", 0, 0, 0);
        }

        int stored = 0;
        try {
            tx.executeWithoutResult(status -> incomingEmailRepository.releaseStaleProcessing(
                    LocalDateTime.now().minus(properties.getLeaseDuration())));

            MailboxSyncState current = syncStateRepository.findById(state.getMailboxSyncStateId()).orElseThrow();
            ImapMailboxClient.FetchResult result;
            try {
                result = mailboxClient.fetchNew(current.getUidValidity(), current.getLastProcessedUid());
            } catch (MessagingException | RuntimeException ex) {
                String reason = ImapMailboxClient.sanitize(ex);
                recordError(current.getMailboxSyncStateId(), reason);
                log.warn("[ImapPoll] fetch failed: {}", reason);
                return new PollSummary(true, reason, 0, 0, 0);
            }

            boolean sameValidity = current.getUidValidity() != null && current.getUidValidity() == result.uidValidity()
                    && current.getLastProcessedUid() != null;
            long checkpoint = sameValidity ? current.getLastProcessedUid() : 0L;
            boolean allStored = true;
            for (ParsedEmail email : result.emails()) {
                try {
                    if (store.store(email)) {
                        stored++;
                    }
                    checkpoint = Math.max(checkpoint, email.uid());
                } catch (DataIntegrityViolationException ex) {
                    // Stored concurrently (unique key) - it is durable, the checkpoint may move past it.
                    checkpoint = Math.max(checkpoint, email.uid());
                } catch (RuntimeException ex) {
                    // Stop here: the checkpoint must not pass a message that was not stored.
                    allStored = false;
                    log.warn("[ImapPoll] storing message uid={} failed: {}", email.uid(), ex.getClass().getSimpleName());
                    break;
                }
            }
            if (allStored && !result.moreAvailable() && result.highestUid() > checkpoint) {
                checkpoint = result.highestUid();
            }

            long finalCheckpoint = checkpoint;
            boolean success = allStored;
            tx.executeWithoutResult(status -> syncStateRepository.findById(state.getMailboxSyncStateId())
                    .ifPresent(s -> {
                        s.setUidValidity(result.uidValidity());
                        s.setLastProcessedUid(finalCheckpoint);
                        if (success) {
                            s.setLastSuccessfulSyncAt(LocalDateTime.now());
                            s.setLastError(null);
                        } else {
                            s.setLastErrorAt(LocalDateTime.now());
                            s.setLastError("A fetched message could not be stored; it will be fetched again.");
                        }
                        syncStateRepository.save(s);
                    }));
        } finally {
            tx.executeWithoutResult(status -> syncStateRepository.releaseLease(state.getMailboxSyncStateId(), instanceId));
        }

        int processed = 0;
        int failed = 0;
        List<UUID> due = incomingEmailRepository.findDueForProcessing(properties.mailboxIdentity(),
                properties.getMaxProcessingAttempts(), LocalDateTime.now(), PageRequest.of(0, PROCESS_BATCH));
        for (UUID id : due) {
            IncomingEmailStatus result = processor.process(id);
            if (result == IncomingEmailStatus.FAILED) {
                failed++;
            } else if (result != null) {
                processed++;
            }
        }
        if (stored > 0 || processed > 0 || failed > 0) {
            log.info("[ImapPoll] stored={} processed={} failed={}", stored, processed, failed);
        }
        return new PollSummary(true, "Poll completed.", stored, processed, failed);
    }

    /** The checkpoint row of the configured mailbox folder, created on first use. */
    public MailboxSyncState stateForMailbox() {
        String mailbox = properties.mailboxIdentity();
        String folder = properties.getFolder();
        return syncStateRepository.findByMailboxAndFolder(mailbox, folder).orElseGet(() -> {
            try {
                return tx.execute(status -> syncStateRepository.saveAndFlush(MailboxSyncState.builder()
                        .mailbox(mailbox).folder(folder).build()));
            } catch (DataIntegrityViolationException ex) {
                return syncStateRepository.findByMailboxAndFolder(mailbox, folder).orElseThrow();
            }
        });
    }

    private void recordError(UUID stateId, String reason) {
        tx.executeWithoutResult(status -> syncStateRepository.findById(stateId).ifPresent(s -> {
            s.setLastErrorAt(LocalDateTime.now());
            s.setLastError(reason);
            syncStateRepository.save(s);
        }));
    }

    private static String hostName() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception ex) {
            return "ar";
        }
    }
}
