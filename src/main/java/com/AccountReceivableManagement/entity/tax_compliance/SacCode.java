package com.AccountReceivableManagement.entity.tax_compliance;

import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;

import java.util.UUID;

/** Services Accounting Code master. Rates are not stored here but in {@link GstRateConfiguration} (effective-dated). */
@Entity
@Table(
        name = "sac_code_master",
        uniqueConstraints = @UniqueConstraint(name = "uk_sac_code", columnNames = "sac_code")
)
@Getter
@Setter
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class SacCode extends ApprovableTaxRecord {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "sac_code_id")
    private UUID sacCodeId;

    @Column(name = "sac_code", nullable = false, length = 10)
    private String sacCode;

    @Column(name = "description", nullable = false, length = 500)
    private String description;
}
