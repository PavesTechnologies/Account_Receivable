-- =====================================================================
-- V30 - GST, TDS and LUT compliance in Accounts Receivable
-- =====================================================================
-- DEPENDS ON: V21 (payment tracking) and the receivable / invoice tables.
--
-- ADDITIVE ONLY: 15 new tables. No existing table, column, index or row is
-- changed. Existing behaviour is unchanged until Finance configures (and a
-- Finance Manager approves) a default company GST registration and customer
-- tax profiles:
--   * receivable.outstanding_balance is still maintained by Payment Tracking;
--     it now also subtracts ACTIVE customer_tds_deduction rows.
--   * tax calculation uses GST determination (state-level place of supply,
--     SAC rates, LUT zero-rating) only for customers with GST context.
--
-- NOT executed by the application (Flyway is disabled by default, G-27):
-- run by hand by a DBA, or let Hibernate (ddl-auto=update) create the same
-- objects in a local environment.
--
-- Referential integrity: foreign keys to invoice, receivable, payment, payment_allocation and between the new tables,
-- as V21 does for payment tracking. No foreign key to the CDC-fed client mirror (receivable has none either).
--
-- Duplicate protection (database level):
--   uk_customer_tds_active       one live TDS settlement per (invoice, payment)
--   uk_customer_tds_idempotency  one TDS deduction per request key
--   uk_invoice_tax_snapshot_invoice / uk_invoice_expected_tds_invoice  one per invoice
--   uk_tds_certificate_number    one Form 16A number per deductor TAN
--   uk_form26as_import_checksum  the same 26AS/AIS file cannot be imported twice
--   uk_gst_return_period         one GSTR-1 per registration and period
--   uk_lut_reference / uk_sac_code
--
-- Run:  mysql --database=<ar_db> < V30__gst_tds_lut_tax_compliance.sql
-- =====================================================================

-- ------------------------------------------------------------ Level 1 - configuration

CREATE TABLE IF NOT EXISTS tds_section_configuration (
    tds_section_id           BINARY(16)    NOT NULL,
    section_code             VARCHAR(20)   NOT NULL,
    section_name             VARCHAR(150)  NOT NULL,
    nature_of_payment        VARCHAR(255)  NULL,
    description              VARCHAR(1000) NULL,
    tds_rate                 DECIMAL(9,4)  NOT NULL,
    rate_without_pan         DECIMAL(9,4)  NULL,
    pan_required             BIT           NOT NULL,
    threshold_amount         DECIMAL(19,2) NULL,
    threshold_type           VARCHAR(30)   NOT NULL,
    calculation_basis        VARCHAR(40)   NOT NULL,
    lower_deduction_allowed  BIT           NOT NULL,
    deduction_conditions     VARCHAR(2000) NULL,
    effective_from           DATE          NOT NULL,
    effective_to             DATE          NULL,
    is_active                BIT           NOT NULL,
    approval_status          VARCHAR(20)   NOT NULL,
    created_by               VARCHAR(100)  NULL,
    created_by_user_id       BIGINT        NULL,
    approved_by              VARCHAR(100)  NULL,
    approved_by_user_id      BIGINT        NULL,
    approved_at              DATETIME(6)   NULL,
    rejection_reason         VARCHAR(1000) NULL,
    version                  BIGINT        NULL,
    created_at               DATETIME(6)   NOT NULL,
    updated_at               DATETIME(6)   NULL,
    PRIMARY KEY (tds_section_id),
    INDEX idx_tds_section_code (section_code),
    INDEX idx_tds_section_effective (section_code, effective_from)
);

