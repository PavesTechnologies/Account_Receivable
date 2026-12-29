package com.AccountReceivableManagement.repo.projectbilling_config;

import com.AccountReceivableManagement.dto.projectbilling_config.BillingConfigurationOverviewFilter;
import com.AccountReceivableManagement.dto.projectbilling_config.BillingConfigurationOverviewStatsDto;
import com.AccountReceivableManagement.dto.projectbilling_config.BillingConfigurationSummaryDto;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.ApprovalStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingConfigurationStatus;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.TypedQuery;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Read-only queries behind the Project Billing Setup overview.
 *
 * Kept out of {@link BillingConfigurationRepository} because the listing needs a
 * query whose WHERE clause changes with the filters the caller sent. Building the
 * JPQL here - adding a predicate only when its filter is present - avoids the
 * {@code (:param IS NULL OR ...)} pattern, which forces Hibernate to guess a
 * parameter's type when it is null and is a recurring source of type-inference
 * failures for enum and UUID parameters.
 *
 * Both the page and the stats are projections (constructor expressions and
 * aggregates), so nothing is loaded into the persistence context and no lazy
 * association is ever initialised - that is the whole point of this class: the
 * full {@code BillingConfigurationResponseDto} costs several extra queries per
 * row for rate cards, milestones and change tracking that the table never shows.
 */
@Repository
public class BillingConfigurationOverviewQueryRepository {

    @PersistenceContext
    private EntityManager entityManager;

    /**
     * Frontend column key -&gt; the JPQL expression to order by. A key outside this
     * map is ignored and the default order applies, so no caller-supplied string
     * ever reaches the query.
     */
    private static final Map<String, String> SORT_EXPRESSIONS = Map.of(
            "clientProject", "p.projectName",
            "billing", "bt.billingTypeName",
            "approvalStatus", "c.approvalStatus",
            "configurationStatus", "c.billingStatus",
            "lastUpdated", "COALESCE(c.updatedAt, c.createdAt)"
    );

    private static final String DEFAULT_SORT_EXPRESSION = "COALESCE(c.updatedAt, c.createdAt)";

    private static final String SELECT_CLAUSE =
            "SELECT new com.AccountReceivableManagement.dto.projectbilling_config.BillingConfigurationSummaryDto("
                    + "c.billingConfigurationId, "
                    + "cl.clientId, "
                    + "cl.clientName, "
                    + "p.pmsProjectId, "
                    + "p.projectName, "
                    + "p.projectCode, "
                    + "bt.billingTypeId, "
                    + "bt.billingTypeName, "
                    + "bf.billingFrequencyName, "
                    + "c.approvalStatus, "
                    + "c.billingStatus, "
                    + "c.expenseBillingEligible, "
                    + "c.billingContext, "
                    + "c.productName, "
                    + "c.createdAt, "
                    + "c.updatedAt) ";

    /**
     * Every join is a LEFT join: a configuration with no project (product /
     * service billing) or no billing frequency must still appear in the list.
     */
    private static final String FROM_CLAUSE =
            "FROM BillingConfiguration c "
                    + "LEFT JOIN c.client cl "
                    + "LEFT JOIN c.project p "
                    + "LEFT JOIN c.billingType bt "
                    + "LEFT JOIN c.billingFrequency bf ";

    /**
     * One page of overview rows matching {@code filter}, plus the total number of
     * matches so the caller can report the page count.
     */
    public Page<BillingConfigurationSummaryDto> findOverviewPage(
            BillingConfigurationOverviewFilter filter,
            Pageable pageable) {

        List<String> predicates = new ArrayList<>();
        Map<String, Object> parameters = new LinkedHashMap<>();
        buildPredicates(filter, predicates, parameters);

        String where = predicates.isEmpty()
                ? ""
                : "WHERE " + String.join(" AND ", predicates) + " ";

        TypedQuery<Long> countQuery = entityManager.createQuery(
                "SELECT COUNT(c) " + FROM_CLAUSE + where, Long.class);
        parameters.forEach(countQuery::setParameter);
        long total = countQuery.getSingleResult();

        if (total == 0) {
            return new PageImpl<>(List.of(), pageable, 0);
        }

        TypedQuery<BillingConfigurationSummaryDto> query = entityManager.createQuery(
                SELECT_CLAUSE + FROM_CLAUSE + where + orderBy(filter),
                BillingConfigurationSummaryDto.class);
        parameters.forEach(query::setParameter);
        query.setFirstResult((int) pageable.getOffset());
        query.setMaxResults(pageable.getPageSize());

        return new PageImpl<>(query.getResultList(), pageable, total);
    }

    private void buildPredicates(
            BillingConfigurationOverviewFilter filter,
            List<String> predicates,
            Map<String, Object> parameters) {

        if (filter.getApprovalStatus() != null) {
            predicates.add("c.approvalStatus = :approvalStatus");
            parameters.put("approvalStatus", filter.getApprovalStatus());
        }
        if (filter.getBillingStatus() != null) {
            predicates.add("c.billingStatus = :billingStatus");
            parameters.put("billingStatus", filter.getBillingStatus());
        }
        if (filter.getClientId() != null) {
            predicates.add("cl.clientId = :clientId");
            parameters.put("clientId", filter.getClientId());
        }
        if (filter.getBillingTypeId() != null) {
            predicates.add("bt.billingTypeId = :billingTypeId");
            parameters.put("billingTypeId", filter.getBillingTypeId());
        }
        if (filter.hasSearch()) {
            predicates.add("("
                    + "LOWER(p.projectName) LIKE :search "
                    + "OR LOWER(p.projectCode) LIKE :search "
                    + "OR LOWER(cl.clientName) LIKE :search "
                    + "OR LOWER(c.productName) LIKE :search)");
            // The caller's text is only ever bound as a parameter value, never
            // concatenated into the query, so the wildcards are the only syntax
            // it can contribute.
            parameters.put("search", "%" + filter.getSearch().trim().toLowerCase() + "%");
        }
    }

