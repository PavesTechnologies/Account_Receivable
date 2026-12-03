package com.AccountReceivableManagement.service_Imple.collections;

import com.AccountReceivableManagement.config.properties.ImapProperties;
import com.AccountReceivableManagement.dto.collections.CollectionsDtos;
import com.AccountReceivableManagement.dto.incoming_email.IncomingEmailDtos;
import com.AccountReceivableManagement.entity.client_entity.Client;
import com.AccountReceivableManagement.entity.collections.CustomerFollowUpCommunication;
import com.AccountReceivableManagement.entity.collections.CustomerFollowUpEvent;
import com.AccountReceivableManagement.entity.incoming_email.IncomingEmail;
import com.AccountReceivableManagement.entity.invoice_generation.Invoice;
import com.AccountReceivableManagement.entity.receivable.Receivable;
import com.AccountReceivableManagement.entity_enums.collections.CommunicationChannel;
import com.AccountReceivableManagement.entity_enums.collections.FollowUpEmailStatus;
import com.AccountReceivableManagement.entity_enums.collections.FollowUpEventType;
import com.AccountReceivableManagement.entity_enums.collections.FollowUpStatus;
import com.AccountReceivableManagement.entity_enums.collections.PromiseStatus;
import com.AccountReceivableManagement.entity_enums.incoming_email.EmailClassification;
import com.AccountReceivableManagement.entity_enums.incoming_email.EmailMatchOutcome;
import com.AccountReceivableManagement.entity_enums.incoming_email.IgnoreReason;
import com.AccountReceivableManagement.entity_enums.incoming_email.IncomingEmailStatus;
import com.AccountReceivableManagement.entity_enums.incoming_email.PaymentConfirmationStatus;
import com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceStatus;
import com.AccountReceivableManagement.entity_enums.receivable.ReceivableStatus;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.repo.client.ClientRepository;
import com.AccountReceivableManagement.repo.collections.CustomerFollowUpCommunicationRepository;
import com.AccountReceivableManagement.repo.collections.CustomerFollowUpEventRepository;
import com.AccountReceivableManagement.repo.collections.CustomerFollowUpRepository;
import com.AccountReceivableManagement.repo.collections.PaymentPromiseEventRepository;
import com.AccountReceivableManagement.repo.collections.PaymentPromiseInstallmentRepository;
import com.AccountReceivableManagement.repo.collections.PaymentPromiseRepository;
import com.AccountReceivableManagement.repo.incoming_email.CustomerIssueEventRepository;
import com.AccountReceivableManagement.repo.incoming_email.CustomerIssueRepository;
import com.AccountReceivableManagement.repo.incoming_email.IncomingEmailAttachmentRepository;
import com.AccountReceivableManagement.repo.incoming_email.IncomingEmailRepository;
import com.AccountReceivableManagement.repo.incoming_email.PaymentConfirmationRepository;
import com.AccountReceivableManagement.repo.invoice_generation.InvoiceDeliveryRepository;
import com.AccountReceivableManagement.repo.invoice_generation.InvoiceRepository;
import com.AccountReceivableManagement.repo.payment.PaymentAllocationRepository;
import com.AccountReceivableManagement.repo.payment.PaymentRepository;
import com.AccountReceivableManagement.repo.receivable.ReceivableRepository;
import com.AccountReceivableManagement.security.Actor;
import com.AccountReceivableManagement.security.FinancialAction;
import com.AccountReceivableManagement.security.FinancialActionAuthorizer;
import com.AccountReceivableManagement.service_Imple.email.EmailDeliveryException;
import com.AccountReceivableManagement.service_Imple.incoming_email.FollowUpReplyLinker;
import com.AccountReceivableManagement.service_Imple.incoming_email.IncomingEmailProcessor;
import com.AccountReceivableManagement.service_Imple.incoming_email.IncomingEmailViews;
import com.AccountReceivableManagement.service_Imple.incoming_email.InvoiceReplyMatcher;
import com.AccountReceivableManagement.service_interface.email.EmailService;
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
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Customer follow-up emails end to end against a real (H2, MySQL mode) database: sending through a mocked SMTP
 * {@link EmailService} (validation, recipient, idempotency, failure and retry, audit history), then customer replies
 * processed by the real IMAP processing ({@link IncomingEmailProcessor} with {@link FollowUpReplyLinker}) and exposed
 * through the Email Response views. Verifies that nothing here touches follow-up completion, promises, payments or
 * balances.
 */
@DataJpaTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:follow_up_email;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class FollowUpEmailWorkflowTest {

    private static final UUID CUSTOMER = UUID.randomUUID();
    private static final UUID NO_EMAIL_CUSTOMER = UUID.randomUUID();
    private static final String CUSTOMER_EMAIL = "ap@acme.example";
    private static final String INVOICE_EMAIL = "billing@acme.example";
    private static final LocalDate TODAY = LocalDate.now();

    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private InvoiceRepository invoiceRepository;
    @Autowired private InvoiceDeliveryRepository deliveryRepository;
    @Autowired private ReceivableRepository receivableRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private PaymentAllocationRepository allocationRepository;
    @Autowired private PaymentPromiseRepository promiseRepository;
    @Autowired private PaymentPromiseInstallmentRepository installmentRepository;
    @Autowired private PaymentPromiseEventRepository promiseEventRepository;
    @Autowired private CustomerFollowUpRepository followUpRepository;
    @Autowired private CustomerFollowUpEventRepository followUpEventRepository;
    @Autowired private CustomerFollowUpCommunicationRepository communicationRepository;
    @Autowired private IncomingEmailRepository incomingEmailRepository;
    @Autowired private IncomingEmailAttachmentRepository attachmentRepository;
    @Autowired private PaymentConfirmationRepository confirmationRepository;
    @Autowired private CustomerIssueRepository issueRepository;
    @Autowired private CustomerIssueEventRepository issueEventRepository;

    private TransactionTemplate tx;
    private EmailService smtp;
    private FinancialActionAuthorizer authorizer;
    private PaymentPromiseService promises;
    private CustomerFollowUpService followUps;
    private FollowUpEmailService emails;
    private IncomingEmailProcessor processor;
    private IncomingEmailViews views;
    private final Actor fe = new Actor(1L, "fe@example.com");
    private final AtomicLong uid = new AtomicLong(1);

    @BeforeEach
    void setUp() {
        tx = new TransactionTemplate(transactionManager);
        ClientRepository clients = mock(ClientRepository.class);
        when(clients.findById(any())).thenAnswer(inv -> {
            UUID id = inv.getArgument(0);
            if (id.equals(CUSTOMER)) {
                return Optional.of(Client.builder().clientId(id).clientName("Acme").email(CUSTOMER_EMAIL).build());
            }
            return id.equals(NO_EMAIL_CUSTOMER)
                    ? Optional.of(Client.builder().clientId(id).clientName("No Mail Ltd").build()) : Optional.empty();
        });
        when(clients.existsByEmailIgnoreCase(anyString()))
                .thenAnswer(inv -> CUSTOMER_EMAIL.equalsIgnoreCase(inv.getArgument(0)));
        authorizer = mock(FinancialActionAuthorizer.class);
        when(authorizer.currentActor()).thenReturn(fe);
        when(authorizer.requirePermission(any())).thenReturn(fe);
        smtp = mock(EmailService.class);
        when(smtp.newMessageId()).thenAnswer(inv -> "<" + UUID.randomUUID() + ".follow-up@ar.example>");
        when(smtp.sendMessage(anyString(), anyString(), anyList(), anyString(), anyString()))
                .thenAnswer(inv -> inv.getArgument(0));

        promises = new PaymentPromiseService(promiseRepository, installmentRepository, promiseEventRepository,
                receivableRepository, invoiceRepository, clients, allocationRepository, incomingEmailRepository,
                authorizer, Clock.systemDefaultZone());
        followUps = new CustomerFollowUpService(followUpRepository, followUpEventRepository, clients, invoiceRepository,
                promises, authorizer, Clock.systemDefaultZone());
        emails = new FollowUpEmailService(followUpRepository, followUpEventRepository, communicationRepository, clients,
                invoiceRepository, deliveryRepository, receivableRepository, promises, incomingEmailRepository, smtp,
                authorizer, transactionManager);

        InvoiceReplyMatcher matcher = new InvoiceReplyMatcher(deliveryRepository, invoiceRepository, clients,
                incomingEmailRepository, issueRepository, communicationRepository);
        FollowUpReplyLinker linker = new FollowUpReplyLinker(communicationRepository, followUpEventRepository,
                incomingEmailRepository, clients, invoiceRepository, matcher);
        processor = new IncomingEmailProcessor(incomingEmailRepository, attachmentRepository, confirmationRepository,
                issueRepository, issueEventRepository, invoiceRepository, matcher, new ImapProperties(),
                transactionManager, linker);
        views = new IncomingEmailViews(invoiceRepository, attachmentRepository, communicationRepository);
    }

    @AfterEach
    void tearDown() {
        tx.executeWithoutResult(s -> {
            issueEventRepository.deleteAll();
            issueRepository.deleteAll();
            confirmationRepository.deleteAll();
            attachmentRepository.deleteAll();
            incomingEmailRepository.deleteAll();
            communicationRepository.deleteAll();
            followUpEventRepository.deleteAll();
            followUpRepository.deleteAll();
            promiseEventRepository.deleteAll();
            installmentRepository.deleteAll();
            promiseRepository.deleteAll();
            receivableRepository.deleteAll();
            invoiceRepository.deleteAll();
        });
    }

    // ================================================================ fixtures

    private UUID sentInvoice(String number, String amount) {
        return tx.execute(s -> {
            Invoice invoice = invoiceRepository.save(Invoice.builder().invoiceNumber(number).clientId(CUSTOMER)
                    .clientName("Acme").email(INVOICE_EMAIL).projectId(1L).billingPeriodStart(TODAY.minusDays(60))
                    .billingPeriodEnd(TODAY.minusDays(31)).currencyCode("USD").subtotal(new BigDecimal(amount))
                    .totalTaxAmount(BigDecimal.ZERO).grandTotal(new BigDecimal(amount)).taxCalculationId(UUID.randomUUID())
                    .invoiceDate(TODAY.minusDays(30)).dueDate(TODAY.minusDays(1)).generatedAt(LocalDateTime.now())
                    .status(InvoiceStatus.SENT).build());
            receivableRepository.save(Receivable.builder().invoice(invoice).invoiceNumber(number).clientId(CUSTOMER)
                    .clientName("Acme").projectId(1L).currencyCode("USD").invoiceDate(invoice.getInvoiceDate())
                    .dueDate(invoice.getDueDate()).invoiceAmount(new BigDecimal(amount))
                    .outstandingBalance(new BigDecimal(amount)).status(ReceivableStatus.OUTSTANDING).build());
            return invoice.getInvoiceId();
        });
    }

    private UUID followUp(UUID customer, UUID invoiceId, UUID promiseId) {
        return tx.execute(s -> followUps.create(new CollectionsDtos.FollowUpRequest(customer, invoiceId, promiseId,
                TODAY, CommunicationChannel.EMAIL, "Chase payment", "Customer asked for a reminder", null, null, null)))
                .followUp().followUpId();
    }

    private static CollectionsDtos.SendEmailRequest mail(String subject, String body, List<String> cc, String key) {
        return new CollectionsDtos.SendEmailRequest(subject, body, cc, List.of(), key);
    }

    private List<FollowUpEventType> history(UUID followUpId) {
        return followUpEventRepository.findByCustomerFollowUpIdOrderByOccurredAtAsc(followUpId).stream()
                .map(CustomerFollowUpEvent::getEventType).toList();
    }

    /** A customer email as the IMAP poller stores it, then processed by the real pipeline. */
    private IncomingEmail receive(String from, String inReplyTo, String references, String subject, String body) {
        UUID id = tx.execute(s -> incomingEmailRepository.save(IncomingEmail.builder().mailbox("ar@ar.example")
                .folder("INBOX").uidValidity(1L).uid(uid.getAndIncrement())
                .messageId("<" + UUID.randomUUID() + "@acme.example>").inReplyTo(inReplyTo).referencesHeader(references)
                .fromAddress(from).subject(subject).bodyText(body).receivedAt(LocalDateTime.now())
                .processingStatus(IncomingEmailStatus.RECEIVED).build()).getIncomingEmailId());
        processor.process(id);
        return incomingEmailRepository.findById(id).orElseThrow();
    }

    private <T> T inTx(Supplier<T> work) {
        return tx.execute(s -> work.get());
    }

    // ================================================================ sending

    @Test
    void send_fromPendingFollowUp_usesTheRegisteredEmail_persistsTheMessageId_andDoesNotCompleteTheFollowUp() {
        UUID invoice = sentInvoice("INV-FU-1", "5310.00");
        UUID f = followUp(CUSTOMER, invoice, null);

        CollectionsDtos.CommunicationView sent = emails.send(f, mail("Payment follow-up - Invoice INV-FU-1",
                "Dear Acme,\n\nPlease confirm the payment status.\n\nRegards", null, "K-1"));

        assertThat(sent.sendingStatus()).isEqualTo("SENT");
        assertThat(sent.deliveryStatus()).isEqualTo("UNKNOWN");
        assertThat(sent.recipient()).isEqualTo(CUSTOMER_EMAIL);
        assertThat(sent.messageId()).startsWith("<").endsWith(">").isEqualTo(sent.conversationId());
        assertThat(sent.invoiceNumber()).isEqualTo("INV-FU-1");
        assertThat(sent.sentAt()).isNotNull();
        verify(smtp).sendMessage(eq(sent.messageId()), eq(CUSTOMER_EMAIL), eq(List.of()),
                eq("Payment follow-up - Invoice INV-FU-1"), eq("Dear Acme,\n\nPlease confirm the payment status.\n\nRegards"));

        CustomerFollowUpCommunication stored = communicationRepository.findAll().get(0);
        assertThat(stored.getMessageId()).isEqualTo(sent.messageId());
        assertThat(stored.getBody()).contains("Please confirm the payment status.");
        assertThat(followUpRepository.findById(f).orElseThrow().getStatus()).isEqualTo(FollowUpStatus.PENDING);
        assertThat(history(f)).containsExactly(FollowUpEventType.CREATED, FollowUpEventType.EMAIL_SEND_REQUESTED,
                FollowUpEventType.EMAIL_SENT);
        // Accounting untouched.
        assertThat(receivableRepository.findByInvoiceId(invoice).orElseThrow().getOutstandingBalance())
                .isEqualByComparingTo("5310.00");
        assertThat(paymentRepository.count()).isZero();
    }

    @Test
    void send_fromInProgressFollowUp_isAllowed_andCancelledOrCompletedFollowUpsAreRefused() {
        UUID inProgress = followUp(CUSTOMER, null, null);
        inTx(() -> followUps.update(inProgress, new CollectionsDtos.FollowUpUpdateRequest(null, null, null, null,
                null, null, true)));
        assertThat(emails.send(inProgress, mail("Hello", "Body", null, null)).sendingStatus()).isEqualTo("SENT");
        assertThat(followUpRepository.findById(inProgress).orElseThrow().getStatus()).isEqualTo(FollowUpStatus.IN_PROGRESS);

        UUID cancelled = followUp(CUSTOMER, null, null);
        inTx(() -> followUps.cancel(cancelled, "Customer paid"));
        assertThatThrownBy(() -> emails.send(cancelled, mail("Hello", "Body", null, null)))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class).hasMessageContaining("CANCELLED");
        UUID completed = followUp(CUSTOMER, null, null);
        inTx(() -> followUps.complete(completed, "Spoke to AP"));
        assertThatThrownBy(() -> emails.send(completed, mail("Hello", "Body", null, null)))
                .hasMessageContaining("COMPLETED");
        verify(smtp, times(1)).sendMessage(anyString(), anyString(), anyList(), anyString(), anyString());
        assertThat(emails.context(cancelled).canSend()).isFalse();
    }

    @Test
    void validation_missingCustomerEmail_badContent_unregisteredCc_attachments() {
        UUID noMail = followUp(NO_EMAIL_CUSTOMER, null, null);
        assertThatThrownBy(() -> emails.send(noMail, mail("Hello", "Body", null, null)))
                .hasMessageContaining("no valid registered email");
        assertThat(emails.context(noMail).cannotSendReason()).contains("no valid registered email");

        UUID invoice = sentInvoice("INV-FU-2", "100.00");
        UUID f = followUp(CUSTOMER, invoice, null);
        assertThatThrownBy(() -> emails.send(f, mail("Line one\r\nBcc: x@evil.example", "Body", null, null)))
                .hasMessageContaining("single line");
        assertThatThrownBy(() -> emails.send(f, mail("Hello", "   ", null, null))).hasMessageContaining("message is required");
        assertThatThrownBy(() -> emails.send(f, mail("Hello", "Body", List.of("someone@other.example"), null)))
                .hasMessageContaining("not registered for this customer");
        assertThatThrownBy(() -> emails.send(f, mail("Hello", "Body", List.of("not-an-address"), null)))
                .hasMessageContaining("not a valid email");
        assertThatThrownBy(() -> emails.send(f, new CollectionsDtos.SendEmailRequest("Hello", "Body", null,
                List.of(UUID.randomUUID()), null))).hasMessageContaining("Attachments are not supported");
        verify(smtp, never()).sendMessage(anyString(), anyString(), anyList(), anyString(), anyString());
        assertThat(communicationRepository.count()).isZero();

        // The invoice's own registered address may be copied.
        CollectionsDtos.CommunicationView ok = emails.send(f, mail("Hello", "Body", List.of(INVOICE_EMAIL), null));
        assertThat(ok.cc()).containsExactly(INVOICE_EMAIL);
        assertThat(emails.context(f).allowedCcAddresses()).containsExactly(INVOICE_EMAIL);
    }

    @Test
    void smtpFailure_isRecordedAsFailed_andARetryWithTheSameKeyReusesTheRecord() {
        UUID f = followUp(CUSTOMER, null, null);
        when(smtp.sendMessage(anyString(), anyString(), anyList(), anyString(), anyString()))
                .thenThrow(new EmailDeliveryException("Failed to send", new RuntimeException("535 auth")))
                .thenAnswer(inv -> inv.getArgument(0));

        CollectionsDtos.CommunicationView failed = emails.send(f, mail("Hello", "Body", null, "RETRY-1"));
        assertThat(failed.sendingStatus()).isEqualTo("FAILED");
        assertThat(failed.sentAt()).isNull();
        assertThat(failed.failureReason()).contains("can be sent again");

        CollectionsDtos.CommunicationView retried = emails.send(f, mail("Hello", "Body", null, "RETRY-1"));
        assertThat(retried.communicationId()).isEqualTo(failed.communicationId());
        assertThat(retried.messageId()).isEqualTo(failed.messageId());
        assertThat(retried.sendingStatus()).isEqualTo("SENT");
        assertThat(retried.attempts()).isEqualTo(2);
        assertThat(communicationRepository.count()).isEqualTo(1);
        assertThat(history(f)).containsExactly(FollowUpEventType.CREATED, FollowUpEventType.EMAIL_SEND_REQUESTED,
                FollowUpEventType.EMAIL_SEND_FAILED, FollowUpEventType.EMAIL_SEND_REQUESTED, FollowUpEventType.EMAIL_SENT);
    }

    @Test
    void duplicates_sameKeyReplaysWithoutSending_noKeyIdenticalEmailIsRefused_keyReuseForOtherContentIsRefused() {
        UUID f = followUp(CUSTOMER, null, null);
        CollectionsDtos.CommunicationView first = emails.send(f, mail("Hello", "Body", null, "DUP-1"));
        CollectionsDtos.CommunicationView replay = emails.send(f, mail("Hello", "Body", null, "DUP-1"));
        assertThat(replay.communicationId()).isEqualTo(first.communicationId());
        assertThatThrownBy(() -> emails.send(f, mail("Hello", "Other body", null, "DUP-1")))
                .isInstanceOf(GlobalExceptionHandler.DuplicateResourceException.class);
        assertThatThrownBy(() -> emails.send(f, mail("Hello", "Body", null, null)))
                .isInstanceOf(GlobalExceptionHandler.DuplicateResourceException.class)
                .hasMessageContaining("less than 2 minutes");
        verify(smtp, times(1)).sendMessage(anyString(), anyString(), anyList(), anyString(), anyString());
        // Different content is a new email.
        emails.send(f, mail("Hello", "A different message", null, null));
        assertThat(emails.communications(f)).hasSize(2);
    }

    @Test
    void context_usesPersistedRecords_outstandingAndPromiseInstallments() {
        UUID invoice = sentInvoice("INV-FU-3", "21319.63");
        UUID promise = inTx(() -> promises.create(new CollectionsDtos.PromiseRequest(CUSTOMER, invoice, "USD",
                List.of(new CollectionsDtos.InstallmentRequest(TODAY.plusDays(5), new BigDecimal("10000.00"))),
                CommunicationChannel.EMAIL, null, null, null, null, null, null))).promise().promiseId();
        UUID f = followUp(CUSTOMER, invoice, promise);

        CollectionsDtos.EmailContext context = emails.context(f);

        assertThat(context.canSend()).isTrue();
        assertThat(context.customerEmail()).isEqualTo(CUSTOMER_EMAIL);
        assertThat(context.outstandingAmount()).isEqualByComparingTo("21319.63");
        assertThat(context.currency()).isEqualTo("USD");
        assertThat(context.promiseInstallments()).singleElement()
                .satisfies(i -> assertThat(i.promisedAmount()).isEqualByComparingTo("10000.00"));
        assertThat(context.suggestedSubject()).isEqualTo("Payment follow-up - Invoice INV-FU-3");
        assertThat(context.suggestedBody()).contains("USD 21319.63").contains("10000.00");
    }

    // ================================================================ replies (existing IMAP processing)

    @Test
    void replyByInReplyTo_isLinkedToFollowUpInvoiceAndPromise_keepsClassification_andChangesNoBalanceOrPromise() {
        UUID invoice = sentInvoice("INV-FU-4", "5310.00");
        UUID promise = inTx(() -> promises.create(new CollectionsDtos.PromiseRequest(CUSTOMER, invoice, "USD",
                List.of(new CollectionsDtos.InstallmentRequest(TODAY.plusDays(5), new BigDecimal("5310.00"))),
                CommunicationChannel.EMAIL, null, null, null, null, null, null))).promise().promiseId();
        UUID f = followUp(CUSTOMER, invoice, promise);
        CollectionsDtos.CommunicationView sent = emails.send(f, mail("Payment reminder", "Please pay.", null, null));

        IncomingEmail reply = receive(CUSTOMER_EMAIL, sent.messageId(), sent.messageId(), "Re: Payment reminder",
                "We have completed the payment of USD 5310 via wire. UTR: ABCD000111");

        assertThat(reply.getRelatedFollowUpCommunicationId()).isEqualTo(sent.communicationId());
        assertThat(reply.getMatchOutcome()).isEqualTo(EmailMatchOutcome.EXACT_MATCH);
        assertThat(reply.getMatchedInvoiceId()).isEqualTo(invoice);
        assertThat(reply.getMatchDetail()).contains("IN_REPLY_TO").contains("Follow-up");
        // The existing classification flow still decides: a payment claim -> confirmation pending verification.
        assertThat(reply.getClassification()).isEqualTo(EmailClassification.PAYMENT_COMPLETED);
        assertThat(confirmationRepository.findAll()).singleElement()
                .satisfies(c -> assertThat(c.getStatus()).isEqualTo(PaymentConfirmationStatus.PENDING_VERIFICATION));

        // Email Response page exposes the relationship.
        IncomingEmailDtos.FollowUpReply link = inTx(() -> views.summary(reply)).followUp();
        assertThat(link.relatedFollowUpId()).isEqualTo(f);
        assertThat(link.relatedInvoiceNumber()).isEqualTo("INV-FU-4");
        assertThat(link.relatedPaymentPromiseId()).isEqualTo(promise);
        assertThat(link.matchedOutgoingMessageId()).isEqualTo(sent.messageId()).isEqualTo(link.conversationId());

        // Follow-up history and communications.
        assertThat(history(f)).endsWith(FollowUpEventType.REPLY_RECEIVED);
        assertThat(emails.communications(f).get(0).relatedIncomingEmailIds()).containsExactly(reply.getIncomingEmailId());

        // Nothing financial changed: no payment, balance intact, promise still pending, follow-up not completed.
        assertThat(paymentRepository.count()).isZero();
        assertThat(receivableRepository.findByInvoiceId(invoice).orElseThrow().getOutstandingBalance())
                .isEqualByComparingTo("5310.00");
        assertThat(inTx(() -> promises.detail(promise)).promise().status()).isEqualTo(PromiseStatus.PENDING);
        assertThat(followUpRepository.findById(f).orElseThrow().getStatus()).isEqualTo(FollowUpStatus.PENDING);
    }

    @Test
    void replyByReferences_andMultipleRepliesInOneConversation_areAllLinked() {
        UUID f = followUp(CUSTOMER, sentInvoice("INV-FU-5", "100.00"), null);
        CollectionsDtos.CommunicationView sent = emails.send(f, mail("Reminder", "Please pay.", null, null));

        IncomingEmail first = receive(CUSTOMER_EMAIL, "<unknown@acme.example>", "<older@acme.example> " + sent.messageId(),
                "Re: Reminder", "Payment has been processed.");
        // A second reply in the thread, answering the customer's own first reply.
        IncomingEmail second = receive(CUSTOMER_EMAIL, first.getMessageId(), first.getMessageId(),
                "Re: Re: Reminder", "Adding the remittance advice.");

        assertThat(first.getRelatedFollowUpCommunicationId()).isEqualTo(sent.communicationId());
        assertThat(first.getMatchDetail()).contains("REFERENCES");
        assertThat(second.getRelatedFollowUpCommunicationId()).isEqualTo(sent.communicationId());
        assertThat(emails.communications(f).get(0).relatedIncomingEmailIds())
                .containsExactly(first.getIncomingEmailId(), second.getIncomingEmailId());
    }

    @Test
    void untrustedSender_subjectOnlyReply_andAmbiguousReferences_areNotLinked_andGoToManualReview() {
        UUID f = followUp(CUSTOMER, null, null);
        CollectionsDtos.CommunicationView a = emails.send(f, mail("Reminder A", "Please pay.", null, null));
        CollectionsDtos.CommunicationView b = emails.send(f, mail("Reminder B", "Please pay soon.", null, null));

        IncomingEmail stranger = receive("someone@evil.example", a.messageId(), a.messageId(), "Re: Reminder A",
                "Payment has been processed.");
        assertThat(stranger.getRelatedFollowUpCommunicationId()).isNull();
        assertThat(stranger.getMatchDetail()).contains("not a registered address");

        IncomingEmail subjectOnly = receive(CUSTOMER_EMAIL, null, null, "Re: Reminder A", "Paid yesterday.");
        assertThat(subjectOnly.getRelatedFollowUpCommunicationId()).isNull();

        IncomingEmail ambiguous = receive(CUSTOMER_EMAIL, null, a.messageId() + " " + b.messageId(),
                "Re: Reminders", "Paid.");
        assertThat(ambiguous.getRelatedFollowUpCommunicationId()).isNull();
        assertThat(ambiguous.getMatchDetail()).contains("2 different follow-up emails");
        assertThat(ambiguous.getProcessingStatus()).isEqualTo(IncomingEmailStatus.MANUAL_REVIEW);
        assertThat(history(f)).doesNotContain(FollowUpEventType.REPLY_RECEIVED);
    }

    @Test
    void replyToFollowUpWithoutInvoice_isLinkedButStaysInManualReview_andDuplicatesAreStillIgnored() {
        UUID f = followUp(CUSTOMER, null, null);
        CollectionsDtos.CommunicationView sent = emails.send(f, mail("General reminder", "Please pay.", null, null));

        IncomingEmail reply = receive(CUSTOMER_EMAIL, sent.messageId(), null, "Re: General reminder",
                "Payment has been processed.");
        assertThat(reply.getRelatedFollowUpCommunicationId()).isEqualTo(sent.communicationId());
        assertThat(reply.getMatchOutcome()).isEqualTo(EmailMatchOutcome.UNMATCHED);
        assertThat(reply.getProcessingStatus()).isEqualTo(IncomingEmailStatus.MANUAL_REVIEW);
        assertThat(confirmationRepository.count()).isZero();

        // The same message stored again (e.g. after a UIDVALIDITY change) is still a duplicate.
        UUID copy = tx.execute(s -> incomingEmailRepository.save(IncomingEmail.builder().mailbox("ar@ar.example")
                .folder("INBOX").uidValidity(2L).uid(1L).messageId(reply.getMessageId()).inReplyTo(sent.messageId())
                .fromAddress(CUSTOMER_EMAIL).subject("Re: General reminder").bodyText("Payment has been processed.")
                .receivedAt(LocalDateTime.now()).processingStatus(IncomingEmailStatus.RECEIVED).build())
                .getIncomingEmailId());
        processor.process(copy);
        IncomingEmail duplicate = incomingEmailRepository.findById(copy).orElseThrow();
        assertThat(duplicate.getIgnoreReason()).isEqualTo(IgnoreReason.DUPLICATE_MESSAGE_ID);
        assertThat(duplicate.getRelatedFollowUpCommunicationId()).isNull();
        assertThat(emails.communications(f).get(0).relatedIncomingEmailIds()).containsExactly(reply.getIncomingEmailId());
    }

    @Test
    void sendRequiresTheCustomerCommunicationPermission() {
        UUID f = followUp(CUSTOMER, null, null);
        when(authorizer.requirePermission(FinancialAction.CUSTOMER_COMMUNICATION))
                .thenThrow(new org.springframework.security.access.AccessDeniedException("not allowed"));
        assertThatThrownBy(() -> emails.send(f, mail("Hello", "Body", null, null)))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        verify(smtp, never()).sendMessage(anyString(), anyString(), anyList(), anyString(), anyString());
        assertThat(communicationRepository.findAll()).extracting(CustomerFollowUpCommunication::getSendingStatus)
                .doesNotContain(FollowUpEmailStatus.SENDING);
    }
}
