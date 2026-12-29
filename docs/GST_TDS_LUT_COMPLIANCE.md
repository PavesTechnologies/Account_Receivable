# GST, TDS and LUT compliance in AR

Backend reference for the GST / customer-TDS / LUT functionality added to Accounts Receivable.
Package: `tax_compliance` (entity, entity_enums, repo, service_Imple, controller, dto). Migrations: `V28__gst_tds_lut_tax_compliance.sql`, `V29__project_sac_fx_gst_receivable_adjustments.sql`.

## 1. Settlement rule (applies everywhere in AR)

```
Total settled = bank/cash   (ACTIVE allocations of POSTED payments)
              + valid TDS   (ACTIVE customer_tds_deduction rows)
              + APPROVED credit notes and write-offs
Outstanding   = invoice grand total + APPROVED debit notes - total settled   (never < 0; the invoice is never changed)
```

`PaymentService.recompute()` writes this to `receivable.outstanding_balance` / `status`, so everything that reads the
stored balance (outstanding list, eligible invoices, payment reminders and escalations, customer follow-ups, dashboard)
treats TDS-settled amounts as settled. As-of reports (aging, customer ledger, collection performance) and the
operations reconciliation apply the same rule from `recorded_at` / `reversed_at` of the TDS rows.

Example (`GET /api/v1/tds/invoices/{invoiceId}/settlement`):

| Invoice | Invoice total | Bank received | TDS | Outstanding |
|---|---|---|---|---|
| INV-001 | 1,18,000 | 1,08,000 | 10,000 | 0 |
| INV-002 | 1,18,000 | 50,000 | 10,000 | 58,000 |
| INV-003 | 1,18,000 | 0 | 0 | 1,18,000 |

## 2. Recording customer TDS

With the bank receipt (same transaction, same locks) - existing endpoint, additive `tds` on a line:

```http
POST /api/v1/payments/{paymentId}/allocations
{ "idempotencyKey": "req-1",
  "allocations": [ { "invoiceId": "…", "amount": 108000.00,
                     "tds": { "tdsAmount": 10000.00, "deductionDate": "2026-12-10" } } ] }
```