    /**
     * The ORDER BY, with empty values always last whichever direction is asked
     * for - MySQL and H2 disagree on where NULLs land, and the table must not
     * reorder itself when it moves between them. {@code billingConfigurationId}
     * breaks ties: without a deterministic total order, rows duplicate or vanish
     * across page boundaries.
     */
    private String orderBy(BillingConfigurationOverviewFilter filter) {
        // Map.of rejects a null key with an NPE rather than returning null, and
        // sortKey is null on every unsorted request.
        String expression = filter.getSortKey() == null
                ? null
                : SORT_EXPRESSIONS.get(filter.getSortKey());
        String direction;

        if (expression == null) {
            // Default: most recently touched first.
            expression = DEFAULT_SORT_EXPRESSION;
            direction = "DESC";
        } else {
            direction = filter.isAscending() ? "ASC" : "DESC";
        }

        return "ORDER BY CASE WHEN " + expression + " IS NULL THEN 1 ELSE 0 END ASC, "
                + expression + " " + direction + ", c.billingConfigurationId ASC";
    }

    /**
     * The overview's KPI counts and filter options, across every configuration.
     * Five grouped queries rather than one row-per-configuration scan.
     */
    public BillingConfigurationOverviewStatsDto getOverviewStats() {

        Map<ApprovalStatus, Long> approvalCounts = countByApprovalStatus();
        Map<BillingConfigurationStatus, Long> billingStatusCounts = countByBillingStatus();

        long total = approvalCounts.values().stream().mapToLong(Long::longValue).sum();

        List<BillingConfigurationOverviewStatsDto.BillingTypeCount> billingTypes =
                entityManager.createQuery(
                                "SELECT bt.billingTypeId, bt.billingTypeName, COUNT(c) "
                                        + "FROM BillingConfiguration c LEFT JOIN c.billingType bt "
                                        + "GROUP BY bt.billingTypeId, bt.billingTypeName "
                                        + "ORDER BY COUNT(c) DESC, bt.billingTypeName ASC",
                                Object[].class)
                        .getResultList()
                        .stream()
                        .map(row -> BillingConfigurationOverviewStatsDto.BillingTypeCount.builder()
                                .billingTypeId((UUID) row[0])
                                .billingTypeName((String) row[1])
                                .count((Long) row[2])
                                .build())
                        .toList();

        List<BillingConfigurationOverviewStatsDto.ClientOption> clientOptions =
                entityManager.createQuery(
                                "SELECT DISTINCT cl.clientId, cl.clientName "
                                        + "FROM BillingConfiguration c JOIN c.client cl "
                                        + "ORDER BY cl.clientName ASC",
                                Object[].class)
                        .getResultList()
                        .stream()
                        .map(row -> BillingConfigurationOverviewStatsDto.ClientOption.builder()
                                .clientId((UUID) row[0])
                                .clientName((String) row[1])
                                .build())
                        .toList();

        long projectBased = entityManager.createQuery(
                        "SELECT COUNT(c) FROM BillingConfiguration c WHERE c.project IS NOT NULL",
                        Long.class)
                .getSingleResult();

        long expenseBillingEligible = entityManager.createQuery(
                        "SELECT COUNT(c) FROM BillingConfiguration c "
                                + "WHERE c.expenseBillingEligible = TRUE",
                        Long.class)
                .getSingleResult();

        return BillingConfigurationOverviewStatsDto.builder()
                .total(total)
                .draft(approvalCounts.getOrDefault(ApprovalStatus.DRAFT, 0L))
                .pendingApproval(approvalCounts.getOrDefault(ApprovalStatus.PENDING_APPROVAL, 0L))
                .approved(approvalCounts.getOrDefault(ApprovalStatus.APPROVED, 0L))
                .rejected(approvalCounts.getOrDefault(ApprovalStatus.REJECTED, 0L))
                .active(billingStatusCounts.getOrDefault(BillingConfigurationStatus.ACTIVE, 0L))
                .inactive(billingStatusCounts.getOrDefault(BillingConfigurationStatus.INACTIVE, 0L))
                .expired(billingStatusCounts.getOrDefault(BillingConfigurationStatus.EXPIRED, 0L))
                .projectBased(projectBased)
                .standalone(total - projectBased)
                .expenseBillingEligible(expenseBillingEligible)
                .clients(clientOptions.size())
                .billingTypes(billingTypes)
                .clientOptions(clientOptions)
                .build();
    }

    private Map<ApprovalStatus, Long> countByApprovalStatus() {
        Map<ApprovalStatus, Long> counts = new EnumMap<>(ApprovalStatus.class);
        entityManager.createQuery(
                        "SELECT c.approvalStatus, COUNT(c) FROM BillingConfiguration c "
                                + "GROUP BY c.approvalStatus",
                        Object[].class)
                .getResultList()
                .forEach(row -> counts.put((ApprovalStatus) row[0], (Long) row[1]));
        return counts;
    }

    private Map<BillingConfigurationStatus, Long> countByBillingStatus() {
        Map<BillingConfigurationStatus, Long> counts =
                new EnumMap<>(BillingConfigurationStatus.class);
        entityManager.createQuery(
                        "SELECT c.billingStatus, COUNT(c) FROM BillingConfiguration c "
                                + "GROUP BY c.billingStatus",
                        Object[].class)
                .getResultList()
                .forEach(row -> counts.put((BillingConfigurationStatus) row[0], (Long) row[1]));
        return counts;
    }
}
