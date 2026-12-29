package com.AccountReceivableManagement.controller.collections;

import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.security.AnyFinanceRole;
import com.AccountReceivableManagement.security.ManagerOnly;
import com.AccountReceivableManagement.service_Imple.collections.PaymentReminderService;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.lang.reflect.Method;
import java.time.LocalDate;
import java.util.UUID;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** API contract: finance-only access, manager-only policy/escalation management, validation before the service. */
class PaymentReminderControllerTest {

    private final PaymentReminderService service = mock(PaymentReminderService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new PaymentReminderController(service))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

    @Test
    void financeOnly_withPolicyEscalationManagementAndRunReservedToFinanceManagers() {
        assertThat(PaymentReminderController.class.isAnnotationPresent(AnyFinanceRole.class)).isTrue();
        Set<String> managerOnly = Arrays.stream(PaymentReminderController.class.getDeclaredMethods())
                .filter(m -> m.isAnnotationPresent(ManagerOnly.class)).map(Method::getName).collect(Collectors.toSet());
        assertThat(managerOnly).containsExactlyInAnyOrder("updatePolicy", "assign", "acknowledge", "resolve", "run");
    }

    @Test
    void invalidBodies_areRejectedBeforeTheService() throws Exception {
        mvc.perform(post("/api/v1/receivables/payment-reminders/send").contentType(MediaType.APPLICATION_JSON)
                .content("{\"invoiceId\":null}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/receivables/payment-reminders/schedule").contentType(MediaType.APPLICATION_JSON)
                .content("{\"invoiceId\":\"9b2f3d8e-2a4c-4d6e-8f10-111213141516\"}")).andExpect(status().isBadRequest());
        mvc.perform(put("/api/v1/receivables/payment-reminders/policy").contentType(MediaType.APPLICATION_JSON)
                .content("{\"automaticEnabled\":true,\"reminderOffsetsDays\":[500]}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/receivables/payment-reminders/9b2f3d8e-2a4c-4d6e-8f10-111213141516/cancel")
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"\"}")).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test
    void calendar_isOpenToBothFinanceRoles_andDelegatesWithDefaults() throws Exception {
        // Class-level @AnyFinanceRole applies; neither calendar endpoint is manager-only (checked above).
        assertThat(PaymentReminderController.class.getMethod("calendar", LocalDate.class, LocalDate.class, UUID.class,
                UUID.class, String.class, int.class, int.class, String.class).isAnnotationPresent(ManagerOnly.class))
                .isFalse();
        mvc.perform(get("/api/v1/receivables/payment-reminders/calendar")
                .param("startDate", "2026-12-01").param("endDate", "2026-12-31")).andExpect(status().isOk());
        verify(service).calendar(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), null, null, null, 0, 100,
                "scheduledDate,asc");

        UUID customer = UUID.fromString("9b2f3d8e-2a4c-4d6e-8f10-111213141516");
        mvc.perform(get("/api/v1/receivables/payment-reminders/calendar/summary")
                .param("startDate", "2026-12-01").param("endDate", "2026-12-31")
                .param("customerId", customer.toString())).andExpect(status().isOk());
        verify(service).calendarSummary(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), customer);
    }

    @Test
    void calendar_malformedDatesAreRejectedBeforeTheService() throws Exception {
        mvc.perform(get("/api/v1/receivables/payment-reminders/calendar")
                .param("startDate", "2026-13-01").param("endDate", "2026-12-31")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/receivables/payment-reminders/calendar/summary")
                .param("startDate", "01/12/2026").param("endDate", "2026-12-31")).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }
}