CREATE TABLE IF NOT EXISTS company_gst_registration (
    gst_registration_id      BINARY(16)    NOT NULL,
    gstin                    VARCHAR(15)   NOT NULL,
    legal_name               VARCHAR(255)  NOT NULL,
    trade_name               VARCHAR(255)  NULL,
    state_name               VARCHAR(100)  NOT NULL,
    state_code               VARCHAR(2)    NOT NULL,
    registration_type        VARCHAR(30)   NOT NULL,
    default_sac_code         VARCHAR(10)   NULL,
    is_default               BIT           NOT NULL,
    effective_from           DATE          NOT NULL,
    effective_to             DATE          NULL,
    is_active                BIT           NOT NULL,
    approval_status          VARCHAR(20)   NOT NULL,
    created_by               VARCHAR(100)  NULL,
    created_by_user_id       BIGINT        NULL,
    approved_by              VARCHAR(100)  NULL,
    approved_by_user_id      BIGINT        NULL,
    approved_at              DATETIME(6)   NULL,
    rejection_reason         VARCHAR(1000) NULL,
    version                  BIGINT        NULL,
    created_at               DATETIME(6)   NOT NULL,
    updated_at               DATETIME(6)   NULL,
    PRIMARY KEY (gst_registration_id),
    INDEX idx_company_gst_registration_gstin (gstin)
);

CREATE TABLE IF NOT EXISTS sac_code_master (
    sac_code_id              BINARY(16)    NOT NULL,
    sac_code                 VARCHAR(10)   NOT NULL,
    description              VARCHAR(500)  NOT NULL,
    is_active                BIT           NOT NULL,
    approval_status          VARCHAR(20)   NOT NULL,
    created_by               VARCHAR(100)  NULL,
    created_by_user_id       BIGINT        NULL,
    approved_by              VARCHAR(100)  NULL,
    approved_by_user_id      BIGINT        NULL,
    approved_at              DATETIME(6)   NULL,
    rejection_reason         VARCHAR(1000) NULL,
    version                  BIGINT        NULL,
    created_at               DATETIME(6)   NOT NULL,
    updated_at               DATETIME(6)   NULL,
    PRIMARY KEY (sac_code_id),
    CONSTRAINT uk_sac_code UNIQUE (sac_code)
);

CREATE TABLE IF NOT EXISTS gst_rate_configuration (
    gst_rate_id              BINARY(16)    NOT NULL,
    sac_code                 VARCHAR(10)   NOT NULL,
    gst_rate                 DECIMAL(9,4)  NOT NULL,
    cgst_rate                DECIMAL(9,4)  NOT NULL,
    sgst_rate                DECIMAL(9,4)  NOT NULL,
    igst_rate                DECIMAL(9,4)  NOT NULL,
    cess_rate                DECIMAL(9,4)  NOT NULL,
    effective_from           DATE          NOT NULL,
    effective_to             DATE          NULL,
    is_active                BIT           NOT NULL,
    approval_status          VARCHAR(20)   NOT NULL,
    created_by               VARCHAR(100)  NULL,
    created_by_user_id       BIGINT        NULL,
    approved_by              VARCHAR(100)  NULL,
    approved_by_user_id      BIGINT        NULL,
    approved_at              DATETIME(6)   NULL,
    rejection_reason         VARCHAR(1000) NULL,
    version                  BIGINT        NULL,
    created_at               DATETIME(6)   NOT NULL,
    updated_at               DATETIME(6)   NULL,
    PRIMARY KEY (gst_rate_id),
    INDEX idx_gst_rate_sac_effective (sac_code, effective_from)
);

