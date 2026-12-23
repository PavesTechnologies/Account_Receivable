package com.AccountReceivableManagement.repo.tax_compliance;

import com.AccountReceivableManagement.entity.tax_compliance.GstReturnPeriod;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface GstReturnPeriodRepository extends JpaRepository<GstReturnPeriod, UUID> {

    Optional<GstReturnPeriod> findByGstRegistrationIdAndReturnTypeAndPeriodCode(UUID gstRegistrationId, String returnType,
                                                                               String periodCode);

    List<GstReturnPeriod> findAllByOrderByPeriodStartDesc();

    /** Whether a return of this GSTIN covering the date was already filed (its documents can no longer change). */
    boolean existsByGstinAndStatusAndPeriodStartLessThanEqualAndPeriodEndGreaterThanEqual(
            String gstin, com.AccountReceivableManagement.entity_enums.tax_compliance.GstReturnStatus status,
            java.time.LocalDate date, java.time.LocalDate sameDate);
}
