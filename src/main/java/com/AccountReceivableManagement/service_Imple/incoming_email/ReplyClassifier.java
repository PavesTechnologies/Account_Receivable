package com.AccountReceivableManagement.service_Imple.incoming_email;

import com.AccountReceivableManagement.entity_enums.incoming_email.CustomerIssueCategory;
import com.AccountReceivableManagement.entity_enums.incoming_email.EmailClassification;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Explainable, rule-based classification of a client reply - no external AI service.
 * <ul>
 *   <li>Only the client's own text counts: quoted earlier messages (our invoice email) are removed first.</li>
 *   <li>PAYMENT_COMPLETED needs an explicit completion statement; a receipt or a transaction reference alone only
 *       supports it. PAYMENT_NOT_COMPLETED needs an explicit pending/blocked statement or an invoice problem.</li>
 *   <li>Both kinds of statement present (contradiction), or neither: UNCLASSIFIED, i.e. manual review.</li>
 *   <li>Negations break the phrases ("payment has not been completed" does not match "payment has been completed").</li>
 * </ul>
 * Reported payment details are extracted only when unambiguous; nothing is inferred or defaulted.
 */
public final class ReplyClassifier {

    private ReplyClassifier() {
    }

    private record Rule(String name, Pattern pattern, CustomerIssueCategory category) {
        static Rule of(String name, String regex) {
            return new Rule(name, Pattern.compile(regex, Pattern.CASE_INSENSITIVE), null);
        }

        static Rule of(String name, String regex, CustomerIssueCategory category) {
            return new Rule(name, Pattern.compile(regex, Pattern.CASE_INSENSITIVE), category);
        }
    }

    private static final List<Rule> COMPLETED = List.of(
            Rule.of("payment-completed-statement",
                    "\\bpayment\\s+(has\\s+been|was|is|got)\\s+(successfully\\s+)?"
                            + "(completed|made|processed|done|transferred|remitted|released|credited|cleared|sent)\\b"),
            Rule.of("we-have-paid",
                    "\\b(we|i)\\s*(have|'ve|had)\\s+(already\\s+)?(successfully\\s+)?"
                            + "(paid|transferred|remitted|settled|cleared|released"
                            + "|(made|completed|processed|released|initiated\\s+and\\s+completed)\\s+(the\\s+|this\\s+|our\\s+)?payment)\\b"),
            Rule.of("we-paid",
                    "\\b(we|i)\\s+(paid|transferred|remitted|settled)\\s+(the|this|your|an?|invoice|amount|inr|usd|rs)\\b"),
            Rule.of("amount-transferred",
                    "\\b(amount|funds|payment)\\s+(has\\s+been\\s+|was\\s+)?(transferred|remitted|credited|wired)\\b"),
            Rule.of("payment-successful", "\\bpayment\\s+(is\\s+)?successful(ly\\s+(made|completed|done))?\\b"),
            Rule.of("invoice-paid", "\\binvoice\\s+(has\\s+been|is|was)\\s+(fully\\s+)?(paid|settled|cleared)\\b"));

