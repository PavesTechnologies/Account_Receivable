package com.AccountReceivableManagement.dto.receivable;

import com.AccountReceivableManagement.entity_enums.receivable.ReceivableAdjustmentStatus;
import com.AccountReceivableManagement.entity_enums.receivable.ReceivableAdjustmentType;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/** Request/response contracts of credit notes, debit notes and write-offs. */
public final class ReceivableAdjustmentDtos {

    private ReceivableAdjustmentDtos() {
    }

    /**
     * {@code amount}: the taxable value of a credit / debit note (GST is added at the original invoice's rates), or
     * the amount written off. {@code documentDate} defaults to today and cannot be in the future.
     */
    public record AdjustmentRequest(
            @NotNull ReceivableAdjustmentType adjustmentType,
            @NotNull UUID invoiceId,
            @NotNull @DecimalMin("0.01") BigDecimal amount,
            @NotBlank @Size(max = 1000) String reason,
            LocalDate documentDate,
            @Size(max = 100) String idempotencyKey) {
    }

    public record ReasonRequest(@NotBlank @Size(max = 1000) String reason) {
    }

    public record CommentRequest(@Size(max = 1000) String comment) {
    }

    public record AdjustmentView(UUID adjustmentId, String adjustmentNumber, ReceivableAdjustmentType adjustmentType,
                                 UUID invoiceId, String invoiceNumber, UUID clientId, String clientName,
                                 String currencyCode, LocalDate documentDate, String reason, BigDecimal taxableAmount,
                                 BigDecimal cgstAmount, BigDecimal sgstAmount, BigDecimal igstAmount,
                                 BigDecimal cessAmount, BigDecimal totalGst, BigDecimal totalAmount, String gstBasis,
                                 ReceivableAdjustmentStatus status, String createdBy, LocalDateTime createdAt,
                                 String approvedBy, LocalDateTime approvedAt, String approvalComment,
                                 String rejectedBy, LocalDateTime rejectedAt, String rejectionReason,
                                 String cancelledBy, LocalDateTime cancelledAt, String cancellationReason,
                                 BigDecimal invoiceOutstandingAfter) {
    }
}
