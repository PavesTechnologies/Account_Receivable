package com.AccountReceivableManagement.service_Imple.collections;

import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Plain-text reminder templates with {@code {{placeholder}}} fields, filled from persisted AR records only (customer,
 * invoice, Payment Tracking's outstanding balance). Unknown placeholders are refused when a template is saved, so a
 * customer never receives an unfilled field.
 */
final class ReminderTemplates {

    static final List<String> PLACEHOLDERS = List.of("customerName", "invoiceNumber", "invoiceDate", "dueDate",
            "currency", "invoiceAmount", "paidAmount", "outstandingAmount", "daysOverdue", "daysUntilDue",
            "tdsClaimUnderReview");

    private static final Pattern FIELD = Pattern.compile("\\{\\{\\s*([A-Za-z]+)\\s*}}");

    static final String UPCOMING_SUBJECT = "Payment reminder: invoice {{invoiceNumber}} is due on {{dueDate}}";
    static final String UPCOMING_BODY = """
            Dear {{customerName}},

            This is a friendly reminder that invoice {{invoiceNumber}} dated {{invoiceDate}} is due on {{dueDate}}.
            Outstanding amount: {{currency}} {{outstandingAmount}}.

            If the payment has already been made, please share the transaction reference so that we can match it.

            Regards,
            Finance Team""";
    static final String DUE_SUBJECT = "Payment due today: invoice {{invoiceNumber}}";
    static final String DUE_BODY = """
            Dear {{customerName}},

            Invoice {{invoiceNumber}} dated {{invoiceDate}} is due today ({{dueDate}}).
            Outstanding amount: {{currency}} {{outstandingAmount}}.

            If the payment has already been made, please share the transaction reference so that we can match it.

            Regards,
            Finance Team""";
    static final String OVERDUE_SUBJECT = "Overdue payment reminder: invoice {{invoiceNumber}} ({{daysOverdue}} days overdue)";
    static final String OVERDUE_BODY = """
            Dear {{customerName}},

            Our records show that invoice {{invoiceNumber}} dated {{invoiceDate}} was due on {{dueDate}} and is now \
            {{daysOverdue}} days overdue.
            Outstanding amount: {{currency}} {{outstandingAmount}} (invoice total {{currency}} {{invoiceAmount}}, \
            received {{currency}} {{paidAmount}}).

            Kindly arrange the payment at the earliest. If it has already been made, please share the transaction \
            reference so that we can match it.

            Regards,
            Finance Team""";

    private ReminderTemplates() {
    }

    /** Refuses unknown placeholders and control characters in a subject. */
    static void validate(String subject, String body, String what) {
        if (subject.chars().anyMatch(Character::isISOControl)) {
            throw new GlobalExceptionHandler.ValidationException(what + " subject must be a single line of text.");
        }
        Set<String> unknown = new LinkedHashSet<>();
        for (String text : new String[]{subject, body}) {
            Matcher m = FIELD.matcher(text);
            while (m.find()) {
                if (!PLACEHOLDERS.contains(m.group(1))) {
                    unknown.add(m.group(1));
                }
            }
        }
        if (!unknown.isEmpty()) {
            throw new GlobalExceptionHandler.ValidationException(what + " uses unknown placeholder(s) " + unknown
                    + ". Allowed: " + PLACEHOLDERS + ".");
        }
    }

    static String render(String template, Map<String, String> values) {
        Matcher m = FIELD.matcher(template);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String value = values.get(m.group(1));
            m.appendReplacement(out, Matcher.quoteReplacement(value != null ? value : ""));
        }
        m.appendTail(out);
        return out.toString();
    }
}
