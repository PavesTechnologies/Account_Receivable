package com.AccountReceivableManagement.service_Imple.incoming_email;

import com.AccountReceivableManagement.dto.incoming_email.IncomingEmailDtos;
import com.AccountReceivableManagement.entity.incoming_email.PaymentConfirmation;
import com.AccountReceivableManagement.entity_enums.incoming_email.PaymentConfirmationStatus;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.repo.incoming_email.IncomingEmailRepository;
import com.AccountReceivableManagement.repo.incoming_email.PaymentConfirmationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * Read access to client payment confirmations awaiting Finance verification. Deliberately read-only: verifying,
 * posting or allocating a payment belongs to the Payment Tracking phase, and nothing here changes an invoice, a
 * receivable or a balance.
 */
@Service
@RequiredArgsConstructor
public class PaymentConfirmationQueryService {

    private final PaymentConfirmationRepository repository;
    private final IncomingEmailRepository incomingEmailRepository;
    private final IncomingEmailViews views;

    @Transactional(readOnly = true)
    public List<IncomingEmailDtos.PaymentConfirmationSummary> list(PaymentConfirmationStatus status, UUID invoiceId,
                                                                   int limit) {
        return repository.search(status, invoiceId, PageRequest.of(0, Math.max(1, Math.min(limit, 200))))
                .stream().map(IncomingEmailViews::confirmation).toList();
    }

    @Transactional(readOnly = true)
    public IncomingEmailDtos.PaymentConfirmationDetail detail(UUID id) {
        PaymentConfirmation p = repository.findById(id)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Payment confirmation not found."));
        return new IncomingEmailDtos.PaymentConfirmationDetail(IncomingEmailViews.confirmation(p), p.getPaymentMethod(),
                p.getBankReference(), p.getClientRemarks(), views.invoiceRef(p.getInvoiceId()),
                incomingEmailRepository.findById(p.getIncomingEmailId()).map(views::summary).orElse(null),
                views.attachments(p.getIncomingEmailId(), true),
                com.AccountReceivableManagement.service_Imple.payment.PaymentService.missingInformation(p),
                p.getPaymentId(), p.getVerifiedBy(), p.getVerifiedAt(), p.getVerificationRemarks(),
                p.getRejectedBy(), p.getRejectedAt(), p.getRejectionReason());
    }
}