CREATE TABLE IF NOT EXISTS lut_registration (
    lut_id                   BINARY(16)    NOT NULL,
    lut_reference_number     VARCHAR(50)   NOT NULL,
    gst_registration_id      BINARY(16)    NOT NULL,
    financial_year           VARCHAR(7)    NOT NULL,
    valid_from               DATE          NOT NULL,
    valid_to                 DATE          NOT NULL,
    document_reference       VARCHAR(500)  NULL,
    document_id              BINARY(16)    NULL,
    verification_status      VARCHAR(20)   NOT NULL,
    verified_by              VARCHAR(100)  NULL,
    verified_at              DATETIME(6)   NULL,
    remarks                  VARCHAR(1000) NULL,
    is_active                BIT           NOT NULL,
    approval_status          VARCHAR(20)   NOT NULL,
    created_by               VARCHAR(100)  NULL,
    created_by_user_id       BIGINT        NULL,
    approved_by              VARCHAR(100)  NULL,
    approved_by_user_id      BIGINT        NULL,
    approved_at              DATETIME(6)   NULL,
    rejection_reason         VARCHAR(1000) NULL,
    version                  BIGINT        NULL,
    created_at               DATETIME(6)   NOT NULL,
    updated_at               DATETIME(6)   NULL,
    PRIMARY KEY (lut_id),
    CONSTRAINT uk_lut_reference UNIQUE (lut_reference_number),
    CONSTRAINT fk_lut_gst_registration FOREIGN KEY (gst_registration_id) REFERENCES company_gst_registration (gst_registration_id),
    INDEX idx_lut_registration_validity (gst_registration_id, valid_from)
);

-- ------------------------------------------------------------ Level 2 - customer tax profile

CREATE TABLE IF NOT EXISTS customer_tax_profile (
    customer_tax_profile_id            BINARY(16)    NOT NULL,
    client_id                          BINARY(16)    NOT NULL,
    client_name                        VARCHAR(255)  NULL,
    registration_type                  VARCHAR(30)   NOT NULL,
    gstin                              VARCHAR(15)   NULL,
    pan                                VARCHAR(10)   NULL,
    tan                                VARCHAR(10)   NULL,
    state_name                         VARCHAR(100)  NULL,
    state_code                         VARCHAR(2)    NULL,
    country_code                       VARCHAR(3)    NULL,
    gst_applicable                     BIT           NOT NULL,
    default_sac_code                   VARCHAR(10)   NULL,
    tds_applicable                     BIT           NOT NULL,
    tds_section_code                   VARCHAR(20)   NULL,
    tds_rate_override                  DECIMAL(9,4)  NULL,
    tds_rate_override_reason           VARCHAR(500)  NULL,
    lower_deduction_certificate_number VARCHAR(50)   NULL,
    lower_deduction_rate               DECIMAL(9,4)  NULL,
    certificate_valid_from             DATE          NULL,
    certificate_valid_to               DATE          NULL,
    certificate_amount_limit           DECIMAL(19,2) NULL,
    supporting_document_reference      VARCHAR(500)  NULL,
    supporting_document_id             BINARY(16)    NULL,
    effective_from                     DATE          NOT NULL,
    effective_to                       DATE          NULL,
    is_active                          BIT           NOT NULL,
    approval_status                    VARCHAR(20)   NOT NULL,
    created_by                         VARCHAR(100)  NULL,
    created_by_user_id                 BIGINT        NULL,
    approved_by                        VARCHAR(100)  NULL,
    approved_by_user_id                BIGINT        NULL,
    approved_at                        DATETIME(6)   NULL,
    rejection_reason                   VARCHAR(1000) NULL,
    version                            BIGINT        NULL,
    created_at                         DATETIME(6)   NOT NULL,
    updated_at                         DATETIME(6)   NULL,
    PRIMARY KEY (customer_tax_profile_id),
    INDEX idx_customer_tax_profile_client (client_id, effective_from)
);

-- ------------------------------------------------------------ shared evidence and audit

CREATE TABLE IF NOT EXISTS tax_document (
    tax_document_id          BINARY(16)    NOT NULL,
    record_type              VARCHAR(30)   NOT NULL,
    record_id                BINARY(16)    NOT NULL,
    original_file_name       VARCHAR(255)  NOT NULL,
    content_type             VARCHAR(100)  NOT NULL,
    size_bytes               BIGINT        NOT NULL,
    checksum_sha256          VARCHAR(64)   NOT NULL,
    content                  LONGBLOB      NOT NULL,
    uploaded_by              VARCHAR(100)  NULL,
    uploaded_by_user_id      BIGINT        NULL,
    created_at               DATETIME(6)   NOT NULL,
    PRIMARY KEY (tax_document_id),
    INDEX idx_tax_document_record (record_type, record_id)
);

