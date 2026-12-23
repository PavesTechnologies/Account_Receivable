package com.AccountReceivableManagement.config;

import com.AccountReceivableManagement.config.properties.ExchangeRateProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Registers {@code ar.exchange-rate.*}. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ExchangeRateProperties.class)
public class ExchangeRateConfig {
}
