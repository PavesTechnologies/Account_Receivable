package com.AccountReceivableManagement.integration_mysql;

import com.AccountReceivableManagement.service_Imple.tax_compliance.TaxComplianceIntegrationTest;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Every GST / TDS / LUT / adjustment scenario of {@link TaxComplianceIntegrationTest}, on real MySQL, against the
 * schema built by the V28 / V29 scripts ({@code TaxComplianceMigrationMySqlTest}, run first) - Hibernate only
 * VALIDATES it, so a script that disagrees with the mapping fails here too. Opt-in, loopback only, like that test.
 */
@EnabledIfSystemProperty(named = "ar.it.mysql.url", matches = ".+")
@DataJpaTest(properties = {
        "spring.jpa.database-platform=org.hibernate.dialect.MySQLDialect",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.flyway.enabled=false"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class TaxComplianceMySqlIntegrationTest extends TaxComplianceIntegrationTest {

    @DynamicPropertySource
    static void mysql(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url",
                () -> TaxComplianceMigrationMySqlTest.requireLoopback(System.getProperty("ar.it.mysql.url")));
        registry.add("spring.datasource.username", () -> System.getProperty("ar.it.mysql.username", "root"));
        registry.add("spring.datasource.password", () -> System.getProperty("ar.it.mysql.password", ""));
        registry.add("spring.datasource.driver-class-name", () -> "com.mysql.cj.jdbc.Driver");
    }
}