CREATE TABLE IF NOT EXISTS tax_audit_event (
    tax_audit_event_id       BINARY(16)    NOT NULL,
    record_type              VARCHAR(30)   NOT NULL,
    record_id                BINARY(16)    NOT NULL,
    action                   VARCHAR(40)   NOT NULL,
    from_state               VARCHAR(40)   NULL,
    to_state                 VARCHAR(40)   NULL,
    note                     VARCHAR(2000) NULL,
    actor_user_id            BIGINT        NULL,
    actor_name               VARCHAR(100)  NULL,
    occurred_at              DATETIME(6)   NOT NULL,
    PRIMARY KEY (tax_audit_event_id),
    INDEX idx_tax_audit_record (record_type, record_id)
);

-- ------------------------------------------------------------ Levels 3/4 - invoice snapshot, expected TDS

CREATE TABLE IF NOT EXISTS invoice_tax_snapshot (
    invoice_tax_snapshot_id      BINARY(16)    NOT NULL,
    invoice_id                   BINARY(16)    NOT NULL,
    invoice_number               VARCHAR(30)   NULL,
    document_type                VARCHAR(20)   NOT NULL,
    original_invoice_id          BINARY(16)    NULL,
    document_date                DATE          NOT NULL,
    client_id                    BINARY(16)    NOT NULL,
    client_name                  VARCHAR(255)  NULL,
    currency_code                VARCHAR(10)   NULL,
    gst_registration_id          BINARY(16)    NULL,
    supplier_gstin               VARCHAR(15)   NULL,
    supplier_state_code          VARCHAR(2)    NULL,
    customer_tax_profile_id      BINARY(16)    NULL,
    customer_gstin               VARCHAR(15)   NULL,
    customer_state_code          VARCHAR(2)    NULL,
    place_of_supply_state_code   VARCHAR(2)    NULL,
    place_of_supply              VARCHAR(100)  NULL,
    gst_treatment                VARCHAR(30)   NOT NULL,
    supply_category              VARCHAR(20)   NOT NULL,
    lut_id                       BINARY(16)    NULL,
    lut_reference_number         VARCHAR(50)   NULL,
    sac_code                     VARCHAR(10)   NULL,
    gst_rate_id                  BINARY(16)    NULL,
    tax_configuration_id         BINARY(16)    NULL,
    tax_calculation_id           BINARY(16)    NULL,
    gst_rate                     DECIMAL(9,4)  NULL,
    taxable_amount               DECIMAL(19,2) NOT NULL,
    cgst_rate                    DECIMAL(9,4)  NULL,
    cgst_amount                  DECIMAL(19,2) NOT NULL,
    sgst_rate                    DECIMAL(9,4)  NULL,
    sgst_amount                  DECIMAL(19,2) NOT NULL,
    igst_rate                    DECIMAL(9,4)  NULL,
    igst_amount                  DECIMAL(19,2) NOT NULL,
    cess_rate                    DECIMAL(9,4)  NULL,
    cess_amount                  DECIMAL(19,2) NOT NULL,
    total_gst                    DECIMAL(19,2) NOT NULL,
    grand_total                  DECIMAL(19,2) NOT NULL,
    validation_messages          VARCHAR(2000) NULL,
    consistent                   BIT           NOT NULL,
    calculation_snapshot         LONGTEXT      NULL,
    frozen                       BIT           NOT NULL,
    frozen_at                    DATETIME(6)   NULL,
    frozen_by                    VARCHAR(100)  NULL,
    version                      BIGINT        NULL,
    created_at                   DATETIME(6)   NOT NULL,
    updated_at                   DATETIME(6)   NULL,
    PRIMARY KEY (invoice_tax_snapshot_id),
    CONSTRAINT uk_invoice_tax_snapshot_invoice UNIQUE (invoice_id),
    -- invoice_id is the document key: an invoice, or a credit / debit note (receivable_adjustment), so no FK on it
    CONSTRAINT fk_invoice_tax_snapshot_original FOREIGN KEY (original_invoice_id) REFERENCES invoice (invoice_id),
    CONSTRAINT fk_invoice_tax_snapshot_registration FOREIGN KEY (gst_registration_id)
        REFERENCES company_gst_registration (gst_registration_id),
    INDEX idx_invoice_tax_snapshot_date (document_date),
    INDEX idx_invoice_tax_snapshot_client (client_id)
);

