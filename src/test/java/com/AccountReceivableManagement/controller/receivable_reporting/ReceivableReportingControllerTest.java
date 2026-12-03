package com.AccountReceivableManagement.controller.receivable_reporting;

import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.security.AnyFinanceRole;
import com.AccountReceivableManagement.service_Imple.receivable_reporting.ReceivableReportingService;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** API contract of the reporting controllers: finance-only access and clean 400s for malformed parameters. */
class ReceivableReportingControllerTest {

    @Test
    void bothReportingControllers_areRestrictedToTheFinanceRoles() {
        assertThat(ReceivableAgingController.class.isAnnotationPresent(AnyFinanceRole.class)).isTrue();
        assertThat(CustomerLedgerController.class.isAnnotationPresent(AnyFinanceRole.class)).isTrue();
    }

    @Test
    void malformedDateOrCustomerId_isABadRequestNamingTheParameter() throws Exception {
        MockMvc mvc = MockMvcBuilders.standaloneSetup(
                        new ReceivableAgingController(mock(ReceivableReportingService.class)),
                        new CustomerLedgerController(mock(ReceivableReportingService.class)))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        mvc.perform(get("/api/v1/receivables/aging/summary").param("asOfDate", "15-01-2027"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("Invalid asOfDate: expected a LocalDate (expected yyyy-MM-dd)."));
        mvc.perform(get("/api/v1/customer-ledger/not-a-uuid"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Invalid customerId: expected a UUID."));
    }
}
