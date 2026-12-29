package com.AccountReceivableManagement.repo.projectbilling_config;

import com.AccountReceivableManagement.dto.projectbilling_config.BillingConfigurationOverviewFilter;
import com.AccountReceivableManagement.dto.projectbilling_config.BillingConfigurationOverviewStatsDto;
import com.AccountReceivableManagement.dto.projectbilling_config.BillingConfigurationSummaryDto;
import com.AccountReceivableManagement.entity.client_entity.Client;
import com.AccountReceivableManagement.entity.project_entity.ProjectMasterReference;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingConfiguration;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingFrequencyMaster;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingTypeMaster;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.ApprovalStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingConfigurationStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The paginated Project Billing Setup overview query against a real (in-memory
 * H2, MySQL mode) database: that the JPQL parses at all, that each filter
 * narrows both the rows and the total, that the ORDER BY puts empty values last
 * whichever direction is asked for, and that the stats count every
 * configuration rather than the page on screen.
 *
 * None of this can be covered with mocks - the query is assembled as a string at
 * call time and only the database can say whether it is valid.
 */
@DataJpaTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:billing_config_overview;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@Import(BillingConfigurationOverviewQueryRepository.class)
class BillingConfigurationOverviewQueryRepositoryTest {

    @Autowired private BillingConfigurationOverviewQueryRepository repository;
    @Autowired private TestEntityManager em;

    private BillingTypeMaster timesheetBased;
    private BillingTypeMaster fixedPrice;
    private BillingFrequencyMaster monthly;
    private Client acme;
    private Client globex;
    private long nextProjectId = 1L;

    @BeforeEach
    void setUp() {
        timesheetBased = em.persist(BillingTypeMaster.builder()
                .billingTypeName("Timesheet Based").isActive(true).createdAt(LocalDateTime.now()).build());
        fixedPrice = em.persist(BillingTypeMaster.builder()
                .billingTypeName("Fixed Price").isActive(true).createdAt(LocalDateTime.now()).build());
        monthly = em.persist(BillingFrequencyMaster.builder()
                .billingFrequencyName("Monthly")
                .durationValue(1)
                .durationUnit(com.AccountReceivableManagement.entity_enums.projectbilling_config
                        .RenewalDurationUnit.MONTHS)
                .isActive(true).build());
        acme = em.persist(Client.builder().clientId(UUID.randomUUID()).clientName("Acme Corp").build());
        globex = em.persist(Client.builder().clientId(UUID.randomUUID()).clientName("Globex").build());
    }

    private BillingConfiguration configuration(String projectName, Client client, BillingTypeMaster type,
                                               ApprovalStatus approvalStatus,
                                               BillingConfigurationStatus billingStatus,
                                               LocalDateTime updatedAt) {
        ProjectMasterReference project = em.persist(ProjectMasterReference.builder()
                .pmsProjectId(nextProjectId++)
                .projectName(projectName)
                .projectCode(projectName.replace(" ", "-").toUpperCase())
                .build());
        BillingConfiguration configuration = em.persist(BillingConfiguration.builder()
                .project(project)
                .client(client)
                .billingType(type)
                .billingFrequency(monthly)
                .approvalStatus(approvalStatus)
                .billingStatus(billingStatus)
                .expenseBillingEligible(false)
                .createdAt(LocalDateTime.of(2026, 1, 1, 0, 0))
                .updatedAt(updatedAt)
                .build());
        em.flush();
        return configuration;
    }

    /** An APPROVED + ACTIVE configuration for Acme, timesheet based. */
    private BillingConfiguration configuration(String projectName, LocalDateTime updatedAt) {
        return configuration(projectName, acme, timesheetBased,
                ApprovalStatus.APPROVED, BillingConfigurationStatus.ACTIVE, updatedAt);
    }

    private static BillingConfigurationOverviewFilter.BillingConfigurationOverviewFilterBuilder filter() {
        return BillingConfigurationOverviewFilter.builder();
    }

    private List<String> projectNames(Page<BillingConfigurationSummaryDto> page) {
        return page.getContent().stream().map(BillingConfigurationSummaryDto::getProjectName).toList();
    }

