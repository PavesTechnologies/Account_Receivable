package com.AccountReceivableManagement.entity.tax_compliance;

import com.AccountReceivableManagement.entity_enums.tax_compliance.GstReturnStatus;
import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * One outward-supply return (GSTR-1) of one company GST registration for one period, as prepared in AR. AR prepares
 * and validates the return data from frozen invoice tax snapshots; filing happens on the GST portal (no integration)
 * and Finance records the ARN here. A FILED period is locked: its prepared data is kept as filed.
 */
@Entity
@Table(
        name = "gst_return_period",
        uniqueConstraints = @UniqueConstraint(name = "uk_gst_return_period",
                columnNames = {"gst_registration_id", "return_type", "period_code"})
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GstReturnPeriod {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "gst_return_period_id")
    private UUID gstReturnPeriodId;

    @Column(name = "gst_registration_id", nullable = false)
    private UUID gstRegistrationId;

    @Column(name = "gstin", nullable = false, length = 15)
    private String gstin;

    /** GSTR1 (only type prepared in AR; GSTR-3B belongs to central finance). */
    @Column(name = "return_type", nullable = false, length = 10)
    private String returnType;

    /** MMYYYY, as the GST portal names return periods. */
    @Column(name = "period_code", nullable = false, length = 6)
    private String periodCode;

    @Column(name = "period_start", nullable = false)
    private LocalDate periodStart;

    @Column(name = "period_end", nullable = false)
    private LocalDate periodEnd;

    @Column(name = "due_date")
    private LocalDate dueDate;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20, columnDefinition = "VARCHAR(20)")
    private GstReturnStatus status;

    @Column(name = "document_count")
    private Integer documentCount;

    @Column(name = "taxable_value", precision = 19, scale = 2)
    private BigDecimal taxableValue;

    @Column(name = "total_tax", precision = 19, scale = 2)
    private BigDecimal totalTax;

    /** SHA-256 of the prepared data; a later preparation that differs shows the period changed after review. */
    @Column(name = "prepared_checksum", length = 64)
    private String preparedChecksum;

    @Lob
    @Column(name = "prepared_data", columnDefinition = "LONGTEXT")
    private String preparedData;

    @Column(name = "validation_messages", length = 4000)
    private String validationMessages;

    @Column(name = "prepared_by", length = 100)
    private String preparedBy;

    @Column(name = "prepared_at")
    private LocalDateTime preparedAt;

    @Column(name = "validated_by", length = 100)
    private String validatedBy;

    @Column(name = "validated_at")
    private LocalDateTime validatedAt;

    @Column(name = "arn", length = 50)
    private String arn;

    @Column(name = "filed_on")
    private LocalDate filedOn;

    @Column(name = "filed_by", length = 100)
    private String filedBy;

    @Column(name = "filed_by_user_id")
    private Long filedByUserId;

    @Version
    @Column(name = "version")
    private Long version;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @PrePersist
    void prePersist() {
        createdAt = LocalDateTime.now();
        updatedAt = createdAt;
    }

    @PreUpdate
    void preUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
