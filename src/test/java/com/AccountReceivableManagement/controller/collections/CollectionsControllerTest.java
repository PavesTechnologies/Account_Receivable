package com.AccountReceivableManagement.controller.collections;

import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.security.AnyFinanceRole;
import com.AccountReceivableManagement.service_Imple.collections.CustomerFollowUpService;
import com.AccountReceivableManagement.service_Imple.collections.PaymentPromiseService;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** API contract: finance-only access, bean validation of request bodies, 400 for malformed parameters. */
class CollectionsControllerTest {

    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(
                    new PaymentPromiseController(mock(PaymentPromiseService.class)),
                    new CustomerFollowUpController(mock(CustomerFollowUpService.class)))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

    @Test
    void bothControllers_areRestrictedToTheFinanceRoles() {
        assertThat(PaymentPromiseController.class.isAnnotationPresent(AnyFinanceRole.class)).isTrue();
        assertThat(CustomerFollowUpController.class.isAnnotationPresent(AnyFinanceRole.class)).isTrue();
    }

    @Test
    void invalidBodies_areRejectedBeforeTheService() throws Exception {
        mvc.perform(post("/api/v1/receivables/payment-promises").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customerId\":null,\"installments\":[]}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/receivables/customer-follow-ups/9b2f3d8e-2a4c-4d6e-8f10-111213141516/complete")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"outcome\":\"\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/receivables/customer-follow-ups").param("scheduledFrom", "01/12/2026"))
                .andExpect(status().isBadRequest());
    }
}
