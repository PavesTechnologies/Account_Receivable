package com.AccountReceivableManagement.controller.collections;

import com.AccountReceivableManagement.dto.centralizeddto.PagedResponse;
import com.AccountReceivableManagement.dto.collections.ReminderDtos;
import com.AccountReceivableManagement.dto.common.ApiResponse;
import com.AccountReceivableManagement.security.AnyFinanceRole;
import com.AccountReceivableManagement.security.ManagerOnly;
import com.AccountReceivableManagement.service_Imple.collections.PaymentReminderService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Payment Reminder Management. Finance Executive and Manager: eligible invoices, scheduling, sending, rescheduling,
 * cancelling, history, dashboard, raising an escalation. Finance Manager only: the reminder policy (rules, frequency,
 * templates, escalation settings), escalation assignment/acknowledgement/resolution and a manual scheduler run.
 */
@RestController
@RequestMapping("/api/v1/receivables/payment-reminders")
@RequiredArgsConstructor
@AnyFinanceRole
public class PaymentReminderController {

    private final PaymentReminderService service;

    // ------------------------------------------------------------------ policy

    @GetMapping("/policy")
    public ResponseEntity<ApiResponse<ReminderDtos.PolicyView>> policy() {
        return ResponseEntity.ok(ApiResponse.success("Reminder policy retrieved.", service.policy()));
    }

    @ManagerOnly
    @PutMapping("/policy")
    public ResponseEntity<ApiResponse<ReminderDtos.PolicyView>> updatePolicy(
            @Valid @RequestBody ReminderDtos.PolicyRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Reminder policy updated.", service.updatePolicy(request)));
    }

    // ------------------------------------------------------------------ invoices, dashboard

    @GetMapping("/eligible-invoices")
    public ResponseEntity<ApiResponse<PagedResponse<ReminderDtos.EligibleInvoice>>> eligibleInvoices(
            @RequestParam(required = false) UUID customerId, @RequestParam(required = false) String stage,
            @RequestParam(required = false) Boolean eligibleOnly, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(ApiResponse.success("Reminder positions retrieved.",
                service.eligibleInvoices(customerId, stage, eligibleOnly, page, size)));
    }

    @GetMapping("/invoices/{invoiceId}")
    public ResponseEntity<ApiResponse<ReminderDtos.InvoiceHistory>> invoiceHistory(@PathVariable UUID invoiceId) {
        return ResponseEntity.ok(ApiResponse.success("Invoice reminder history retrieved.",
                service.invoiceHistory(invoiceId)));
    }

    @GetMapping("/summary")
    public ResponseEntity<ApiResponse<ReminderDtos.Summary>> summary() {
        return ResponseEntity.ok(ApiResponse.success("Reminder summary retrieved.", service.summary()));
    }

    // ------------------------------------------------------------------ reminders

    @GetMapping
    public ResponseEntity<ApiResponse<PagedResponse<ReminderDtos.ReminderView>>> list(
            @RequestParam(required = false) String status, @RequestParam(required = false) UUID customerId,
            @RequestParam(required = false) UUID invoiceId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(ApiResponse.success("Reminders retrieved.",
                service.reminders(status, customerId, invoiceId, fromDate, toDate, page, size)));
    }

    // ------------------------------------------------------------------ calendar (read only)

