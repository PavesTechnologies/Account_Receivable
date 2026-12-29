package com.AccountReceivableManagement.dto.dashboard.finance;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * One item on the "needs attention" list. These are live as of today, not as at
 * the end of the selected period, because they are a queue of work to do.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class FinanceAttentionItemDto {

    /** OVERDUE_RECEIVABLE or PENDING_APPROVAL. */
    private String kind;
    private UUID invoiceId;
    private UUID receivableId;
    private String invoiceNumber;
    private UUID clientId;
    private String clientName;
    private String projectName;
    private LocalDate dueDate;
    /** Outstanding balance for an overdue receivable; invoice total for one awaiting approval. */
    private BigDecimal amount;
    /** Days past due, or days spent waiting for approval. */
    private int ageDays;
}
