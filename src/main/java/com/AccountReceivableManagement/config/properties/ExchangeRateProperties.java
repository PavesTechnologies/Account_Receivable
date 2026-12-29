package com.AccountReceivableManagement.config.properties;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code ar.exchange-rate.*}: how an approved exchange rate is selected for a document date.
 * <p>
 * {@link LookupPolicy#EXACT_DATE} (default) is the behaviour AR has always had: only a rate effective on exactly the
 * document date is used. {@link LookupPolicy#LATEST_ON_OR_BEFORE} uses the most recent APPROVED rate effective on or
 * before the document date (never a later one), but only while it is at most {@code maxStalenessDays} old - a policy
 * Finance / the tax advisor must approve before it is switched on, because it decides which rate GST is reported at.
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "ar.exchange-rate")
public class ExchangeRateProperties {

    public enum LookupPolicy {
        EXACT_DATE, LATEST_ON_OR_BEFORE
    }

    private LookupPolicy lookupPolicy = LookupPolicy.EXACT_DATE;

    /** Oldest acceptable rate under LATEST_ON_OR_BEFORE, in days before the document date (weekend / holiday cover). */
    private int maxStalenessDays = 4;

    /** The currency GST (and every statutory report) is expressed in. */
    private String reportingCurrency = "INR";
}