    @Test
    void unfilteredPageReturnsMostRecentlyUpdatedFirst_withNeverUpdatedRowsFallingBackToCreatedAt() {
        configuration("Stale", LocalDateTime.of(2026, 2, 1, 9, 0));
        configuration("Freshest", LocalDateTime.of(2026, 6, 1, 9, 0));
        // No updatedAt: COALESCE falls back to createdAt (2026-01-01), so it sorts last.
        configuration("Never Updated", null);

        assertThat(projectNames(repository.findOverviewPage(filter().build(), PageRequest.of(0, 10))))
                .containsExactly("Freshest", "Stale", "Never Updated");
    }

    @Test
    void theRowProjectionCarriesEveryFieldTheOverviewTableRenders() {
        configuration("Apollo", acme, fixedPrice,
                ApprovalStatus.PENDING_APPROVAL, BillingConfigurationStatus.INACTIVE,
                LocalDateTime.of(2026, 3, 4, 10, 0));

        BillingConfigurationSummaryDto row =
                repository.findOverviewPage(filter().build(), PageRequest.of(0, 10)).getContent().get(0);

        assertThat(row.getBillingConfigurationId()).isNotNull();
        assertThat(row.getClientId()).isEqualTo(acme.getClientId());
        assertThat(row.getClientName()).isEqualTo("Acme Corp");
        assertThat(row.getProjectName()).isEqualTo("Apollo");
        assertThat(row.getProjectCode()).isEqualTo("APOLLO");
        assertThat(row.getBillingTypeId()).isEqualTo(fixedPrice.getBillingTypeId());
        assertThat(row.getBillingTypeName()).isEqualTo("Fixed Price");
        assertThat(row.getBillingFrequencyName()).isEqualTo("Monthly");
        assertThat(row.getApprovalStatus()).isEqualTo(ApprovalStatus.PENDING_APPROVAL);
        assertThat(row.getBillingStatus()).isEqualTo(BillingConfigurationStatus.INACTIVE);
        assertThat(row.getUpdatedAt()).isEqualTo(LocalDateTime.of(2026, 3, 4, 10, 0));
    }

    @Test
    void pagingSlicesTheOrderWithoutRepeatingOrDroppingRows() {
        for (int i = 0; i < 5; i++) {
            configuration("Project " + i, LocalDateTime.of(2026, 6, 1, 9, 0));
        }

        Page<BillingConfigurationSummaryDto> first = repository.findOverviewPage(filter().build(), PageRequest.of(0, 2));
        Page<BillingConfigurationSummaryDto> second = repository.findOverviewPage(filter().build(), PageRequest.of(1, 2));
        Page<BillingConfigurationSummaryDto> third = repository.findOverviewPage(filter().build(), PageRequest.of(2, 2));

        assertThat(first.getTotalElements()).isEqualTo(5);
        assertThat(first.getTotalPages()).isEqualTo(3);
        assertThat(first.isFirst()).isTrue();
        assertThat(third.isLast()).isTrue();
        // Every updatedAt is identical here, so only the id tiebreaker keeps the
        // pages a partition of the whole set.
        assertThat(java.util.stream.Stream.of(first, second, third).flatMap(p -> projectNames(p).stream()).toList())
                .hasSize(5)
                .doesNotHaveDuplicates();
    }

    @Test
    void eachStatusFilterNarrowsBothTheRowsAndTheTotal() {
        configuration("Live", acme, timesheetBased,
                ApprovalStatus.APPROVED, BillingConfigurationStatus.ACTIVE, LocalDateTime.of(2026, 5, 1, 9, 0));
        configuration("Pending", acme, timesheetBased,
                ApprovalStatus.PENDING_APPROVAL, BillingConfigurationStatus.INACTIVE, LocalDateTime.of(2026, 5, 2, 9, 0));
        configuration("Gone", acme, timesheetBased,
                ApprovalStatus.APPROVED, BillingConfigurationStatus.EXPIRED, LocalDateTime.of(2026, 5, 3, 9, 0));

        Page<BillingConfigurationSummaryDto> pending = repository.findOverviewPage(
                filter().approvalStatus(ApprovalStatus.PENDING_APPROVAL).build(), PageRequest.of(0, 10));
        assertThat(projectNames(pending)).containsExactly("Pending");
        // The count query must apply the same filter, or the UI pages past the end.
        assertThat(pending.getTotalElements()).isEqualTo(1);

        Page<BillingConfigurationSummaryDto> expired = repository.findOverviewPage(
                filter().billingStatus(BillingConfigurationStatus.EXPIRED).build(), PageRequest.of(0, 10));
        assertThat(projectNames(expired)).containsExactly("Gone");
        assertThat(expired.getTotalElements()).isEqualTo(1);
    }

