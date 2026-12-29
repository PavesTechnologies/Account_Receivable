package com.AccountReceivableManagement.controller.payment;

import com.AccountReceivableManagement.dto.centralizeddto.PagedResponse;
import com.AccountReceivableManagement.dto.payment.PaymentDtos;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.security.AnyFinanceRole;
import com.AccountReceivableManagement.service_Imple.payment.PaymentService;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Backward compatibility of GET /api/v1/payments/unapplied and the applicationState parameter of GET /payments. */
class UnappliedPaymentsControllerTest {

    private final PaymentService service = mock(PaymentService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(
                    new PaymentController(service))
            .setControllerAdvice(new GlobalExceptionHandler()).build();

    @Test
    void clientIdWithoutPaging_returnsTheLegacyList() throws Exception {
        UUID client = UUID.randomUUID();
        when(service.unapplied(client)).thenReturn(List.of());

        mvc.perform(get("/api/v1/payments/unapplied").param("clientId", client.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isArray());
        verify(service).unapplied(client);
        verify(service, never()).unappliedPayments(any(), anyInt(), anyInt());
    }

    @Test
    void noClientId_orPaging_returnsThePagedShapeWithCurrencyTotals() throws Exception {
        PaymentDtos.UnappliedPayments result = new PaymentDtos.UnappliedPayments(PagedResponse.empty(0, 20),
                List.of(new PaymentDtos.UnappliedCurrencyTotal("INR", 2, new BigDecimal("75.00"))));
        when(service.unappliedPayments(any(), anyInt(), anyInt())).thenReturn(result);

        mvc.perform(get("/api/v1/payments/unapplied"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.payments.content").isArray())
                .andExpect(jsonPath("$.data.totalsByCurrency[0].currency").value("INR"));
        verify(service).unappliedPayments(isNull(), eq(0), eq(20));

        UUID client = UUID.randomUUID();
        mvc.perform(get("/api/v1/payments/unapplied").param("clientId", client.toString()).param("size", "5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalsByCurrency").isArray());
        verify(service).unappliedPayments(eq(client), eq(0), eq(5));
    }

    @Test
    void applicationState_isPassedThrough_andAnUnknownValueIs400() throws Exception {
        mvc.perform(get("/api/v1/payments").param("applicationState", "PARTIALLY_APPLIED")).andExpect(status().isOk());
        verify(service).list(isNull(), isNull(), eq(PaymentDtos.ApplicationState.PARTIALLY_APPLIED), eq(50));
        mvc.perform(get("/api/v1/payments").param("applicationState", "SOMETIMES")).andExpect(status().isBadRequest());
    }

    @Test
    void accessIsUnchanged_anyFinanceRole() throws Exception {
        assertThat(PaymentController.class.getMethod("unapplied", UUID.class, Integer.class, Integer.class)
                .isAnnotationPresent(AnyFinanceRole.class)).isTrue();
    }
}
