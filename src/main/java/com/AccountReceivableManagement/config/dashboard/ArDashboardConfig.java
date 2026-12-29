package com.AccountReceivableManagement.config.dashboard;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties({ArDashboardProperties.class, FinanceOverviewProperties.class})
public class ArDashboardConfig {
}