    @Test
    void theApprovalAndBillingStatusFiltersCombineWithAnd() {
        configuration("Approved Active", acme, timesheetBased,
                ApprovalStatus.APPROVED, BillingConfigurationStatus.ACTIVE, LocalDateTime.of(2026, 5, 1, 9, 0));
        configuration("Approved Expired", acme, timesheetBased,
                ApprovalStatus.APPROVED, BillingConfigurationStatus.EXPIRED, LocalDateTime.of(2026, 5, 2, 9, 0));

        Page<BillingConfigurationSummaryDto> page = repository.findOverviewPage(
                filter().approvalStatus(ApprovalStatus.APPROVED)
                        .billingStatus(BillingConfigurationStatus.ACTIVE).build(),
                PageRequest.of(0, 10));

        assertThat(projectNames(page)).containsExactly("Approved Active");
        assertThat(page.getTotalElements()).isEqualTo(1);
    }

    @Test
    void theClientAndBillingTypeFiltersNarrowTheList() {
        configuration("Acme TM", acme, timesheetBased,
                ApprovalStatus.APPROVED, BillingConfigurationStatus.ACTIVE, LocalDateTime.of(2026, 5, 1, 9, 0));
        configuration("Acme Fixed", acme, fixedPrice,
                ApprovalStatus.APPROVED, BillingConfigurationStatus.ACTIVE, LocalDateTime.of(2026, 5, 2, 9, 0));
        configuration("Globex TM", globex, timesheetBased,
                ApprovalStatus.APPROVED, BillingConfigurationStatus.ACTIVE, LocalDateTime.of(2026, 5, 3, 9, 0));

        assertThat(projectNames(repository.findOverviewPage(
                filter().clientId(globex.getClientId()).build(), PageRequest.of(0, 10))))
                .containsExactly("Globex TM");

        assertThat(projectNames(repository.findOverviewPage(
                filter().billingTypeId(fixedPrice.getBillingTypeId()).build(), PageRequest.of(0, 10))))
                .containsExactly("Acme Fixed");
    }

    @Test
    void searchMatchesProjectNameProjectCodeAndClientName_caseInsensitively() {
        configuration("Atlas Migration", acme, timesheetBased,
                ApprovalStatus.APPROVED, BillingConfigurationStatus.ACTIVE, LocalDateTime.of(2026, 5, 1, 9, 0));
        configuration("Borealis", globex, timesheetBased,
                ApprovalStatus.APPROVED, BillingConfigurationStatus.ACTIVE, LocalDateTime.of(2026, 5, 2, 9, 0));

        assertThat(projectNames(repository.findOverviewPage(
                filter().search("atlas").build(), PageRequest.of(0, 10))))
                .containsExactly("Atlas Migration");

        // Project code, which setUp upper-cases and hyphenates.
        assertThat(projectNames(repository.findOverviewPage(
                filter().search("atlas-migration").build(), PageRequest.of(0, 10))))
                .containsExactly("Atlas Migration");

        assertThat(projectNames(repository.findOverviewPage(
                filter().search("GLOBEX").build(), PageRequest.of(0, 10))))
                .containsExactly("Borealis");
    }