    private static final List<Rule> NOT_COMPLETED = List.of(
            Rule.of("payment-pending",
                    "\\bpayment\\s+(is\\s+|has\\s+been\\s+|was\\s+)?(still\\s+)?(pending|on\\s+hold|delayed|held|blocked|stuck)\\b",
                    CustomerIssueCategory.PAYMENT_PENDING),
            Rule.of("payment-not-done",
                    "\\bpayment\\s+(is|has|was|has\\s+been)?\\s*(not|n't)\\s+(yet\\s+)?(been\\s+)?"
                            + "(made|processed|done|completed|released|initiated|approved)\\b",
                    CustomerIssueCategory.PAYMENT_PENDING),
            Rule.of("unable-to-pay",
                    "\\b(unable|not\\s+able|cannot|can\\s*not|can't|could\\s+not|couldn't)\\s+(to\\s+)?"
                            + "(process|make|release|complete|clear|initiate)\\s+(the\\s+|this\\s+)?payment\\b",
                    CustomerIssueCategory.PAYMENT_PENDING),
            Rule.of("not-paid",
                    "\\b(not\\s+(yet\\s+)?(been\\s+)?paid|yet\\s+to\\s+(be\\s+)?(pay|paid|make\\s+the\\s+payment|release)"
                            + "|have\\s+not\\s+(yet\\s+)?(paid|made\\s+the\\s+payment)|haven't\\s+(yet\\s+)?(paid|made\\s+the\\s+payment))\\b",
                    CustomerIssueCategory.PAYMENT_PENDING),
            Rule.of("invoice-correction",
                    "\\binvoice\\s+(needs|requires|require|need)\\s+(a\\s+)?(correction|revision|changes?|to\\s+be\\s+(corrected|revised|reissued))\\b"
                            + "|\\b(incorrect|wrong|revised|corrected)\\s+invoice\\b|\\breissue\\s+the\\s+invoice\\b",
                    CustomerIssueCategory.INVOICE_CORRECTION),
            Rule.of("tax-details-wrong",
                    "\\b(gst|gstin|tax)\\s*(details|number|no\\.?|registration|rate|amount)?\\s+(is\\s+|are\\s+)?"
                            + "(incorrect|wrong|missing|invalid|not\\s+mentioned|mismatch(ed)?)\\b",
                    CustomerIssueCategory.TAX_DETAILS),
            Rule.of("po-missing",
                    "\\b(po|purchase\\s+order)\\s*(number|no\\.?|reference)?\\s+(is\\s+)?"
                            + "(missing|not\\s+mentioned|required|incorrect|wrong|not\\s+provided)\\b",
                    CustomerIssueCategory.PO_MISSING),
            Rule.of("clarification-needed",
                    "\\b(need|needs|require|requires|request|requesting)\\s+(some\\s+|more\\s+|additional\\s+|further\\s+)?"
                            + "(clarification|details|information|breakdown|supporting\\s+documents?)\\b",
                    CustomerIssueCategory.CLARIFICATION),
            Rule.of("dispute", "\\b(dispute|disputing|do\\s+not\\s+agree|don't\\s+agree)\\b", CustomerIssueCategory.OTHER));

