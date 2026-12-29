package com.AccountReceivableManagement.controller.receivable;

import com.AccountReceivableManagement.cdc.serialization.JacksonConfig;
import com.AccountReceivableManagement.dto.receivable.ReceivableAdjustmentDtos;
import com.AccountReceivableManagement.entity_enums.receivable.ReceivableAdjustmentStatus;
import com.AccountReceivableManagement.entity_enums.receivable.ReceivableAdjustmentType;
import com.AccountReceivableManagement.service_Imple.receivable.ReceivableAdjustmentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * JSON contract the Credit Note approval modal relies on: every adjustment the API returns carries
 * {@code adjustmentId}, and approval takes the id in the path with an optional {@code {"comment": ...}} body.
 */
class ReceivableAdjustmentControllerContractTest {

    private static final UUID ID = UUID.fromString("818796d5-00d7-4a6f-9e53-561257274b31");

    private ReceivableAdjustmentService service;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        service = mock(ReceivableAdjustmentService.class);
        mvc = MockMvcBuilders.standaloneSetup(new ReceivableAdjustmentController(service))
                .setMessageConverters(new MappingJackson2HttpMessageConverter(new JacksonConfig().objectMapper()))
                .build();
    }

    @Test
    void pendingListCarriesAdjustmentId() throws Exception {
        when(service.list(null, null, ReceivableAdjustmentType.CREDIT_NOTE, ReceivableAdjustmentStatus.PENDING_APPROVAL))
                .thenReturn(List.of(view(ReceivableAdjustmentStatus.PENDING_APPROVAL, null)));

        mvc.perform(get("/api/v1/receivable-adjustments")
                        .param("type", "CREDIT_NOTE").param("status", "PENDING_APPROVAL"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data[0].adjustmentId").value(ID.toString()))
                .andExpect(jsonPath("$.data[0].status").value("PENDING_APPROVAL"));
    }

    @Test
    void detailCarriesAdjustmentId() throws Exception {
        when(service.get(ID)).thenReturn(view(ReceivableAdjustmentStatus.PENDING_APPROVAL, null));

        mvc.perform(get("/api/v1/receivable-adjustments/{id}", ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.adjustmentId").value(ID.toString()))
                .andExpect(jsonPath("$.data.adjustmentNumber").value("CN-INV-1-1"));
    }

    @Test
    void approveWithCommentUsesPathIdAndReturnsApprovedNote() throws Exception {
        when(service.approve(eq(ID), eq("Checked against PO")))
                .thenReturn(view(ReceivableAdjustmentStatus.APPROVED, "Checked against PO"));

        mvc.perform(post("/api/v1/receivable-adjustments/{id}/approve", ID)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"comment\":\"Checked against PO\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.adjustmentId").value(ID.toString()))
                .andExpect(jsonPath("$.data.status").value("APPROVED"))
                .andExpect(jsonPath("$.data.approvalComment").value("Checked against PO"));
    }

    @Test
    void approveWithoutBodyIsAccepted() throws Exception {
        when(service.approve(eq(ID), isNull())).thenReturn(view(ReceivableAdjustmentStatus.APPROVED, null));

        mvc.perform(post("/api/v1/receivable-adjustments/{id}/approve", ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("APPROVED"));
        verify(service).approve(ID, null);
    }

    @Test
    void approveWithoutIdInPathIsNotRouted() throws Exception {
        // what a modal that lost its selected note would call: /null/approve
        mvc.perform(post("/api/v1/receivable-adjustments/null/approve")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        verify(service, org.mockito.Mockito.never()).approve(any(), any());
    }

    private static ReceivableAdjustmentDtos.AdjustmentView view(ReceivableAdjustmentStatus status, String comment) {
        boolean approved = status == ReceivableAdjustmentStatus.APPROVED;
        return new ReceivableAdjustmentDtos.AdjustmentView(ID, "CN-INV-1-1", ReceivableAdjustmentType.CREDIT_NOTE,
                UUID.randomUUID(), "INV-1", UUID.randomUUID(), "Client", "USD", LocalDate.of(2026, 12, 29), "Rate change",
                new BigDecimal("1000.00"), BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("180.00"), BigDecimal.ZERO,
                new BigDecimal("180.00"), new BigDecimal("1180.00"), "INVOICE_TAX_SNAPSHOT", status, "maker",
                LocalDateTime.of(2026, 12, 29, 12, 43), approved ? "manager" : null,
                approved ? LocalDateTime.of(2026, 12, 29, 13, 0) : null, comment, null, null, null, null, null, null,
                new BigDecimal("0.00"));
    }
}
