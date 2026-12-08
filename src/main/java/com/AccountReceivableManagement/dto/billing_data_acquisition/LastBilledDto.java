package com.AccountReceivableManagement.dto.billing_data_acquisition;

import java.util.UUID;

/**
 * The most recent billing period of a configuration that produced an invoice.
 *
 * <p>History, kept separate from the current period's {@code status} on purpose:
 * the console has two questions to answer - "what do I do now?" and "what
 * happened last time?" - and overloading one status field to mean both is what
 * made every row read READY forever.
 *
 * <p>{@code invoiceStatus} is the invoice's own
 * {@link com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceStatus},
 * read live rather than copied onto the acquisition record, so it cannot drift
 * from the invoice it describes.
 */
public record LastBilledDto(
        AcquisitionPeriodDto period,
        UUID invoiceId,
        String invoiceNumber,
        String invoiceStatus) {
}