    /**
     * Reminders scheduled between startDate and endDate (inclusive, at most 366 days), any status, for the calendar.
     * Actions use the existing endpoints: detail, invoice history, reschedule, cancel, send.
     */
    @GetMapping("/calendar")
    public ResponseEntity<ApiResponse<PagedResponse<ReminderDtos.CalendarItem>>> calendar(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            @RequestParam(required = false) UUID customerId, @RequestParam(required = false) UUID invoiceId,
            @RequestParam(required = false) String status, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "100") int size,
            @RequestParam(defaultValue = "scheduledDate,asc") String sort) {
        return ResponseEntity.ok(ApiResponse.success("Calendar reminders retrieved successfully",
                service.calendar(startDate, endDate, customerId, invoiceId, status, page, size, sort)));
    }

    /** Status counts for the same range (and optional customer) as the calendar. */
    @GetMapping("/calendar/summary")
    public ResponseEntity<ApiResponse<ReminderDtos.CalendarSummary>> calendarSummary(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            @RequestParam(required = false) UUID customerId) {
        return ResponseEntity.ok(ApiResponse.success("Calendar summary retrieved successfully",
                service.calendarSummary(startDate, endDate, customerId)));
    }

    @GetMapping("/{reminderId}")
    public ResponseEntity<ApiResponse<ReminderDtos.ReminderView>> detail(@PathVariable UUID reminderId) {
        return ResponseEntity.ok(ApiResponse.success("Reminder retrieved.", service.reminder(reminderId)));
    }

    @PostMapping("/schedule")
    public ResponseEntity<ApiResponse<ReminderDtos.ReminderView>> schedule(
            @Valid @RequestBody ReminderDtos.ScheduleRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success("Reminder scheduled.", service.schedule(request)));
    }

    /** Sends now. 200 with status SENT/SIMULATED, FAILED (with reason) or SKIPPED - never a false success. */
    @PostMapping("/send")
    public ResponseEntity<ApiResponse<ReminderDtos.ReminderView>> send(
            @Valid @RequestBody ReminderDtos.SendRequest request) {
        ReminderDtos.ReminderView result = service.sendNow(request);
        return ResponseEntity.ok(ApiResponse.success(message(result), result));
    }

    @PostMapping("/{reminderId}/send")
    public ResponseEntity<ApiResponse<ReminderDtos.ReminderView>> sendExisting(
            @PathVariable UUID reminderId, @RequestParam(required = false) String overrideReason) {
        ReminderDtos.ReminderView result = service.sendExisting(reminderId, overrideReason);
        return ResponseEntity.ok(ApiResponse.success(message(result), result));
    }

    @PutMapping("/{reminderId}/reschedule")
    public ResponseEntity<ApiResponse<ReminderDtos.ReminderView>> reschedule(
            @PathVariable UUID reminderId, @Valid @RequestBody ReminderDtos.RescheduleRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Reminder rescheduled.", service.reschedule(reminderId, request)));
    }

    @PostMapping("/{reminderId}/cancel")
    public ResponseEntity<ApiResponse<ReminderDtos.ReminderView>> cancel(
            @PathVariable UUID reminderId, @Valid @RequestBody ReminderDtos.ReasonRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Reminder cancelled.", service.cancel(reminderId, request.reason())));
    }

    // ------------------------------------------------------------------ escalation

    @GetMapping("/escalations")
    public ResponseEntity<ApiResponse<PagedResponse<ReminderDtos.EscalationView>>> escalations(
            @RequestParam(required = false) String status, @RequestParam(required = false) UUID customerId,
            @RequestParam(required = false) Long assignedTo, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(ApiResponse.success("Escalations retrieved.",
                service.escalations(status, customerId, assignedTo, page, size)));
    }

    @PostMapping("/escalations")
    public ResponseEntity<ApiResponse<ReminderDtos.EscalationView>> escalate(
            @Valid @RequestBody ReminderDtos.EscalateRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success("Invoice escalated.", service.escalateManually(request)));
    }

    @ManagerOnly
    @PostMapping("/escalations/{escalationId}/assign")
    public ResponseEntity<ApiResponse<ReminderDtos.EscalationView>> assign(
            @PathVariable UUID escalationId, @Valid @RequestBody ReminderDtos.AssignRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Escalation assigned.", service.assignEscalation(escalationId, request)));
    }

    @ManagerOnly
    @PostMapping("/escalations/{escalationId}/acknowledge")
    public ResponseEntity<ApiResponse<ReminderDtos.EscalationView>> acknowledge(@PathVariable UUID escalationId) {
        return ResponseEntity.ok(ApiResponse.success("Escalation acknowledged.", service.acknowledgeEscalation(escalationId)));
    }

    @ManagerOnly
    @PostMapping("/escalations/{escalationId}/resolve")
    public ResponseEntity<ApiResponse<ReminderDtos.EscalationView>> resolve(
            @PathVariable UUID escalationId, @Valid @RequestBody ReminderDtos.ResolveRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Escalation resolved.",
                service.resolveEscalation(escalationId, request.resolutionNote())));
    }

    // ------------------------------------------------------------------ operations

    /** Runs the reminder scheduler once now (same work as the scheduled job). */
    @ManagerOnly
    @PostMapping("/run")
    public ResponseEntity<ApiResponse<ReminderDtos.RunResult>> run() {
        return ResponseEntity.ok(ApiResponse.success("Reminder run completed.", service.runOnce()));
    }

    private static String message(ReminderDtos.ReminderView r) {
        return switch (r.status()) {
            case SENT -> "Reminder accepted by the mail provider.";
            case SIMULATED -> "Reminder delivery simulated (local-demo); nothing was sent.";
            case FAILED -> "The reminder could not be sent: " + r.failureReason();
            case SKIPPED -> "The reminder was not sent: the invoice is no longer eligible (" + r.skipReason() + ").";
            default -> "Reminder " + r.status() + ".";
        };
    }
}