CREATE TABLE IF NOT EXISTS invoice_expected_tds (
    invoice_expected_tds_id  BINARY(16)    NOT NULL,
    invoice_id               BINARY(16)    NOT NULL,
    client_id                BINARY(16)    NOT NULL,
    customer_tax_profile_id  BINARY(16)    NULL,
    tds_applicable           BIT           NOT NULL,
    tds_section_id           BINARY(16)    NULL,
    section_code             VARCHAR(20)   NULL,
    calculation_basis        VARCHAR(40)   NULL,
    base_amount              DECIMAL(19,2) NOT NULL,
    applied_rate             DECIMAL(9,4)  NOT NULL,
    expected_amount          DECIMAL(19,2) NOT NULL,
    rate_source              VARCHAR(40)   NOT NULL,
    explanation              VARCHAR(1000) NULL,
    frozen                   BIT           NOT NULL,
    version                  BIGINT        NULL,
    calculated_at            DATETIME(6)   NOT NULL,
    PRIMARY KEY (invoice_expected_tds_id),
    CONSTRAINT uk_invoice_expected_tds_invoice UNIQUE (invoice_id),
    CONSTRAINT fk_invoice_expected_tds_invoice FOREIGN KEY (invoice_id) REFERENCES invoice (invoice_id)
);

-- ------------------------------------------------------------ Level 5 - customer TDS deductions

CREATE TABLE IF NOT EXISTS customer_tds_certificate (
    certificate_id           BINARY(16)    NOT NULL,
    client_id                BINARY(16)    NOT NULL,
    certificate_number       VARCHAR(50)   NOT NULL,
    customer_tan             VARCHAR(10)   NOT NULL,
    section_code             VARCHAR(20)   NOT NULL,
    financial_year           VARCHAR(7)    NOT NULL,
    quarter                  VARCHAR(2)    NOT NULL,
    certificate_date         DATE          NULL,
    certified_amount         DECIMAL(19,2) NOT NULL,
    document_id              BINARY(16)    NULL,
    remarks                  VARCHAR(1000) NULL,
    created_by               VARCHAR(100)  NULL,
    created_by_user_id       BIGINT        NULL,
    version                  BIGINT        NULL,
    created_at               DATETIME(6)   NOT NULL,
    PRIMARY KEY (certificate_id),
    CONSTRAINT uk_tds_certificate_number UNIQUE (customer_tan, certificate_number),
    INDEX idx_tds_certificate_client (client_id, financial_year, quarter)
);

