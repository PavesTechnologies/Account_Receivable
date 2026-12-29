package com.AccountReceivableManagement.controller.projectbilling_config;

import com.AccountReceivableManagement.dto.centralizeddto.PagedResponse;
import com.AccountReceivableManagement.dto.projectbilling_config.BillingConfigurationSummaryDto;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.ApprovalStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingConfigurationStatus;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.service_interface.projectbilling_config.BillingConfigurationService;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * GET /api/billing-configurations/overview - the JSON shape the Billing Setup
 * table binds to.
 *
 * <p>Specifically that {@code invoiceSentToClient} is on every row. The flag is
 * the one the table disables its Deactivate action from, and it is set on the
 * DTO by the service rather than projected by the query, so a serialization
 * rule that dropped it - or a DTO constructor that never filled it - would be
 * invisible to the service's own tests and show up only as an action the user
 * can press and the server then refuses.</p>
 */
@ExtendWith(MockitoExtension.class)
class BillingConfigurationOverviewControllerTest {

    private static final String OVERVIEW = "/api/billing-configurations/overview";
    private static final UUID INVOICED_ID = UUID.fromString("3b02b4ba-77e4-4c8f-a5e5-ed618b3ececd");
    private static final UUID UNTOUCHED_ID = UUID.fromString("0cee0073-f8ed-4c6b-9c12-da37187c1609");

    @Mock private BillingConfigurationService billingConfigurationService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(
                        new BillingConfigurationController(billingConfigurationService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(Jackson2ObjectMapperBuilder.json()
                        .featuresToDisable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS).build()))
                .build();
    }

    private static BillingConfigurationSummaryDto row(UUID id, boolean invoiceSentToClient) {
        return BillingConfigurationSummaryDto.builder()
                .billingConfigurationId(id)
                .clientName("Aditya Teja")
                .projectName("Final Check")
                .projectCode("FC-748")
                .billingTypeName("Milestone Plan")
                .billingFrequencyName("One-Time")
                .approvalStatus(ApprovalStatus.APPROVED)
                .billingStatus(BillingConfigurationStatus.ACTIVE)
                .expenseBillingEligible(false)
                .invoiceSentToClient(invoiceSentToClient)
                .build();
    }

    @Test
    void overviewRowsCarryTheInvoiceSentToClientFlag() throws Exception {
        when(billingConfigurationService.getBillingConfigurationOverview(any(), anyInt(), anyInt()))
                .thenReturn(PagedResponse.<BillingConfigurationSummaryDto>builder()
                        .content(List.of(row(INVOICED_ID, true), row(UNTOUCHED_ID, false)))
                        .page(0).size(10).totalElements(2).totalPages(1).first(true).last(true)
                        .build());

        mockMvc.perform(get(OVERVIEW).param("page", "0").param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].billingConfigurationId")
                        .value(INVOICED_ID.toString()))
                .andExpect(jsonPath("$.data.content[0].invoiceSentToClient").value(true))
                // false has to be present, not omitted: the table reads the flag
                // to decide whether the action is available at all.
                .andExpect(jsonPath("$.data.content[1].invoiceSentToClient").value(false));
    }
}