`sectionCode`, `customerTan` default to the customer's approved tax profile; `baseAmount` defaults to the invoice's
remaining TDS base (taxable value or invoice total, per the section's basis). `amount` may be `0` on a TDS-only line.
`POST /api/v1/payments/{id}/post` accepts the same lines.

Without (or after) the bank receipt: `POST /api/v1/tds/deductions`

```json
{ "invoiceId": "…", "paymentId": null, "idempotencyKey": "tds-1",
  "tds": { "tdsAmount": 10000.00, "sectionCode": "194J", "customerTan": "SYNZ00001Z",
           "deductionDate": "2026-12-10", "certificateNumber": null, "remarks": null } }
```

Response (`TdsDeductionView`, abridged):

```json
{ "tdsDeductionId": "…", "invoiceNumber": "INV-001", "sectionCode": "194J", "tdsRate": 10.0000,
  "expectedRate": 10.0000, "baseAmount": 100000.00, "deductedAmount": 10000.00, "rateVarianceAmount": 0.00,
  "customerTan": "SYNZ00001Z", "financialYear": "2026-27", "quarter": "Q3", "status": "ACTIVE",
  "reconciliationStatus": "DEDUCTED_BY_CUSTOMER", "evidencePending": true }
```

Validation (refused, nothing written): invoice not sent / not in `ar.tax-compliance.tds-currency` (INR); deduction
date in the future or before the invoice date; approved profile says TDS does not apply; no approved section version
on the date; TAN malformed or different from the profile's; cumulative TDS base above the invoice's TDS-able value
(duplicate TDS); TDS above base; cash + TDS above outstanding; variance from base x expected rate above
`ar.tax-compliance.tds-variance-tolerance` without a remark. DB guards: `uk_customer_tds_active`
(one live TDS per invoice and payment), `uk_customer_tds_idempotency`.

Reversal: `POST /api/v1/tds/deductions/{id}/reversal {"reason": "…"}`. Reversing a payment
(`/payments/{id}/reversal`) or unallocating an allocation also reverses the TDS recorded with it, in the same
transaction (payment events `TDS_REVERSED`). Nothing is deleted.

## 3. Expected TDS (informational)

Computed at invoice review from the approved profile and section in force on the invoice date
(`TdsCalculator`): threshold (per transaction / FY aggregate of approved invoices), basis, then rate precedence
no-PAN higher rate -> valid lower/nil certificate (within its limit, if the section allows) -> authorized override
-> section rate. Stored in `invoice_expected_tds`, never reduces the invoice or receivable, never a settlement.

## 4. GST

Determination (`GstDeterminationService`) needs an APPROVED default company registration and an APPROVED customer
profile in force; otherwise nothing changes (existing country-level engine). Treatments: `INTRA_STATE`
(CGST+SGST), `INTER_STATE` (IGST), `EXPORT_/SEZ_WITH_IGST`, `EXPORT_/SEZ_UNDER_LUT` (zero-rated; requires an LUT that
is approved, verified and valid on the date; never applied to domestic supplies), `NON_TAXABLE`. Rates come from the
approved `gst_rate_configuration` of the SAC (request -> customer default -> registration default). The existing tax
engine takes applicability and per-component rates from the determination (setter-injected, optional).

At Finance Manager approval the invoice's GST is snapshotted (`invoice_tax_snapshot`) and frozen; approval is refused
when the invoice's own tax components contradict the determination (e.g. CGST+SGST on an inter-state supply).

## 4a. Project SAC and foreign-currency GST

* **Project SAC**: `sacCode` on the billing configuration (`POST/PUT /api/billing-configurations`, drafts too; tracked in the
  change history and restored on rollback). It must be an approved, active SAC. GST determination uses it first, then the
  customer profile's default SAC, then the company registration's default SAC.
* **Foreign currency**: the frozen GST snapshot carries INR values converted at the exchange-rate master's
  `<currency> -> INR` rate of the invoice date. Without that rate the snapshot is inconsistent and invoice approval is
  refused with a message naming the missing rate. The Output GST register and GSTR-1 total INR values only.

## 4b. Credit notes, debit notes, write-offs (`/api/v1/receivable-adjustments`)

Raised by either finance role (PENDING_APPROVAL, no effect), approved / rejected / cancelled by a Finance Manager other than
the maker. Credit / debit note GST is split at the invoice's frozen GST rates (or in proportion to its tax components when it
has no snapshot); an approved note with a GST context is a frozen GST document reported in GSTR-1 CDNR / CDNUR. A credit
note or write-off never exceeds the outstanding balance (no refund process in AR) and credit notes never exceed the invoice's
taxable value plus debit notes. A note already in a FILED return cannot be cancelled.

```json
POST /api/v1/receivable-adjustments
{ "adjustmentType": "CREDIT_NOTE", "invoiceId": "…", "amount": 10000.00, "reason": "Service credit (SLA)" }
-> 201 { "adjustmentNumber": "CN-INV-…-1", "cgstAmount": 900.00, "sgstAmount": 900.00, "totalAmount": 11800.00,
         "gstBasis": "INVOICE_TAX_SNAPSHOT", "status": "PENDING_APPROVAL" }
POST /api/v1/receivable-adjustments/{id}/approve   (Finance Manager, not the maker)
```

## 5. Reconciliation

Statuses: `DEDUCTED_BY_CUSTOMER` (initial) -> `CERTIFICATE_PENDING` (manual) -> `CERTIFICATE_RECEIVED` (Form 16A
linked) / `REFLECTED_IN_26AS` (26AS matched) -> `RECONCILED` (both); `MISMATCHED`, `NOT_REFLECTED`, `REVERSED`.
26AS / AIS import is CSV with header
`deductor_name,deductor_tan,section,transaction_date,amount_paid,tds_deposited,booking_status`
(dates `yyyy-MM-dd`, `dd-MMM-yyyy` or `dd/MM/yyyy`). Import = preview only; confirm applies matching by
TAN + section + FY + quarter (totals compared within the tolerance). No portal integration.

## 6. Endpoints