    private static final Pattern TXN_REF = Pattern.compile(
            "\\b(utr|transaction\\s*(id|ref(erence)?|no\\.?|number)|txn\\s*(id|no\\.?|ref)|payment\\s+ref(erence)?(\\s+no\\.?)?)"
                    + "\\s*(is|:|#|-|=)?\\s*([A-Z0-9][A-Z0-9/-]{5,34})\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern BANK_REF = Pattern.compile(
            "\\bbank\\s+ref(erence)?(\\s+(no\\.?|number))?\\s*(is|:|#|-|=)?\\s*([A-Z0-9][A-Z0-9/-]{5,34})\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern AMOUNT = Pattern.compile(
            "(?:\\b(INR|USD|EUR|GBP|AED|SGD|Rs\\.?)|([₹$€£]))\\s*([0-9]{1,3}(?:,[0-9]{2,3})*(?:\\.[0-9]{1,2})?|[0-9]+(?:\\.[0-9]{1,2})?)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ISO_DATE = Pattern.compile("\\b(20[0-9]{2}-[01][0-9]-[0-3][0-9])\\b");
    private static final Pattern TEXT_DATE = Pattern.compile(
            "\\b([0-3]?[0-9](?:st|nd|rd|th)?\\s+(?:jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*,?\\s+20[0-9]{2})\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern METHOD = Pattern.compile(
            "\\b(NEFT|RTGS|IMPS|UPI|SWIFT|wire\\s+transfer|bank\\s+transfer|cheque|check|ACH|credit\\s+card|demand\\s+draft)\\b",
            Pattern.CASE_INSENSITIVE);

    /** Reported payment details - only values the client stated. */
    public record PaymentDetails(BigDecimal amount, String currency, LocalDate paymentDate,
                                 String transactionReference, String paymentMethod, String bankReference) {
    }

    public record Result(EmailClassification classification, CustomerIssueCategory issueCategory,
                         String explanation, String clientText, PaymentDetails paymentDetails) {
    }

    public static Result classify(String bodyText, String bodyHtml, int acceptedAttachmentCount) {
        String full = bodyText != null && !bodyText.isBlank() ? bodyText : htmlToText(bodyHtml);
        String clientText = stripQuoted(full == null ? "" : full);
        String normalized = clientText.replaceAll("\\s+", " ").trim();

        List<String> completedHits = hits(COMPLETED, normalized);
        List<Rule> notCompletedRules = matching(NOT_COMPLETED, normalized);
        List<String> notCompletedHits = notCompletedRules.stream().map(Rule::name).toList();

        PaymentDetails details = extractDetails(normalized);
        List<String> support = new ArrayList<>();
        if (acceptedAttachmentCount > 0) {
            support.add(acceptedAttachmentCount + " receipt attachment(s)");
        }
        if (details.transactionReference() != null) {
            support.add("transaction reference");
        }

        EmailClassification classification;
        String explanation;
        if (!completedHits.isEmpty() && !notCompletedHits.isEmpty()) {
            classification = EmailClassification.UNCLASSIFIED;
            explanation = "Contradictory statements: completed " + completedHits + " and not completed "
                    + notCompletedHits + ".";
        } else if (!completedHits.isEmpty()) {
            classification = EmailClassification.PAYMENT_COMPLETED;
            explanation = "Payment completion stated " + completedHits
                    + (support.isEmpty() ? "; no supporting evidence." : "; supported by " + String.join(", ", support) + ".");
        } else if (!notCompletedHits.isEmpty()) {
            classification = EmailClassification.PAYMENT_NOT_COMPLETED;
            explanation = "Payment not completed / invoice issue stated " + notCompletedHits + ".";
        } else {
            classification = EmailClassification.UNCLASSIFIED;
            explanation = support.isEmpty()
                    ? "No payment statement found."
                    : "Only supporting signals (" + String.join(", ", support) + ") without a payment statement.";
        }

        CustomerIssueCategory category = notCompletedRules.isEmpty() ? null : primaryCategory(notCompletedRules);
        return new Result(classification, category, truncate(explanation, 1000), truncate(clientText.trim(), 4000),
                classification == EmailClassification.PAYMENT_COMPLETED ? details : null);
    }

    /** The most specific stated problem wins over a generic "pending". */
    private static CustomerIssueCategory primaryCategory(List<Rule> rules) {
        for (CustomerIssueCategory preferred : List.of(CustomerIssueCategory.TAX_DETAILS, CustomerIssueCategory.PO_MISSING,
                CustomerIssueCategory.INVOICE_CORRECTION, CustomerIssueCategory.CLARIFICATION,
                CustomerIssueCategory.PAYMENT_PENDING)) {
            if (rules.stream().anyMatch(r -> r.category() == preferred)) {
                return preferred;
            }
        }
        return CustomerIssueCategory.OTHER;
    }

    static PaymentDetails extractDetails(String text) {
        BigDecimal amount = null;
        String currency = null;
        Set<String> amounts = new LinkedHashSet<>();
        Matcher a = AMOUNT.matcher(text);
        List<String[]> found = new ArrayList<>();
        while (a.find()) {
            String value = a.group(3).replace(",", "");
            if (amounts.add(value)) {
                found.add(new String[]{value, currencyOf(a.group(1) != null ? a.group(1) : a.group(2))});
            }
        }
        if (found.size() == 1) { // several different amounts: do not guess which one was paid
            amount = new BigDecimal(found.get(0)[0]);
            currency = found.get(0)[1];
        }

        String txn = single(TXN_REF, text, 8);
        String bank = single(BANK_REF, text, 5);
        String method = null;
        Matcher m = METHOD.matcher(text);
        Set<String> methods = new LinkedHashSet<>();
        while (m.find()) {
            methods.add(m.group(1).toUpperCase(Locale.ROOT).replaceAll("\\s+", " "));
        }
        if (methods.size() == 1) {
            method = methods.iterator().next();
        }
        return new PaymentDetails(amount, currency, singleDate(text), txn, method, bank);
    }

    private static String currencyOf(String token) {
        if (token == null) {
            return null;
        }
        String t = token.toUpperCase(Locale.ROOT).replace(".", "");
        return switch (t) {
            case "RS", "₹" -> "INR";
            case "$" -> "USD";
            case "€" -> "EUR";
            case "£" -> "GBP";
            default -> t;
        };
    }

    /** The value of {@code group} when exactly one distinct value is present. */
    private static String single(Pattern pattern, String text, int group) {
        Set<String> values = new LinkedHashSet<>();
        Matcher matcher = pattern.matcher(text);
        while (matcher.find()) {
            values.add(matcher.group(group).toUpperCase(Locale.ROOT));
        }
        return values.size() == 1 ? values.iterator().next() : null;
    }

    private static final DateTimeFormatter TEXT_DATE_FORMAT = new DateTimeFormatterBuilder()
            .parseCaseInsensitive().appendPattern("d MMM uuuu").toFormatter(Locale.ENGLISH);

    /** ISO (2026-11-20) or textual (20 Nov 2026) dates only - numeric dd/mm vs mm/dd is ambiguous and not guessed. */
    private static LocalDate singleDate(String text) {
        Set<LocalDate> dates = new LinkedHashSet<>();
        Matcher iso = ISO_DATE.matcher(text);
        while (iso.find()) {
            try {
                dates.add(LocalDate.parse(iso.group(1)));
            } catch (DateTimeParseException ignored) {
                // not a real date
            }
        }
        Matcher textual = TEXT_DATE.matcher(text);
        while (textual.find()) {
            String cleaned = textual.group(1).replaceAll("(?i)(\\d)(st|nd|rd|th)", "$1").replace(",", "")
                    .replaceAll("(?i)\\b(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*", "$1")
                    .replaceAll("\\s+", " ");
            try {
                dates.add(LocalDate.parse(cleaned, TEXT_DATE_FORMAT));
            } catch (DateTimeParseException ignored) {
                // not a real date
            }
        }
        return dates.size() == 1 ? dates.iterator().next() : null;
    }

    private static List<String> hits(List<Rule> rules, String text) {
        return matching(rules, text).stream().map(Rule::name).toList();
    }

    private static List<Rule> matching(List<Rule> rules, String text) {
        return rules.stream().filter(r -> r.pattern().matcher(text).find()).toList();
    }

    private static final Pattern QUOTE_HEADER = Pattern.compile(
            "^(on\\s.+wrote:|-{2,}\\s*original message\\s*-{2,}|from:\\s.+|sent:\\s.+|_{5,}|-{5,}\\s*forwarded message.*)$",
            Pattern.CASE_INSENSITIVE);

    /** The client's own text: everything before the first quote header, without "&gt;"-quoted lines. */
    public static String stripQuoted(String text) {
        StringBuilder own = new StringBuilder();
        String[] lines = text.split("\\r?\\n");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            // "On <date>, <name> wrote:" is sometimes wrapped onto two lines
            String twoLines = i + 1 < lines.length ? line + " " + lines[i + 1].trim() : line;
            if (QUOTE_HEADER.matcher(line).matches()
                    || (line.toLowerCase(Locale.ROOT).startsWith("on ") && QUOTE_HEADER.matcher(twoLines).matches())) {
                break;
            }
            if (line.startsWith(">")) {
                continue;
            }
            own.append(lines[i]).append('\n');
        }
        return own.toString();
    }

    /** Minimal HTML-to-text for classification of HTML-only replies. */
    public static String htmlToText(String html) {
        if (html == null || html.isBlank()) {
            return null;
        }
        String text = html
                .replaceAll("(?is)<(script|style)[^>]*>.*?</\\1>", " ")
                .replaceAll("(?is)<blockquote[^>]*>.*?</blockquote>", "\n") // quoted earlier messages
                .replaceAll("(?i)<br\\s*/?>|</p>|</div>|</tr>|</li>", "\n")
                .replaceAll("(?s)<[^>]+>", " ")
                .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'").replace("&#8377;", "₹");
        return text.replaceAll("[ \\t]+", " ");
    }

    private static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
