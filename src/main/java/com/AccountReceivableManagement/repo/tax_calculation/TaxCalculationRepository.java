package com.AccountReceivableManagement.repo.tax_calculation;

import com.AccountReceivableManagement.entity.tax_calculation.TaxCalculation;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface TaxCalculationRepository extends JpaRepository<TaxCalculation, UUID> {

    Optional<TaxCalculation>
    findByBillingSnapshotId(UUID billingSnapshotId);

    boolean existsByBillingSnapshotId(UUID billingSnapshotId);

    Optional<TaxCalculation>
    findByBillingScheduleId(UUID billingScheduleId);

    boolean existsByBillingScheduleId(UUID billingScheduleId);

    void deleteByBillingScheduleId(UUID billingScheduleId);

    /**
     * Every tax calculation of the given billing schedules, components included,
     * in one query.
     *
     * <p>For the occurrence listing: calling {@link #findByBillingScheduleId} per
     * row is one query per occurrence, and reading each result's lazy
     * {@code components} is another. The to-many fetch join is safe here because
     * nothing pages this query - do not add a {@code Pageable} to it, or
     * Hibernate would fall back to paginating in memory.</p>
     */
    @org.springframework.data.jpa.repository.Query(
            "SELECT DISTINCT tc FROM TaxCalculation tc LEFT JOIN FETCH tc.components "
                    + "WHERE tc.billingScheduleId IN :billingScheduleIds")
    java.util.List<TaxCalculation> findAllByBillingScheduleIdInWithComponents(
            @org.springframework.data.repository.query.Param("billingScheduleIds")
            java.util.Collection<UUID> billingScheduleIds);
}
