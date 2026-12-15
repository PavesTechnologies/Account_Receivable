package com.AccountReceivableManagement.repo.tax_compliance;

import com.AccountReceivableManagement.entity.tax_compliance.SacCode;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SacCodeRepository extends JpaRepository<SacCode, UUID> {

    Optional<SacCode> findBySacCode(String sacCode);

    List<SacCode> findAllByOrderBySacCodeAsc();
}
