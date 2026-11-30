package com.AccountReceivableManagement.cdc.processor;

import com.AccountReceivableManagement.cdc.entity.CdcInbox;
import com.AccountReceivableManagement.cdc.payload.CdcEventPayload;
import com.AccountReceivableManagement.cdc.service.CdcInboxService;
import com.AccountReceivableManagement.cdc.service.ClientDataProcessor;
import com.AccountReceivableManagement.cdc.service.MilestoneDataProcessor;
import com.AccountReceivableManagement.cdc.service.ProjectDataProcessor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

@Slf4j
@Component
// Defaults to enabled; only the local-demo profile switches it off (it must never poll a shared cdc_inbox).
@ConditionalOnProperty(name = "ar.cdc.inbox-processor.enabled", havingValue = "true", matchIfMissing = true)
@RequiredArgsConstructor
public class InboxEventProcessor {

    /**
     * How many times an event is attempted before it is dead-lettered. One shared constant: the retry sweep selects on
     * it and {@code markAsFailed} dead-letters on it, so the two can never disagree and leave an event that is neither
     * retried nor recorded as abandoned.
     */
    static final int MAX_RETRIES = 3;

    private final CdcInboxService cdcInboxService;
    private final ClientDataProcessor clientDataProcessor;
    private final ProjectDataProcessor projectDataProcessor;
    private final MilestoneDataProcessor milestoneDataProcessor;

    /**
     * Process pending CDC events from the inbox.
     * Runs every 5 seconds by default.
     */
    @Scheduled(fixedDelay = 5000, initialDelay = 10000)
    public void processPendingEvents() {
        try {
            List<CdcInbox> pendingEvents = cdcInboxService.findPendingEvents();

            if (pendingEvents.isEmpty()) {
                return;
            }

            log.info("Found {} pending CDC events to process", pendingEvents.size());

            for (CdcInbox inboxEvent : pendingEvents) {
                processSingleEvent(inboxEvent);
            }

        } catch (Exception e) {
            log.error("Error during CDC inbox event processing", e);
        }
    }

    /**
     * Process a single inbox event with idempotency and error handling.
     */
    private void processSingleEvent(CdcInbox inboxEvent) {
        // The batch fetch in processPendingEvents() is a plain SELECT, so two instances (e.g. two pods
        // overlapping during a rolling deploy, since this app's rollingUpdate uses maxSurge=1/maxUnavailable=0)
        // can both see the same PENDING row. Claim it atomically first; lose the race, skip it.
        if (!cdcInboxService.tryClaim(inboxEvent.getId())) {
            log.debug("CDC inbox event already claimed by another instance - ID: {}", inboxEvent.getId());
            return;
        }

        try {
            log.info("Processing CDC inbox event - ID: {}, EntityType: {}, EntityId: {}, Operation: {}",
                    inboxEvent.getId(), inboxEvent.getEntityType(), inboxEvent.getEntityId(), inboxEvent.getOperation());

            // Deserialize payload
            CdcEventPayload payload = cdcInboxService.deserializePayload(inboxEvent.getPayload());

            log.info("[PROJECT-CDC] Deserialized payload - Operation: {}, EntityId: {}, EntityType: {}",
                    payload.getOperation(), payload.getEntityId(), payload.getEntityType());

            // Route to appropriate handler based on connector/entity type
            routeEvent(payload, inboxEvent);

            // Mark as processed on success
            cdcInboxService.markAsProcessed(inboxEvent.getId());

            log.info("Successfully processed CDC inbox event - ID: {}", inboxEvent.getId());

        } catch (Exception e) {
            log.error("Failed to process CDC inbox event - ID: {}, EntityType: {}, EntityId: {}",
                    inboxEvent.getId(), inboxEvent.getEntityType(), inboxEvent.getEntityId(), e);

            // Back to FAILED for the retry sweep, or DEAD_LETTER once the attempts are used up.
            cdcInboxService.markAsFailed(inboxEvent.getId(), e.getMessage(), MAX_RETRIES);
        }
    }

    /**
     * Route the event to the appropriate handler based on connector/entity type.
     * This method is designed to be generic for future handlers (Invoice, Project, Employee, etc.).
     */
    private void routeEvent(CdcEventPayload payload, CdcInbox inboxEvent) {

        String entityType = inboxEvent.getEntityType();

        log.info("Routing CDC event - Connector: {}, EntityType: {}",
                inboxEvent.getConnectorName(),
                entityType);

        switch (entityType.toUpperCase()) {

            case "RMS-CLIENT":
                log.info("Routing to ClientDataProcessor");
                clientDataProcessor.process(payload);
                break;

            case "PMS-PROJECTS":
                log.info("Routing to ProjectDataProcessor");
                projectDataProcessor.process(payload);
                break;

            case "PMS-PROJECT_MILESTONES":
                log.info("Routing to MilestoneDataProcessor");
                milestoneDataProcessor.process(payload);
                break;

            // Future handlers
            // case "RMS-EMPLOYEE":
            //     employeeDataProcessor.process(payload);
            //     break;
            //
            // case "RMS-INVOICE":
            //     invoiceDataProcessor.process(payload);
            //     break;

            default:
                String errorMsg = String.format(
                        "No handler found for Connector=%s, EntityType=%s",
                        inboxEvent.getConnectorName(),
                        entityType
                );
                log.error(errorMsg);
                throw new IllegalArgumentException(errorMsg);
        }
    }

    /**
     * Process failed events that are eligible for retry.
     * Runs every 30 seconds. An event whose attempts are used up is not selected here: it has already been
     * dead-lettered by {@code markAsFailed}, and is reported by {@code CdcInboxDeadLetterMonitor} until it is replayed.
     */
    @Scheduled(fixedDelay = 30000, initialDelay = 30000)
    public void retryFailedEvents() {
        try {
//            List<CdcInbox> failedEvents = cdcInboxService.findFailedEventsForRetry(MAX_RETRIES);
            List<CdcInbox> failedEvents = cdcInboxService.findFailedEventsForRetry(CdcInboxService.MAX_RETRIES);

            if (failedEvents.isEmpty()) {
                return;
            }

            log.info("Found {} failed CDC events eligible for retry", failedEvents.size());

            for (CdcInbox failedEvent : failedEvents) {
                log.info("Retrying failed CDC event - ID: {}, RetryCount: {}",
                        failedEvent.getId(), failedEvent.getRetryCount());

                // Mark as pending for reprocessing
                cdcInboxService.markForRetry(failedEvent.getId());
            }

        } catch (Exception e) {
            log.error("Error during CDC failed event retry processing", e);
        }
    }
}