    @Test
    void sortingByAColumnKeyOrdersOnThatColumnInBothDirections() {
        configuration("Charlie", LocalDateTime.of(2026, 5, 1, 9, 0));
        configuration("Alpha", LocalDateTime.of(2026, 5, 2, 9, 0));
        configuration("Bravo", LocalDateTime.of(2026, 5, 3, 9, 0));

        assertThat(projectNames(repository.findOverviewPage(
                filter().sortKey("clientProject").ascending(true).build(), PageRequest.of(0, 10))))
                .containsExactly("Alpha", "Bravo", "Charlie");

        assertThat(projectNames(repository.findOverviewPage(
                filter().sortKey("clientProject").ascending(false).build(), PageRequest.of(0, 10))))
                .containsExactly("Charlie", "Bravo", "Alpha");
    }

    @Test
    void anUnknownSortKeyFallsBackToTheDefaultOrderRatherThanFailing() {
        configuration("Older", LocalDateTime.of(2026, 2, 1, 9, 0));
        configuration("Newer", LocalDateTime.of(2026, 7, 1, 9, 0));

        assertThat(projectNames(repository.findOverviewPage(
                filter().sortKey("'; DROP TABLE billing_configuration; --").build(), PageRequest.of(0, 10))))
                .containsExactly("Newer", "Older");
    }

    @Test
    void theStatsCountEveryConfiguration_notThePageOnScreen() {
        configuration("Live", acme, timesheetBased,
                ApprovalStatus.APPROVED, BillingConfigurationStatus.ACTIVE, LocalDateTime.of(2026, 5, 1, 9, 0));
        configuration("Draft One", acme, timesheetBased,
                ApprovalStatus.DRAFT, BillingConfigurationStatus.INACTIVE, LocalDateTime.of(2026, 5, 2, 9, 0));
        configuration("Draft Two", globex, fixedPrice,
                ApprovalStatus.DRAFT, BillingConfigurationStatus.INACTIVE, LocalDateTime.of(2026, 5, 3, 9, 0));
        configuration("Rejected", globex, fixedPrice,
                ApprovalStatus.REJECTED, BillingConfigurationStatus.EXPIRED, LocalDateTime.of(2026, 5, 4, 9, 0));

        BillingConfigurationOverviewStatsDto stats = repository.getOverviewStats();

        assertThat(stats.getTotal()).isEqualTo(4);
        assertThat(stats.getDraft()).isEqualTo(2);
        assertThat(stats.getApproved()).isEqualTo(1);
        assertThat(stats.getRejected()).isEqualTo(1);
        assertThat(stats.getPendingApproval()).isZero();
        assertThat(stats.getActive()).isEqualTo(1);
        assertThat(stats.getInactive()).isEqualTo(2);
        assertThat(stats.getExpired()).isEqualTo(1);
        assertThat(stats.getProjectBased()).isEqualTo(4);
        assertThat(stats.getStandalone()).isZero();
        assertThat(stats.getClients()).isEqualTo(2);

        assertThat(stats.getClientOptions())
                .extracting(BillingConfigurationOverviewStatsDto.ClientOption::getClientName)
                .containsExactly("Acme Corp", "Globex");

        // Highest count first, so the UI's "mostly <type>" hint is the real mode.
        assertThat(stats.getBillingTypes())
                .extracting(BillingConfigurationOverviewStatsDto.BillingTypeCount::getBillingTypeName)
                .containsExactly("Fixed Price", "Timesheet Based");
        assertThat(stats.getBillingTypes().get(0).getCount()).isEqualTo(2);
    }

    @Test
    void statsOfAnEmptyTableAreAllZeroRatherThanNull() {
        BillingConfigurationOverviewStatsDto stats = repository.getOverviewStats();

        assertThat(stats.getTotal()).isZero();
        assertThat(stats.getStandalone()).isZero();
        assertThat(stats.getClientOptions()).isEmpty();
        assertThat(stats.getBillingTypes()).isEmpty();
    }

    @Test
    void aFilterThatMatchesNothingReturnsAnEmptyPageRatherThanFailing() {
        configuration("Live", LocalDateTime.of(2026, 5, 1, 9, 0));

        Page<BillingConfigurationSummaryDto> page = repository.findOverviewPage(
                filter().search("no-such-project").build(), PageRequest.of(0, 10));

        assertThat(page.getContent()).isEmpty();
        assertThat(page.getTotalElements()).isZero();
        assertThat(page.getTotalPages()).isZero();
    }
}