CREATE TABLE IF NOT EXISTS customer_tds_deduction (
    tds_deduction_id               BINARY(16)    NOT NULL,
    invoice_id                     BINARY(16)    NOT NULL,
    receivable_id                  BINARY(16)    NOT NULL,
    invoice_number                 VARCHAR(30)   NULL,
    client_id                      BINARY(16)    NOT NULL,
    client_name                    VARCHAR(255)  NULL,
    payment_id                     BINARY(16)    NULL,
    payment_allocation_id          BINARY(16)    NULL,
    currency_code                  VARCHAR(10)   NOT NULL,
    tds_section_id                 BINARY(16)    NOT NULL,
    section_code                   VARCHAR(20)   NOT NULL,
    tds_rate                       DECIMAL(9,4)  NOT NULL,
    expected_rate                  DECIMAL(9,4)  NULL,
    base_amount                    DECIMAL(19,2) NOT NULL,
    deducted_amount                DECIMAL(19,2) NOT NULL,
    rate_variance_amount           DECIMAL(19,2) NULL,
    deduction_date                 DATE          NOT NULL,
    customer_tan                   VARCHAR(10)   NOT NULL,
    financial_year                 VARCHAR(7)    NOT NULL,
    quarter                        VARCHAR(2)    NOT NULL,
    certificate_id                 BINARY(16)    NULL,
    certificate_number             VARCHAR(50)   NULL,
    supporting_document_id         BINARY(16)    NULL,
    supporting_document_reference  VARCHAR(500)  NULL,
    status                         VARCHAR(20)   NOT NULL,
    reconciliation_status          VARCHAR(30)   NOT NULL,
    matched_form26as_entry_id      BINARY(16)    NULL,
    reconciliation_note            VARCHAR(1000) NULL,
    reconciled_by                  VARCHAR(100)  NULL,
    reconciled_at                  DATETIME(6)   NULL,
    active_key                     VARCHAR(80)   NULL,
    idempotency_key                VARCHAR(100)  NULL,
    remarks                        VARCHAR(1000) NULL,
    recorded_by                    VARCHAR(100)  NULL,
    recorded_by_user_id            BIGINT        NULL,
    recorded_at                    DATETIME(6)   NOT NULL,
    reversed_by                    VARCHAR(100)  NULL,
    reversed_by_user_id            BIGINT        NULL,
    reversed_at                    DATETIME(6)   NULL,
    reversal_reason                VARCHAR(1000) NULL,
    version                        BIGINT        NULL,
    PRIMARY KEY (tds_deduction_id),
    CONSTRAINT uk_customer_tds_active UNIQUE (active_key),
    CONSTRAINT uk_customer_tds_idempotency UNIQUE (idempotency_key),
    CONSTRAINT chk_customer_tds_amounts CHECK (deducted_amount > 0 AND deducted_amount <= base_amount),
    CONSTRAINT fk_customer_tds_invoice FOREIGN KEY (invoice_id) REFERENCES invoice (invoice_id),
    CONSTRAINT fk_customer_tds_receivable FOREIGN KEY (receivable_id) REFERENCES receivable (receivable_id),
    CONSTRAINT fk_customer_tds_payment FOREIGN KEY (payment_id) REFERENCES payment (payment_id),
    CONSTRAINT fk_customer_tds_allocation FOREIGN KEY (payment_allocation_id)
        REFERENCES payment_allocation (payment_allocation_id),
    CONSTRAINT fk_customer_tds_section FOREIGN KEY (tds_section_id) REFERENCES tds_section_configuration (tds_section_id),
    CONSTRAINT fk_customer_tds_certificate FOREIGN KEY (certificate_id) REFERENCES customer_tds_certificate (certificate_id),
    INDEX idx_customer_tds_receivable (receivable_id),
    INDEX idx_customer_tds_invoice (invoice_id),
    INDEX idx_customer_tds_payment (payment_id),
    INDEX idx_customer_tds_client_fy (client_id, financial_year, quarter),
    INDEX idx_customer_tds_recon (reconciliation_status),
    INDEX idx_customer_tds_effective (receivable_id, recorded_at, reversed_at)
);

-- ------------------------------------------------------------ Level 7 - reconciliation



