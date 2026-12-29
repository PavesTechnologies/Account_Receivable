package com.AccountReceivableManagement.repo.tax_compliance;

import com.AccountReceivableManagement.entity.tax_compliance.GstRateConfiguration;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface GstRateConfigurationRepository extends JpaRepository<GstRateConfiguration, UUID> {

    List<GstRateConfiguration> findBySacCodeOrderByEffectiveFromDesc(String sacCode);

    List<GstRateConfiguration> findAllByOrderBySacCodeAscEffectiveFromDesc();
}
