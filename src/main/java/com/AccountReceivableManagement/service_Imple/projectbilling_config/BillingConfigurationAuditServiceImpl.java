package com.AccountReceivableManagement.service_Imple.projectbilling_config;

import com.AccountReceivableManagement.dto.centralizeddto.PagedResponse;
import com.AccountReceivableManagement.dto.projectbilling_config.BillingConfigurationAuditResponseDto;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingConfigurationAudit;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingAuditAction;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingConfigurationAuditRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingConfigurationRepository;
import com.AccountReceivableManagement.security.Actor;
import com.AccountReceivableManagement.security.FinancialActionAuthorizer;
import com.AccountReceivableManagement.service_interface.projectbilling_config.BillingConfigurationAuditService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class BillingConfigurationAuditServiceImpl implements BillingConfigurationAuditService {

    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ISO_LOCAL_DATE;
    private static final int VALUE_MAX_LENGTH = 1000;
    private static final int REMARKS_MAX_LENGTH = 500;
    private static final int PERFORMED_BY_MAX_LENGTH = 150;

    /** Page size bounds for the audit-trail endpoint: a trail grows without limit, so an unbounded read is refused. */
    private static final int MAX_PAGE_SIZE = 200;
    private static final int DEFAULT_PAGE_SIZE = 50;

    /**
     * Newest first. The second key breaks the tie between the rows of one action, which all carry that action's
     * single timestamp: without it a row could repeat on one page and be missing from the next.
     */
    private static final Sort TRAIL_ORDER =
            Sort.by(Sort.Order.desc("performedAt"), Sort.Order.asc("auditId"));

    private final BillingConfigurationAuditRepository auditRepository;
    private final BillingConfigurationRepository billingConfigurationRepository;
    private final FinancialActionAuthorizer financialActionAuthorizer;

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void recordAction(UUID billingConfigurationId,
                             String entityType,
                             UUID entityId,
                             BillingAuditAction action,
                             String remarks) {

        auditRepository.save(row(billingConfigurationId, entityType, entityId, action,
                null, null, null, remarks, currentActor(), LocalDateTime.now()));
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public int recordFieldChanges(UUID billingConfigurationId,
                                  String entityType,
                                  UUID entityId,
                                  BillingAuditAction action,
                                  String remarks,
                                  List<FieldChange> changes) {

        if (changes == null || changes.isEmpty()) {
            return 0;
        }

        Actor actor = currentActor();
        LocalDateTime now = LocalDateTime.now();

        List<BillingConfigurationAudit> rows = new ArrayList<>();
        for (FieldChange change : changes) {
            if (isSemanticallyEqual(change.oldValue(), change.newValue())) {
                continue;
            }
            rows.add(row(billingConfigurationId, entityType, entityId, action,
                    change.fieldName(), format(change.oldValue()), format(change.newValue()),
                    remarks, actor, now));
        }

        if (rows.isEmpty()) {
            return 0;
        }
        auditRepository.saveAll(rows);
        return rows.size();
    }

    @Override
    @Transactional(readOnly = true)
    public PagedResponse<BillingConfigurationAuditResponseDto> getAuditTrail(UUID billingConfigurationId,
                                                                            String entityType,
                                                                            UUID entityId,
                                                                            int page,
                                                                            int size) {

        if (!billingConfigurationRepository.existsById(billingConfigurationId)) {
            throw new GlobalExceptionHandler.ResourceNotFoundException("Billing Configuration not found.");
        }

        Pageable pageable = PageRequest.of(
                Math.max(page, 0),
                size <= 0 ? DEFAULT_PAGE_SIZE : Math.min(size, MAX_PAGE_SIZE),
                TRAIL_ORDER);

        String type = entityType == null || entityType.isBlank() ? null : entityType.trim().toUpperCase();

        Page<BillingConfigurationAudit> rows;
        if (type != null && entityId != null) {
            rows = auditRepository.findByBillingConfigurationIdAndEntityTypeAndEntityId(
                    billingConfigurationId, type, entityId, pageable);
        } else if (type != null) {
            rows = auditRepository.findByBillingConfigurationIdAndEntityType(
                    billingConfigurationId, type, pageable);
        } else if (entityId != null) {
            rows = auditRepository.findByBillingConfigurationIdAndEntityId(
                    billingConfigurationId, entityId, pageable);
        } else {
            rows = auditRepository.findByBillingConfigurationId(billingConfigurationId, pageable);
        }

        return PagedResponse.of(rows, rows.getContent().stream().map(this::mapToResponse).toList());
    }

    private BillingConfigurationAuditResponseDto mapToResponse(BillingConfigurationAudit audit) {
        return BillingConfigurationAuditResponseDto.builder()
                .auditId(audit.getAuditId())
                .entityType(audit.getEntityType())
                .entityId(audit.getEntityId())
                .action(audit.getAction())
                .fieldName(audit.getFieldName())
                .oldValue(audit.getOldValue())
                .newValue(audit.getNewValue())
                .remarks(audit.getRemarks())
                .performedBy(audit.getPerformedBy())
                .performedByUserId(audit.getPerformedByUserId())
                .performedAt(audit.getPerformedAt())
                .build();
    }

    private BillingConfigurationAudit row(UUID billingConfigurationId,
                                          String entityType,
                                          UUID entityId,
                                          BillingAuditAction action,
                                          String fieldName,
                                          String oldValue,
                                          String newValue,
                                          String remarks,
                                          Actor actor,
                                          LocalDateTime performedAt) {

        return BillingConfigurationAudit.builder()
                .billingConfigurationId(billingConfigurationId)
                .entityType(entityType)
                .entityId(entityId)
                .action(action)
                .fieldName(fieldName)
                .oldValue(truncate(oldValue, VALUE_MAX_LENGTH))
                .newValue(truncate(newValue, VALUE_MAX_LENGTH))
                .remarks(truncate(remarks, REMARKS_MAX_LENGTH))
                .performedBy(truncate(actor.label(), PERFORMED_BY_MAX_LENGTH))
                .performedByUserId(actor.userId())
                .performedAt(performedAt)
                .build();
    }

    /**
     * Auditing must never be the reason a legitimate edit fails, so an unresolvable identity is recorded as
     * {@code SYSTEM} rather than thrown (the authorizer already refused the request if the user lacked rights).
     */
    private Actor currentActor() {
        try {
            Actor actor = financialActionAuthorizer.currentActor();
            return actor != null ? actor : Actor.SYSTEM;
        } catch (RuntimeException noAuthenticatedUser) {
            log.debug("[BillingAudit] no authenticated actor; attributing to SYSTEM", noAuthenticatedUser);
            return Actor.SYSTEM;
        }
    }

    /** {@code 5000.00} equals {@code 5000}; null, empty and blank strings are all "no value". */
    private boolean isSemanticallyEqual(Object oldValue, Object newValue) {
        if (oldValue == null && newValue == null) {
            return true;
        }
        if (oldValue instanceof String || newValue instanceof String) {
            return normalize(oldValue).equals(normalize(newValue));
        }
        if (oldValue == null || newValue == null) {
            return false;
        }
        if (oldValue instanceof BigDecimal a && newValue instanceof BigDecimal b) {
            return a.compareTo(b) == 0;
        }
        return oldValue.equals(newValue);
    }

    private String normalize(Object value) {
        if (value == null) {
            return "";
        }
        return value.toString().trim();
    }

    private String format(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LocalDate date) {
            return date.format(DATE_FORMATTER);
        }
        if (value instanceof BigDecimal decimal) {
            return decimal.toPlainString();
        }
        if (value instanceof Enum<?> constant) {
            return constant.name();
        }
        return value.toString();
    }

    private String truncate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }
}
