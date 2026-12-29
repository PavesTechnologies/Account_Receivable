package com.AccountReceivableManagement.config;

import com.AccountReceivableManagement.config.properties.TaxComplianceProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Registers {@code ar.tax-compliance.*}. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(TaxComplianceProperties.class)
public class TaxComplianceConfig {
}
