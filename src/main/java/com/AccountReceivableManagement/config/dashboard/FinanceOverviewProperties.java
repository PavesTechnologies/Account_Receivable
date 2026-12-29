package com.AccountReceivableManagement.config.dashboard;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Tunables for the Financial Overview's AR section ({@code ar.finance-overview.*}).
 * Every value has a default here, so no property needs to be set.
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "ar.finance-overview")
public class FinanceOverviewProperties {

    /**
     * The one currency this dashboard reports in, because the Financial
     * Overview adds AR, AP and expense figures together.
     *
     * <p>Documents billed in anything else are converted into it at the rate
     * approved for the document's own date. A document whose date has no
     * approved rate is left out and said so in the payload's notes - it is not
     * valued at 1:1. Keep this in step with {@code ar.exchange-rate.reporting-currency}:
     * the rates the dashboard needs are the ones whose target is this currency.
     */
    private String baseCurrency = "INR";

    /** Items on the "needs attention" list, per kind. */
    private int attentionLimit = 8;

    /** Customers listed in the breakdown table, largest outstanding first. */
    private int customerLimit = 50;

    /** How far back a settled invoice may be and still count towards days-to-pay. */
    private int daysToPayWindowDays = 365;

    /** Calendar months the trend chart shows by default, including the selected period. */
    private int trendMinMonths = 6;

    /** Longest period a caller may request, to keep the balance rebuild bounded. */
    private int maxRangeDays = 1100;
}
