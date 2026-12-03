package com.AccountReceivableManagement.dto.invoice_generation;

import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Optional request body of {@code POST /api/v1/invoices/{invoiceId}/approve}: the Finance Manager's approval
 * comment, recorded on the APPROVED approval-history entry. The body may be omitted entirely (as before).
 * The length limit is enforced in {@code InvoiceServiceImpl.approveInvoice}.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class InvoiceApprovalRequestDto {

    @Size(max = 500)
    private String comment;
}
