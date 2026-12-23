package com.AccountReceivableManagement.entity.tax_compliance;

import com.AccountReceivableManagement.entity_enums.tax_compliance.Form26asEntryStatus;
import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/** One deductor line of an imported Form 26AS / AIS file, with its validation and match result. */
@Entity
@Table(
        name = "form26as_entry",
        indexes = {
                @Index(name = "idx_form26as_entry_import", columnList = "form26as_import_id"),
                @Index(name = "idx_form26as_entry_match", columnList = "deductor_tan, section_code, financial_year, quarter")
        }
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Form26asEntry {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "form26as_entry_id")
    private UUID form26asEntryId;

    @Column(name = "form26as_import_id", nullable = false)
    private UUID form26asImportId;

    @Column(name = "line_number", nullable = false)
    private Integer lineNumber;

    @Column(name = "deductor_name", length = 255)
    private String deductorName;

    @Column(name = "deductor_tan", length = 10)
    private String deductorTan;

    @Column(name = "section_code", length = 20)
    private String sectionCode;

    @Column(name = "transaction_date")
    private LocalDate transactionDate;

    @Column(name = "financial_year", length = 7)
    private String financialYear;

    @Column(name = "quarter", length = 2)
    private String quarter;

    @Column(name = "amount_paid", precision = 19, scale = 2)
    private BigDecimal amountPaid;

    @Column(name = "tds_amount", precision = 19, scale = 2)
    private BigDecimal tdsAmount;

    /** Booking status as shown in 26AS (F = final, O = overbooked, U = unmatched, ...). */
    @Column(name = "booking_status", length = 5)
    private String bookingStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20, columnDefinition = "VARCHAR(20)")
    private Form26asEntryStatus status;

    @Column(name = "client_id")
    private UUID clientId;

    /** AR TDS total for the same TAN / section / FY / quarter at matching time. */
    @Column(name = "ar_tds_amount", precision = 19, scale = 2)
    private BigDecimal arTdsAmount;

    @Column(name = "difference_amount", precision = 19, scale = 2)
    private BigDecimal differenceAmount;

    @Column(name = "message", length = 1000)
    private String message;

    /** Deductee PAN on the line (the optional 8th CSV column); null for the 7-column format. */
    @Column(name = "deductee_pan", length = 10)
    private String deducteePan;
}