CREATE TABLE IF NOT EXISTS form26as_import (
    form26as_import_id       BINARY(16)    NOT NULL,
    source_type              VARCHAR(20)   NOT NULL,
    financial_year           VARCHAR(7)    NOT NULL,
    file_name                VARCHAR(255)  NULL,
    checksum_sha256          VARCHAR(64)   NOT NULL,
    active_checksum          VARCHAR(64)   NULL,
    document_id              BINARY(16)    NULL,
    status                   VARCHAR(20)   NOT NULL,
    total_lines              INT           NOT NULL,
    invalid_lines            INT           NOT NULL,
    matched_lines            INT           NULL,
    imported_by              VARCHAR(100)  NULL,
    imported_by_user_id      BIGINT        NULL,
    confirmed_by             VARCHAR(100)  NULL,
    confirmed_at             DATETIME(6)   NULL,
    version                  BIGINT        NULL,
    created_at               DATETIME(6)   NOT NULL,
    PRIMARY KEY (form26as_import_id),
    CONSTRAINT uk_form26as_import_checksum UNIQUE (active_checksum)
);

CREATE TABLE IF NOT EXISTS form26as_entry (
    form26as_entry_id        BINARY(16)    NOT NULL,
    form26as_import_id       BINARY(16)    NOT NULL,
    line_number              INT           NOT NULL,
    deductor_name            VARCHAR(255)  NULL,
    deductor_tan             VARCHAR(10)   NULL,
    section_code             VARCHAR(20)   NULL,
    transaction_date         DATE          NULL,
    financial_year           VARCHAR(7)    NULL,
    quarter                  VARCHAR(2)    NULL,
    amount_paid              DECIMAL(19,2) NULL,
    tds_amount               DECIMAL(19,2) NULL,
    booking_status           VARCHAR(5)    NULL,
    status                   VARCHAR(20)   NOT NULL,
    client_id                BINARY(16)    NULL,
    ar_tds_amount            DECIMAL(19,2) NULL,
    difference_amount        DECIMAL(19,2) NULL,
    message                  VARCHAR(1000) NULL,
    PRIMARY KEY (form26as_entry_id),
    CONSTRAINT fk_form26as_entry_import FOREIGN KEY (form26as_import_id) REFERENCES form26as_import (form26as_import_id),
    INDEX idx_form26as_entry_import (form26as_import_id),
    INDEX idx_form26as_entry_match (deductor_tan, section_code, financial_year, quarter)
);

-- ------------------------------------------------------------ Level 8 - GST returns

CREATE TABLE IF NOT EXISTS gst_return_period (
    gst_return_period_id     BINARY(16)    NOT NULL,
    gst_registration_id      BINARY(16)    NOT NULL,
    gstin                    VARCHAR(15)   NOT NULL,
    return_type              VARCHAR(10)   NOT NULL,
    period_code              VARCHAR(6)    NOT NULL,
    period_start             DATE          NOT NULL,
    period_end               DATE          NOT NULL,
    due_date                 DATE          NULL,
    status                   VARCHAR(20)   NOT NULL,
    document_count           INT           NULL,
    taxable_value            DECIMAL(19,2) NULL,
    total_tax                DECIMAL(19,2) NULL,
    prepared_checksum        VARCHAR(64)   NULL,
    prepared_data            LONGTEXT      NULL,
    validation_messages      VARCHAR(4000) NULL,
    prepared_by              VARCHAR(100)  NULL,
    prepared_at              DATETIME(6)   NULL,
    validated_by             VARCHAR(100)  NULL,
    validated_at             DATETIME(6)   NULL,
    arn                      VARCHAR(50)   NULL,
    filed_on                 DATE          NULL,
    filed_by                 VARCHAR(100)  NULL,
    filed_by_user_id         BIGINT        NULL,
    version                  BIGINT        NULL,
    created_at               DATETIME(6)   NOT NULL,
    updated_at               DATETIME(6)   NULL,
    PRIMARY KEY (gst_return_period_id),
    CONSTRAINT uk_gst_return_period UNIQUE (gst_registration_id, return_type, period_code),
    CONSTRAINT fk_gst_return_period_registration FOREIGN KEY (gst_registration_id)
        REFERENCES company_gst_registration (gst_registration_id)
);