| Area | Method and path | Role |
|---|---|---|
| TDS sections | `POST/GET /api/v1/tax/tds-sections`, `PUT/GET /{id}` | either |
| | `POST /api/v1/tax/tds-sections/{id}/approve | reject | deactivate` | FM |
| GST registrations | `POST/GET /api/v1/tax/gst-registrations`, `PUT /{id}`; `/{id}/approve|reject|deactivate` | either / FM |
| SAC codes | `POST/GET /api/v1/tax/sac-codes`; `/{id}/approve|reject` | either / FM |
| GST rates | `POST/GET /api/v1/tax/gst-rates`, `PUT /{id}`; `/{id}/approve|reject|deactivate` | either / FM |
| LUT | `POST/GET /api/v1/tax/luts`, `GET/PUT /{id}`, `POST /{id}/documents` (multipart) | either |
| | `POST /api/v1/tax/luts/{id}/verification | approve | reject | deactivate` | FM |
| Customer tax profile | `POST/GET /api/v1/tax/customer-profiles`, `GET/PUT /{id}`, `POST /{id}/documents` | either |
| | `POST /api/v1/tax/customer-profiles/{id}/approve | reject | deactivate` | FM |
| Documents | `GET /api/v1/tax/documents/{documentId}` | either |
| Preview | `POST /api/v1/gst/preview` | either |
| Invoice review | `POST/GET /api/v1/gst/invoices/{invoiceId}/review` | either |
| Payment + TDS | `POST /api/v1/payments/{id}/allocations`, `/post` (line `tds`) | either |
| TDS | `POST/GET /api/v1/tds/deductions`, `GET /{id}`, `GET /{id}/history`, `POST /{id}/reversal`, `POST /{id}/documents`, `POST /{id}/reconciliation` | either |
| TDS receivable | `GET /api/v1/tds/receivable-summary`, `GET /api/v1/tds/invoices/{invoiceId}/settlement` | either |
| Form 16A | `POST/GET /api/v1/tds/certificates`, `POST /{id}/deductions`, `POST /{id}/documents` | either |
| 26AS / AIS | `POST /api/v1/tds/form26as/imports` (multipart `file`, `financialYear`, `sourceType`), `GET /imports`, `GET /imports/{id}`, `POST /imports/{id}/confirm | discard`, `GET /unmatched` | either |
| Adjustments | `POST/GET /api/v1/receivable-adjustments`, `GET /{id}` | either |
| | `POST /api/v1/receivable-adjustments/{id}/approve | reject | cancel` | FM |
| Output GST | `GET /api/v1/gst/output-register`, `/summary/customers`, `/summary/sac`, `/export-checks` | either |
| GSTR-1 | `POST/GET /api/v1/gst/returns`, `GET /{id}`, `POST /{id}/prepare | validate` | either |
| | `POST /api/v1/gst/returns/{id}/filing` `{ "arn", "filedOn" }` | FM |

Every service also checks the financial action (`TAX_CONFIGURATION_MAINTENANCE`, `TAX_CONFIGURATION_APPROVAL`,
`TDS_SETTLEMENT`, `TDS_REVERSAL`, `TDS_RECONCILIATION`, `GST_RETURN_PREPARATION`, `GST_RETURN_FILING`,
`RECEIVABLE_ADJUSTMENT`, `RECEIVABLE_ADJUSTMENT_APPROVAL`; overridable
via `ar.security.authorization.*-authorities`) and maker-checker on every approval.

## 7. Settings (`ar.tax-compliance.*`)

`tds-currency` (INR), `tds-variance-tolerance` (1.00), `cgst|sgst|igst|cess-tax-type-code` (CGST/SGST/IGST/CESS -
the tax type codes of the existing tax engine), `b2cl-invoice-value-threshold` (100000), `gstr1-due-day-of-month`
(11), `lut-expiry-warning-days` (30).

## 8. Boundaries

AR keeps Output GST and customer TDS receivable only. Input GST / ITC, vendor TDS, GSTR-3B and set-off belong to
AP / central finance and are not touched. Return preparation is separate from filing; no GST or TRACES portal
integration exists.
