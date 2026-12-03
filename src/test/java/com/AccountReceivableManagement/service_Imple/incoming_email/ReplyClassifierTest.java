package com.AccountReceivableManagement.service_Imple.incoming_email;

import com.AccountReceivableManagement.entity_enums.incoming_email.CustomerIssueCategory;
import com.AccountReceivableManagement.entity_enums.incoming_email.EmailClassification;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

class ReplyClassifierTest {

    private static ReplyClassifier.Result classify(String body, int receipts) {
        return ReplyClassifier.classify(body, null, receipts);
    }

    @Test
    void completionStatementWithReceipt_isPaymentCompleted_withExtractedDetails() {
        ReplyClassifier.Result r = classify("""
                Hi,
                We have completed the payment of INR 1,18,000.00 via NEFT on 2026-11-20.
                UTR: HDFC0001234567. Please find the payment receipt attached.
                Regards, Accounts
                """, 1);

        assertThat(r.classification()).isEqualTo(EmailClassification.PAYMENT_COMPLETED);
        assertThat(r.explanation()).contains("we-have-paid").contains("1 receipt attachment");
        assertThat(r.paymentDetails().amount()).isEqualByComparingTo(new BigDecimal("118000.00"));
        assertThat(r.paymentDetails().currency()).isEqualTo("INR");
        assertThat(r.paymentDetails().paymentDate()).isEqualTo(LocalDate.of(2026, 11, 20));
        assertThat(r.paymentDetails().transactionReference()).isEqualTo("HDFC0001234567");
        assertThat(r.paymentDetails().paymentMethod()).isEqualTo("NEFT");
    }

    @Test
    void paymentProcessedWithoutReceipt_isStillCompleted_noValueFabricated() {
        ReplyClassifier.Result r = classify("Payment has been processed today.", 0);

        assertThat(r.classification()).isEqualTo(EmailClassification.PAYMENT_COMPLETED);
        assertThat(r.explanation()).contains("no supporting evidence");
        assertThat(r.paymentDetails().amount()).isNull();
        assertThat(r.paymentDetails().paymentDate()).isNull();
        assertThat(r.paymentDetails().transactionReference()).isNull();
    }

    @Test
    void severalDifferentAmountsOrAmbiguousNumericDate_areNotGuessed() {
        ReplyClassifier.Result r = classify(
                "We have paid INR 50,000 now and INR 68,000 will follow. Paid on 05/11/2026.", 1);

        assertThat(r.classification()).isEqualTo(EmailClassification.PAYMENT_COMPLETED);
        assertThat(r.paymentDetails().amount()).isNull();
        assertThat(r.paymentDetails().paymentDate()).isNull();
    }

    @Test
    void pendingStatement_isPaymentNotCompleted() {
        ReplyClassifier.Result r = classify("The payment is still pending with our finance team.", 0);

        assertThat(r.classification()).isEqualTo(EmailClassification.PAYMENT_NOT_COMPLETED);
        assertThat(r.issueCategory()).isEqualTo(CustomerIssueCategory.PAYMENT_PENDING);
        assertThat(r.paymentDetails()).isNull();
    }

    @Test
    void negatedCompletion_isNotReadAsCompleted() {
        ReplyClassifier.Result r = classify("Sorry, the payment has not been completed yet.", 0);

        assertThat(r.classification()).isEqualTo(EmailClassification.PAYMENT_NOT_COMPLETED);
    }

    @Test
    void specificInvoiceProblem_winsOverGenericPending() {
        assertThat(classify("Payment is on hold because the GST number is incorrect on the invoice.", 0).issueCategory())
                .isEqualTo(CustomerIssueCategory.TAX_DETAILS);
        assertThat(classify("We cannot process the payment, the PO number is missing.", 0).issueCategory())
                .isEqualTo(CustomerIssueCategory.PO_MISSING);
        assertThat(classify("The invoice needs correction before we can pay.", 0).issueCategory())
                .isEqualTo(CustomerIssueCategory.INVOICE_CORRECTION);
    }

    @Test
    void contradictoryStatements_areUnclassified() {
        ReplyClassifier.Result r = classify("We have paid the first part, but the remaining payment is pending.", 0);

        assertThat(r.classification()).isEqualTo(EmailClassification.UNCLASSIFIED);
        assertThat(r.explanation()).startsWith("Contradictory");
    }

    @Test
    void receiptOrReferenceAlone_withoutAStatement_isUnclassified() {
        ReplyClassifier.Result r = classify("Attached. UTR: SBIN0009876543", 1);

        assertThat(r.classification()).isEqualTo(EmailClassification.UNCLASSIFIED);
        assertThat(r.explanation()).contains("Only supporting signals");
    }

    @Test
    void quotedInvoiceEmail_neverDrivesTheClassification() {
        ReplyClassifier.Result r = classify("""
                Thanks, noted.

                On Tue, 24 Nov 2026 at 10:00, AR Team <ar@example.com> wrote:
                > Payment has been processed? Please confirm once payment has been completed.
                > Invoice INV-20261124100000-ABC123
                """, 0);

        assertThat(r.classification()).isEqualTo(EmailClassification.UNCLASSIFIED);
        assertThat(r.clientText()).doesNotContain("Payment has been processed");
    }

    @Test
    void htmlOnlyReply_isClassifiedFromItsText_quotesExcluded() {
        ReplyClassifier.Result r = ReplyClassifier.classify(null,
                "<div>Amount transferred via RTGS.</div><blockquote>payment is pending</blockquote>", 0);

        assertThat(r.classification()).isEqualTo(EmailClassification.PAYMENT_COMPLETED);
    }
}
