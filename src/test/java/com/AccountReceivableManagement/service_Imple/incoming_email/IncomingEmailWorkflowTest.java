package com.AccountReceivableManagement.service_Imple.incoming_email;

import com.AccountReceivableManagement.config.properties.ImapProperties;
import com.AccountReceivableManagement.dto.incoming_email.IncomingEmailDtos;
import com.AccountReceivableManagement.entity.incoming_email.CustomerIssue;
import com.AccountReceivableManagement.entity.incoming_email.IncomingEmail;
import com.AccountReceivableManagement.entity.incoming_email.MailboxSyncState;
import com.AccountReceivableManagement.entity.incoming_email.PaymentConfirmation;
import com.AccountReceivableManagement.entity.invoice_generation.Invoice;
import com.AccountReceivableManagement.entity.invoice_generation.InvoiceDelivery;
import com.AccountReceivableManagement.entity_enums.incoming_email.CustomerIssueCategory;
import com.AccountReceivableManagement.entity_enums.incoming_email.CustomerIssueEventType;
import com.AccountReceivableManagement.entity_enums.incoming_email.CustomerIssueStatus;
import com.AccountReceivableManagement.entity_enums.incoming_email.EmailClassification;
import com.AccountReceivableManagement.entity_enums.incoming_email.EmailMatchOutcome;
import com.AccountReceivableManagement.entity_enums.incoming_email.IgnoreReason;
import com.AccountReceivableManagement.entity_enums.incoming_email.IncomingEmailStatus;
import com.AccountReceivableManagement.entity_enums.incoming_email.IssueResolutionStatus;
import com.AccountReceivableManagement.entity_enums.incoming_email.PaymentConfirmationStatus;
import com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceDeliveryStatus;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.repo.client.ClientRepository;
import com.AccountReceivableManagement.repo.incoming_email.CustomerIssueDocumentRepository;
import com.AccountReceivableManagement.repo.incoming_email.CustomerIssueEventRepository;
import com.AccountReceivableManagement.repo.incoming_email.CustomerIssueRepository;
import com.AccountReceivableManagement.repo.incoming_email.IncomingEmailAttachmentRepository;
import com.AccountReceivableManagement.repo.incoming_email.IncomingEmailRepository;
import com.AccountReceivableManagement.repo.incoming_email.MailboxSyncStateRepository;
import com.AccountReceivableManagement.repo.incoming_email.PaymentConfirmationRepository;
import com.AccountReceivableManagement.repo.invoice_generation.InvoiceDeliveryRepository;
import com.AccountReceivableManagement.repo.invoice_generation.InvoiceRepository;
import com.AccountReceivableManagement.security.Actor;
import com.AccountReceivableManagement.security.FinancialAction;
import com.AccountReceivableManagement.security.FinancialActionAuthorizer;
import com.AccountReceivableManagement.service_Imple.email.EmailDeliveryException;
import com.AccountReceivableManagement.service_interface.email.EmailService;
import jakarta.mail.AuthenticationFailedException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Incoming client email end to end against a real (H2, MySQL mode) database: polling with a mocked mailbox,
 * durable storage, de-duplication, invoice matching, classification, payment confirmations, customer issues and the
 * resolution flow through a mocked SMTP {@link EmailService}. The invoice side (invoice, delivery, client) is mocked
 * and verified to be only read.
 */
@DataJpaTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:incoming_email;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class IncomingEmailWorkflowTest {

    private static final String MAILBOX = "ar-mailbox@example.com";
    private static final String CLIENT_EMAIL = "payer@client.example";
    private static final String INVOICE_NUMBER = "INV-20261124100000-ABC123";
    private static final String INVOICE_MESSAGE_ID = "<invoice-1@mail.example>";

    @Autowired private IncomingEmailRepository incomingEmailRepository;
    @Autowired private IncomingEmailAttachmentRepository attachmentRepository;
    @Autowired private PaymentConfirmationRepository paymentConfirmationRepository;
    @Autowired private CustomerIssueRepository issueRepository;
    @Autowired private CustomerIssueEventRepository eventRepository;
    @Autowired private CustomerIssueDocumentRepository documentRepository;
    @Autowired private MailboxSyncStateRepository syncStateRepository;
    @Autowired private PlatformTransactionManager transactionManager;

    private TransactionTemplate tx;
    private ImapProperties properties;
    private ImapMailboxClient mailbox;
    private InvoiceRepository invoiceRepository;
    private InvoiceDeliveryRepository deliveryRepository;
    private EmailService emailService;
    private FinancialActionAuthorizer authorizer;
    private MailboxPollingService poller;
    private IncomingEmailService incomingEmailService;
    private CustomerIssueService issueService;
    private UUID invoiceId;

    private final Actor executive = new Actor(1L, "fe@example.com");
    private final Actor manager = new Actor(2L, "fm@example.com");

    @BeforeEach
    void setUp() {
        tx = new TransactionTemplate(transactionManager);
        properties = new ImapProperties();
        properties.setEnabled(true);
        properties.setUsername(MAILBOX);
        properties.setPassword("app-password");
        properties.setMaxAttachmentBytes(1024);

        invoiceId = UUID.randomUUID();
        Invoice invoice = Invoice.builder().invoiceId(invoiceId).invoiceNumber(INVOICE_NUMBER)
                .clientId(UUID.randomUUID()).clientName("Client Ltd").email(CLIENT_EMAIL)
                .currencyCode("INR").grandTotal(new BigDecimal("118000.00")).build();
        InvoiceDelivery delivery = InvoiceDelivery.builder().invoiceDeliveryId(UUID.randomUUID()).invoiceId(invoiceId)
                .recipientEmail(CLIENT_EMAIL).status(InvoiceDeliveryStatus.SENT).providerMessageId(INVOICE_MESSAGE_ID)
                .build();

        invoiceRepository = mock(InvoiceRepository.class);
        deliveryRepository = mock(InvoiceDeliveryRepository.class);
        ClientRepository clientRepository = mock(ClientRepository.class);
        when(invoiceRepository.findById(invoiceId)).thenReturn(Optional.of(invoice));
        when(invoiceRepository.findByInvoiceNumberIn(any())).thenAnswer(inv ->
                ((Collection<?>) inv.getArgument(0)).contains(INVOICE_NUMBER) ? List.of(invoice) : List.of());
        when(deliveryRepository.findByProviderMessageIdIn(any())).thenAnswer(inv ->
                ((Collection<?>) inv.getArgument(0)).contains(INVOICE_MESSAGE_ID) ? List.of(delivery) : List.of());
        when(deliveryRepository.findByInvoiceIdOrderByCreatedAtDesc(invoiceId)).thenReturn(List.of(delivery));
        when(deliveryRepository.existsByInvoiceIdAndStatusIn(eq(invoiceId), any())).thenReturn(true);
        when(deliveryRepository.existsByRecipientEmailIgnoreCase(CLIENT_EMAIL)).thenReturn(true);
        when(clientRepository.findById(any())).thenReturn(Optional.empty());

        mailbox = mock(ImapMailboxClient.class);
        emailService = mock(EmailService.class);
        authorizer = mock(FinancialActionAuthorizer.class);
        when(authorizer.currentActor()).thenReturn(executive);
        when(authorizer.requirePermission(FinancialAction.CUSTOMER_ISSUE_RESOLUTION_APPROVAL)).thenReturn(manager);
        when(authorizer.requirePermission(FinancialAction.CUSTOMER_COMMUNICATION)).thenReturn(executive);

        InvoiceReplyMatcher matcher = new InvoiceReplyMatcher(deliveryRepository, invoiceRepository, clientRepository,
                incomingEmailRepository, issueRepository);
        IncomingEmailProcessor processor = new IncomingEmailProcessor(incomingEmailRepository, attachmentRepository,
                paymentConfirmationRepository, issueRepository, eventRepository, invoiceRepository, matcher,
                properties, transactionManager);
        IncomingEmailStore store = new IncomingEmailStore(incomingEmailRepository, attachmentRepository, properties);
        poller = new MailboxPollingService(properties, mailbox, store, processor, syncStateRepository,
                incomingEmailRepository, transactionManager);
        IncomingEmailViews views = new IncomingEmailViews(invoiceRepository, attachmentRepository);
        incomingEmailService = new IncomingEmailService(properties, mailbox, poller, syncStateRepository,
                incomingEmailRepository, attachmentRepository, paymentConfirmationRepository, issueRepository,
                invoiceRepository, deliveryRepository, processor, matcher, views, authorizer);
        issueService = new CustomerIssueService(issueRepository, eventRepository, documentRepository,
                incomingEmailRepository, invoiceRepository, matcher, emailService, authorizer, properties, views);
    }

    @AfterEach
    void tearDown() {
        tx.executeWithoutResult(s -> {
            documentRepository.deleteAll();
            eventRepository.deleteAll();
            issueRepository.deleteAll();
            paymentConfirmationRepository.deleteAll();
            attachmentRepository.deleteAll();
            incomingEmailRepository.deleteAll();
            syncStateRepository.deleteAll();
        });
    }

    // ================================================================ helpers

    private ParsedEmail reply(long uidValidity, long uid, String messageId, String inReplyTo, String from,
                              String subject, String body, ParsedEmail.Attachment... attachments) {
        return new ParsedEmail(uidValidity, uid, messageId, inReplyTo, inReplyTo, from, "Client Accounts", MAILBOX,
                null, subject, body, null, false, LocalDateTime.now(), LocalDateTime.now(),
                List.of(attachments), null, null);
    }

    private static ParsedEmail.Attachment pdf(String name) {
        return new ParsedEmail.Attachment(name, "application/pdf", AttachmentInspectorTest.PDF,
                AttachmentInspectorTest.PDF.length, false);
    }

    private void mailboxReturns(long uidValidity, long highestUid, ParsedEmail... emails) throws Exception {
        when(mailbox.fetchNew(any(), any())).thenReturn(
                new ImapMailboxClient.FetchResult(uidValidity, List.of(emails), false, highestUid));
    }

    private IncomingEmail onlyEmail() {
        List<IncomingEmail> all = incomingEmailRepository.findAll();
        assertThat(all).hasSize(1);
        return all.get(0);
    }

    private <T> T inTx(Supplier<T> work) {
        return tx.execute(s -> work.get());
    }

    private CustomerIssue issueFromNotPaidReply() throws Exception {
        mailboxReturns(7, 20, reply(7, 20, "<reply-2@client.example>", null, CLIENT_EMAIL,
                "Re: Invoice " + INVOICE_NUMBER + " - Paves",
                "Payment is on hold because the GST number is incorrect on the invoice."));
        poller.pollNow();
        return issueRepository.findAll().get(0);
    }

    // ================================================================ scenario A

    @Test
    void paymentCompletedReply_createsPendingConfirmationWithReceipt_andNeverTouchesTheInvoice() throws Exception {
        mailboxReturns(7, 10, reply(7, 10, "<reply-1@client.example>", INVOICE_MESSAGE_ID, CLIENT_EMAIL,
                "Re: Invoice " + INVOICE_NUMBER,
                "We have completed the payment of INR 1,18,000 via NEFT. UTR: HDFC0001234567", pdf("receipt.pdf")));

        MailboxPollingService.PollSummary summary = poller.pollNow();

        assertThat(summary.stored()).isEqualTo(1);
        IncomingEmail email = onlyEmail();
        assertThat(email.getProcessingStatus()).isEqualTo(IncomingEmailStatus.PROCESSED);
        assertThat(email.getMatchOutcome()).isEqualTo(EmailMatchOutcome.EXACT_MATCH);
        assertThat(email.getMatchDetail()).contains("IN_REPLY_TO");
        assertThat(email.getClassification()).isEqualTo(EmailClassification.PAYMENT_COMPLETED);

        PaymentConfirmation confirmation = paymentConfirmationRepository.findAll().get(0);
        assertThat(confirmation.getStatus()).isEqualTo(PaymentConfirmationStatus.PENDING_VERIFICATION);
        assertThat(confirmation.getInvoiceId()).isEqualTo(invoiceId);
        assertThat(confirmation.getReportedAmount()).isEqualByComparingTo("118000");
        assertThat(confirmation.getTransactionReference()).isEqualTo("HDFC0001234567");
        assertThat(confirmation.getPaymentMethod()).isEqualTo("NEFT");
        assertThat(confirmation.getReceiptCount()).isEqualTo(1);
        assertThat(confirmation.getEvidenceMissing()).isFalse();
        assertThat(attachmentRepository.findAll()).singleElement().satisfies(a -> {
            assertThat(a.getAccepted()).isTrue();
            assertThat(a.getChecksumSha256()).hasSize(64);
            assertThat(a.getStoredFileName()).endsWith(".pdf").doesNotContain("receipt");
        });

        // A client statement settles nothing.
        verify(invoiceRepository, never()).save(any());
        verify(deliveryRepository, never()).save(any());

        MailboxSyncState state = syncStateRepository.findAll().get(0);
        assertThat(state.getUidValidity()).isEqualTo(7L);
        assertThat(state.getLastProcessedUid()).isEqualTo(10L);
        assertThat(state.getLeaseOwner()).isNull();
    }

    @Test
    void refetchAfterRestart_andSameMessageUnderNewUidValidity_neverDuplicate() throws Exception {
        ParsedEmail paid = reply(7, 10, "<reply-1@client.example>", INVOICE_MESSAGE_ID, CLIENT_EMAIL,
                "Re: Invoice", "Payment has been processed.");
        mailboxReturns(7, 10, paid);
        poller.pollNow();
        poller.pollNow(); // e.g. restart before the checkpoint moved: the same UID is fetched again

        mailboxReturns(8, 99, reply(8, 99, "<reply-1@client.example>", INVOICE_MESSAGE_ID, CLIENT_EMAIL,
                "Re: Invoice", "Payment has been processed."));
        poller.pollNow(); // folder renumbered (UIDVALIDITY changed): same Message-ID, new UID

        assertThat(incomingEmailRepository.findAll()).hasSize(2);
        assertThat(incomingEmailRepository.findAll()).anySatisfy(e -> {
            assertThat(e.getProcessingStatus()).isEqualTo(IncomingEmailStatus.IGNORED);
            assertThat(e.getIgnoreReason()).isEqualTo(IgnoreReason.DUPLICATE_MESSAGE_ID);
        });
        assertThat(paymentConfirmationRepository.findAll()).hasSize(1);
    }

    // ================================================================ scenario B

    @Test
    void paymentNotCompletedReply_byInvoiceNumber_createsIssue_resolvedApprovedAndSentThroughSmtp() throws Exception {
        CustomerIssue issue = issueFromNotPaidReply();
        UUID id = issue.getCustomerIssueId();
        assertThat(issue.getStatus()).isEqualTo(CustomerIssueStatus.OPEN);
        assertThat(issue.getCategory()).isEqualTo(CustomerIssueCategory.TAX_DETAILS);
        assertThat(issue.getReportedReason()).contains("GST number is incorrect");
        assertThat(onlyEmail().getMatchDetail()).contains("INVOICE_NUMBER");

        inTx(() -> issueService.assign(id, new IncomingEmailDtos.AssignRequest(1L, "Finance Exec", null)));
        inTx(() -> issueService.recordResolution(id, new IncomingEmailDtos.ResolutionRequest(
                "We have reissued the invoice with the correct GSTIN.")));
        assertThat(issueRepository.findById(id).orElseThrow().getResolutionStatus())
                .isEqualTo(IssueResolutionStatus.RESOLUTION_DRAFT);

        // Not sendable before approval.
        assertThatThrownBy(() -> inTx(() -> issueService.sendResponse(id)))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class);

        inTx(() -> issueService.approveResolution(id));
        verify(authorizer).requireDifferentFromMaker(1L, manager, "resolution");

        when(emailService.sendReply(anyString(), anyString(), anyString(), any(), any(), any()))
                .thenReturn("<response-1@mail.example>");
        IncomingEmailDtos.CustomerIssueDetail sent = inTx(() -> issueService.sendResponse(id));

        assertThat(sent.issue().resolutionStatus()).isEqualTo(IssueResolutionStatus.RESPONSE_SENT);
        assertThat(sent.issue().status()).isEqualTo(CustomerIssueStatus.RESPONSE_SENT);
        assertThat(sent.responseRecipient()).isEqualTo(CLIENT_EMAIL);
        verify(emailService).sendReply(eq(CLIENT_EMAIL), eq("Re: Invoice " + INVOICE_NUMBER + " - Paves"),
                anyString(), eq("<reply-2@client.example>"), eq("<reply-2@client.example>"), any());
        assertThat(issueRepository.findById(id).orElseThrow().getResponseMessageId())
                .isEqualTo("<response-1@mail.example>");

        // Never sent twice; closing is a separate, explicit step.
        assertThatThrownBy(() -> inTx(() -> issueService.sendResponse(id)))
                .hasMessageContaining("already sent");
        inTx(() -> issueService.close(id, null));
        assertThat(eventRepository.findByCustomerIssueIdOrderByOccurredAtAsc(id))
                .extracting(e -> e.getEventType())
                .containsExactly(CustomerIssueEventType.CREATED, CustomerIssueEventType.ASSIGNED,
                        CustomerIssueEventType.RESOLUTION_RECORDED, CustomerIssueEventType.RESOLUTION_APPROVED,
                        CustomerIssueEventType.RESPONSE_SENT, CustomerIssueEventType.CLOSED);
    }

    @Test
    void smtpFailure_isRecordedAsDeliveryFailed_issueNotClosed_andCanBeSentAgain() throws Exception {
        properties.getResolution().setApprovalRequired(false);
        UUID id = issueFromNotPaidReply().getCustomerIssueId();
        inTx(() -> issueService.recordResolution(id, new IncomingEmailDtos.ResolutionRequest("Corrected invoice attached.")));
        when(emailService.sendReply(anyString(), anyString(), anyString(), any(), any(), any()))
                .thenThrow(new EmailDeliveryException("Failed to send the email through the configured mail provider.", null))
                .thenReturn("<response-2@mail.example>");

        IncomingEmailDtos.CustomerIssueDetail failed = inTx(() -> issueService.sendResponse(id));
        assertThat(failed.issue().resolutionStatus()).isEqualTo(IssueResolutionStatus.DELIVERY_FAILED);
        assertThat(failed.issue().status()).isEqualTo(CustomerIssueStatus.RESOLVED);
        assertThat(failed.responseFailureReason()).isNotBlank();

        IncomingEmailDtos.CustomerIssueDetail retried = inTx(() -> issueService.sendResponse(id));
        assertThat(retried.issue().resolutionStatus()).isEqualTo(IssueResolutionStatus.RESPONSE_SENT);
        assertThat(retried.responseAttempts()).isEqualTo(2);
    }

    // ================================================================ routing to manual review / ignore

    @Test
    void unreliableMatches_goToManualReview_andUnrelatedMailIsIgnoredWithoutKeepingContent() throws Exception {
        mailboxReturns(7, 33,
                // known client, no invoice reference -> UNMATCHED, manual review
                reply(7, 31, "<a@x>", null, CLIENT_EMAIL, "Hello", "We have completed the payment."),
                // links to the invoice but comes from another address -> INVALID_CUSTOMER_MATCH
                reply(7, 32, "<b@x>", INVOICE_MESSAGE_ID, "someone@else.example", "Re: Invoice", "Payment has been processed."),
                // nothing to do with AR -> IGNORED, content dropped
                reply(7, 33, "<c@x>", null, "newsletter@shop.example", "Black Friday", "Big discounts!"));

        poller.pollNow();

        List<IncomingEmail> emails = incomingEmailRepository.findAll();
        assertThat(emails).filteredOn(e -> e.getUid() == 31).singleElement().satisfies(e -> {
            assertThat(e.getProcessingStatus()).isEqualTo(IncomingEmailStatus.MANUAL_REVIEW);
            assertThat(e.getMatchOutcome()).isEqualTo(EmailMatchOutcome.UNMATCHED);
        });
        assertThat(emails).filteredOn(e -> e.getUid() == 32).singleElement().satisfies(e -> {
            assertThat(e.getProcessingStatus()).isEqualTo(IncomingEmailStatus.MANUAL_REVIEW);
            assertThat(e.getMatchOutcome()).isEqualTo(EmailMatchOutcome.INVALID_CUSTOMER_MATCH);
        });
        UUID unrelatedId = emails.stream().filter(e -> e.getUid() == 33).findFirst().orElseThrow().getIncomingEmailId();
        IncomingEmailDtos.IncomingEmailDetail unrelated = inTx(() -> incomingEmailService.detail(unrelatedId));
        assertThat(unrelated.processingStatus()).isEqualTo(IncomingEmailStatus.IGNORED);
        assertThat(unrelated.ignoreReason()).isEqualTo(IgnoreReason.UNRELATED);
        assertThat(unrelated.bodyText()).isNull();
        assertThat(paymentConfirmationRepository.findAll()).isEmpty();
        assertThat(issueRepository.findAll()).isEmpty();

        // Finance confirms the first one manually.
        UUID reviewId = emails.stream().filter(e -> e.getUid() == 31).findFirst().orElseThrow().getIncomingEmailId();
        IncomingEmailDtos.IncomingEmailDetail reviewed = inTx(() -> incomingEmailService.review(reviewId,
                new IncomingEmailDtos.ReviewRequest(EmailClassification.PAYMENT_COMPLETED, invoiceId, false, null)));
        assertThat(reviewed.processingStatus()).isEqualTo(IncomingEmailStatus.PROCESSED);
        assertThat(reviewed.paymentConfirmationId()).isNotNull();
        assertThat(paymentConfirmationRepository.findAll().get(0).getEvidenceMissing()).isTrue();
        // ...and it cannot produce a second record.
        assertThatThrownBy(() -> inTx(() -> incomingEmailService.review(reviewId,
                new IncomingEmailDtos.ReviewRequest(EmailClassification.PAYMENT_NOT_COMPLETED, invoiceId, false, null))))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class);
    }

    // ================================================================ reliability

    @Test
    void imapFailure_isRecordedSanitized_checkpointUntouched_andNothingThrown() throws Exception {
        when(mailbox.fetchNew(any(), any())).thenThrow(new AuthenticationFailedException("[AUTH] secret banner"));

        MailboxPollingService.PollSummary summary = poller.pollNow();

        MailboxSyncState state = syncStateRepository.findAll().get(0);
        assertThat(summary.message()).startsWith("Authentication failed");
        assertThat(state.getLastError()).doesNotContain("secret").startsWith("Authentication failed");
        assertThat(state.getLastProcessedUid()).isNull();
        assertThat(state.getLeaseOwner()).isNull();
    }

    @Test
    void leaseHeldByAnotherInstance_skipsThePoll() throws Exception {
        MailboxSyncState state = poller.stateForMailbox();
        tx.executeWithoutResult(s -> {
            MailboxSyncState held = syncStateRepository.findById(state.getMailboxSyncStateId()).orElseThrow();
            held.setLeaseOwner("other-instance");
            held.setLeaseUntil(LocalDateTime.now().plusMinutes(5));
            syncStateRepository.save(held);
        });

        assertThat(poller.pollNow().ran()).isFalse();
        verify(mailbox, never()).fetchNew(any(), any());
    }

    @Test
    void disabledOrUnconfiguredImap_neverConnects() throws Exception {
        properties.setEnabled(false);
        assertThat(poller.pollNow().ran()).isFalse();
        properties.setEnabled(true);
        properties.setPassword(" ");
        assertThat(poller.pollNow().message()).contains("not configured");
        verify(mailbox, never()).fetchNew(any(), any());
    }

    @Test
    void firstSyncWithoutMessages_startsFromTheCurrentEndOfTheMailbox() throws Exception {
        mailboxReturns(7, 500);

        poller.pollNow();

        assertThat(syncStateRepository.findAll().get(0).getLastProcessedUid()).isEqualTo(500L);
        assertThat(new ArrayList<>(incomingEmailRepository.findAll())).isEmpty();
    }
}
