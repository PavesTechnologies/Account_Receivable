package com.AccountReceivableManagement.operations;

import com.AccountReceivableManagement.config.properties.OperationsMonitoringProperties;
import com.AccountReceivableManagement.security.OperationsReportAccess;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PropertiesLoaderUtils;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.util.PropertyPlaceholderHelper;

import java.util.Arrays;
import java.util.List;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Phase 7 access configuration: with no environment override, the operations reports (reconciliation included)
 * are open to the Finance Manager only - the default shipped in application.properties (RBAC matrix, D4) - and the
 * existing authority-based mechanism ({@link OperationsReportAccess}) decides.
 */
class OperationsReportAccessDefaultTest {

    /** The value of ar.operations.report-authorities when AR_OPERATIONS_REPORT_AUTHORITIES is not set. */
    private static List<String> shippedDefault() throws Exception {
        Properties props = PropertiesLoaderUtils.loadProperties(new ClassPathResource("application.properties"));
        String raw = props.getProperty("ar.operations.report-authorities");
        String resolved = new PropertyPlaceholderHelper("${", "}", ":", true).replacePlaceholders(raw, name -> null);
        return Arrays.stream(resolved.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    private static boolean granted(List<String> configured, String... authorities) {
        OperationsMonitoringProperties properties = new OperationsMonitoringProperties();
        properties.setReportAuthorities(configured);
        Authentication user = new TestingAuthenticationToken("user", "n/a", authorities);
        return new OperationsReportAccess(properties).check(() -> user, null).isGranted();
    }

    @Test
    void shippedDefault_isTheFinanceManager() throws Exception {
        assertThat(shippedDefault()).containsExactly("ROLE_FINANCE_MANAGER");
    }

    @Test
    void financeManager_isGranted_financeExecutiveAndOthersAreNot() throws Exception {
        List<String> configured = shippedDefault();
        assertThat(granted(configured, "ROLE_FINANCE_MANAGER")).isTrue();
        assertThat(granted(configured, "ROLE_Finance_Manager")).as("UMS spelling, canonicalised").isTrue();
        assertThat(granted(configured, "ROLE_FINANCE_EXECUTIVE")).isFalse();
        assertThat(granted(configured, "ROLE_SALES")).isFalse();
        assertThat(granted(configured)).as("no authority").isFalse();
    }

    @Test
    void anEnvironmentOverride_replacesTheDefault_andEmptyClosesTheReports() {
        assertThat(granted(List.of("ROLE_AR_OPERATIONS"), "ROLE_FINANCE_MANAGER")).isFalse();
        assertThat(granted(List.of("ROLE_AR_OPERATIONS"), "ROLE_AR_OPERATIONS")).isTrue();
        assertThat(granted(List.of(), "ROLE_FINANCE_MANAGER")).isFalse();
    }
}
