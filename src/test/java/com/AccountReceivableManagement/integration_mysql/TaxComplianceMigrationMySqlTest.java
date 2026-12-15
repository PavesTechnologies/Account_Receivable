package com.AccountReceivableManagement.integration_mysql;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;
import java.net.URI;
import java.sql.Connection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V28 / V29 (GST, TDS, LUT, adjustments) executed on a real MySQL server and compared with the Hibernate mapping.
 * <ol>
 *   <li>Hibernate creates the whole AR schema ({@code ddl-auto=create}); the definition of every column V28 / V29
 *       create is recorded (type, length, precision, nullability).</li>
 *   <li>Those tables and columns are dropped and the real V28 and V29 scripts are executed.</li>
 *   <li>The scripted definitions must equal the mapped ones; keys, indexes and CHECK constraints must exist.</li>
 * </ol>
 * The database is left migrated by the scripts, for {@code TaxComplianceMySqlIntegrationTest} (run next, with
 * {@code ddl-auto=validate}). Opt-in: runs only with {@code -Dar.it.mysql.url=jdbc:mysql://127.0.0.1:<port>/<db>}
 * pointing at a throwaway loopback server - never a shared database (a non-loopback host fails the test).
 */
@EnabledIfSystemProperty(named = "ar.it.mysql.url", matches = ".+")
@DataJpaTest(properties = {
        "spring.jpa.database-platform=org.hibernate.dialect.MySQLDialect",
        "spring.jpa.hibernate.ddl-auto=create",
        "spring.flyway.enabled=false"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class TaxComplianceMigrationMySqlTest {

    static final List<String> V28_TABLES = List.of("tds_section_configuration", "company_gst_registration",
            "sac_code_master", "gst_rate_configuration", "lut_registration", "customer_tax_profile", "tax_document",
            "tax_audit_event", "invoice_tax_snapshot", "invoice_expected_tds", "customer_tds_deduction",
            "customer_tds_certificate", "form26as_import", "form26as_entry", "gst_return_period");
    static final String V29_TABLE = "receivable_adjustment";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> requireLoopback(System.getProperty("ar.it.mysql.url")));
        registry.add("spring.datasource.username", () -> System.getProperty("ar.it.mysql.username", "root"));
        registry.add("spring.datasource.password", () -> System.getProperty("ar.it.mysql.password", ""));
        registry.add("spring.datasource.driver-class-name", () -> "com.mysql.cj.jdbc.Driver");
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "1");
    }

    static String requireLoopback(String url) {
        String host = URI.create(url.substring("jdbc:".length())).getHost();
        if (!"127.0.0.1".equals(host) && !"localhost".equals(host)) {
            throw new IllegalStateException("Refusing to run against non-loopback host " + host);
        }
        return url;
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private DataSource dataSource;

    private static Map<String, Map<String, String>> mapped;

    private Map<String, Map<String, String>> columns(List<String> tables) {
        Map<String, Map<String, String>> result = new LinkedHashMap<>();
        for (String table : tables) {
            Map<String, String> cols = new LinkedHashMap<>();
            jdbc.query("SELECT column_name, column_type, is_nullable FROM information_schema.columns "
                            + "WHERE table_schema = DATABASE() AND table_name = ? ORDER BY column_name",
                    rs -> {
                        cols.put(rs.getString(1), rs.getString(2) + (rs.getString(3).equals("YES") ? " NULL" : " NOT NULL"));
                    }, table);
            result.put(table, cols);
        }
        return result;
    }

    private Map<String, String> v29Columns() {
        Map<String, String> cols = new LinkedHashMap<>();
        jdbc.query("SELECT CONCAT(table_name, '.', column_name), column_type, is_nullable FROM information_schema.columns "
                        + "WHERE table_schema = DATABASE() AND ((table_name = 'billing_configuration' AND column_name = 'sac_code') "
                        + "OR (table_name = 'billing_configuration_snapshot' AND column_name = 'previous_sac_code') "
                        + "OR (table_name = 'invoice_tax_snapshot' AND (column_name LIKE '%\\_inr' OR column_name LIKE 'exchange\\_rate%'))) "
                        + "ORDER BY 1",
                rs -> {
                    cols.put(rs.getString(1), rs.getString(2) + (rs.getString(3).equals("YES") ? " NULL" : " NOT NULL"));
                });
        return cols;
    }

    private static Map<String, String> mappedV29;

    @Test
    @Order(1)
    void serverIsMySql80() {
        String version = jdbc.queryForObject("SELECT VERSION()", String.class);
        System.out.println("[V28/V29] MySQL server version: " + version);
        assertThat(version).startsWith("8.0");
    }

    @Test
    @Order(2)
    void scriptsCreateExactlyWhatTheEntitiesMap() throws Exception {
        List<String> all = new java.util.ArrayList<>(V28_TABLES);
        all.add(V29_TABLE);
        mapped = columns(all);
        mappedV29 = v29Columns();
        assertThat(mapped.values()).allSatisfy(c -> assertThat(c).as("Hibernate created the table").isNotEmpty());

        // simulate the pre-V28 database: none of the objects V28 / V29 create
        jdbc.execute("SET FOREIGN_KEY_CHECKS = 0");
        for (String table : all) {
            jdbc.execute("DROP TABLE " + table);
        }
        jdbc.execute("ALTER TABLE billing_configuration DROP COLUMN sac_code");
        jdbc.execute("ALTER TABLE billing_configuration_snapshot DROP COLUMN previous_sac_code");
        jdbc.execute("SET FOREIGN_KEY_CHECKS = 1");

        try (Connection connection = dataSource.getConnection()) {
            ScriptUtils.executeSqlScript(connection, new ClassPathResource("db/migration/V28__gst_tds_lut_tax_compliance.sql"));
            ScriptUtils.executeSqlScript(connection,
                    new ClassPathResource("db/migration/V29__project_sac_fx_gst_receivable_adjustments.sql"));
        }

        Map<String, Map<String, String>> scripted = columns(all);
        for (String table : all) {
            assertThat(scripted.get(table)).as("columns of " + table + " (script vs entity mapping)")
                    .containsExactlyInAnyOrderEntriesOf(mapped.get(table));
        }
        assertThat(v29Columns()).as("V29 columns added to existing tables").containsExactlyInAnyOrderEntriesOf(mappedV29);
        System.out.println("[V28/V29] " + all.size() + " tables and " + mappedV29.size()
                + " added columns match the entity mapping on MySQL");
    }

    @Test
    @Order(3)
    void keysIndexesAndChecksExist() {
        Map<String, String> unique = Map.ofEntries(
                Map.entry("customer_tds_deduction", "uk_customer_tds_active"),
                Map.entry("invoice_tax_snapshot", "uk_invoice_tax_snapshot_invoice"),
                Map.entry("invoice_expected_tds", "uk_invoice_expected_tds_invoice"),
                Map.entry("customer_tds_certificate", "uk_tds_certificate_number"),
                Map.entry("form26as_import", "uk_form26as_import_checksum"),
                Map.entry("gst_return_period", "uk_gst_return_period"),
                Map.entry("lut_registration", "uk_lut_reference"),
                Map.entry("sac_code_master", "uk_sac_code"),
                Map.entry("receivable_adjustment", "uk_receivable_adjustment_number"));
        unique.forEach((table, key) -> assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.statistics "
                        + "WHERE table_schema = DATABASE() AND table_name = ? AND index_name = ? AND non_unique = 0",
                Integer.class, table, key)).as(table + "." + key).isPositive());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema = DATABASE() "
                        + "AND table_name = 'customer_tds_deduction' AND index_name = 'uk_customer_tds_idempotency' AND non_unique = 0",
                Integer.class)).isPositive();
        for (String index : List.of("idx_customer_tds_effective", "idx_customer_tds_client_fy", "idx_customer_tds_recon")) {
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema = DATABASE() "
                    + "AND table_name = 'customer_tds_deduction' AND index_name = ?", Integer.class, index)).as(index).isPositive();
        }
        assertThat(jdbc.queryForList("SELECT constraint_name FROM information_schema.check_constraints "
                + "WHERE constraint_schema = DATABASE()", String.class))
                .contains("chk_customer_tds_amounts", "chk_receivable_adjustment_amounts");
        List<String> foreignKeys = jdbc.queryForList("SELECT constraint_name FROM information_schema.referential_constraints "
                + "WHERE constraint_schema = DATABASE() AND constraint_name LIKE 'fk\\_%' AND table_name IN ("
                + "'customer_tds_deduction', 'invoice_tax_snapshot', 'invoice_expected_tds', 'receivable_adjustment', "
                + "'lut_registration', 'form26as_entry', 'gst_return_period') ORDER BY 1", String.class);
        System.out.println("[V28/V29] foreign keys on the new tables: " + foreignKeys);
        assertThat(foreignKeys).containsExactlyInAnyOrder("fk_customer_tds_allocation", "fk_customer_tds_certificate",
                "fk_customer_tds_invoice", "fk_customer_tds_payment", "fk_customer_tds_receivable",
                "fk_customer_tds_section", "fk_form26as_entry_import", "fk_gst_return_period_registration",
                "fk_invoice_expected_tds_invoice", "fk_invoice_tax_snapshot_original",
                "fk_invoice_tax_snapshot_registration", "fk_lut_gst_registration", "fk_receivable_adjustment_invoice",
                "fk_receivable_adjustment_receivable");
        List<String> engines = jdbc.queryForList("SELECT DISTINCT engine FROM information_schema.tables "
                + "WHERE table_schema = DATABASE() AND table_name IN ('customer_tds_deduction', 'receivable_adjustment')", String.class);
        assertThat(engines).containsExactly("InnoDB");
    }

    @Test
    @Order(4)
    void foreignKeysAndCheckConstraintsAreEnforced() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.update("INSERT INTO form26as_entry "
                        + "(form26as_entry_id, form26as_import_id, line_number, status) "
                        + "VALUES (UUID_TO_BIN(UUID()), UUID_TO_BIN(UUID()), 1, 'UNMATCHED')"))
                .as("an entry of an import that does not exist is refused").hasMessageContaining("fk_form26as_entry_import");
        jdbc.execute("SET SESSION FOREIGN_KEY_CHECKS = 0");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO customer_tds_deduction (tds_deduction_id, invoice_id, receivable_id, client_id, currency_code, "
                        + "tds_section_id, section_code, tds_rate, base_amount, deducted_amount, deduction_date, customer_tan, "
                        + "financial_year, quarter, status, reconciliation_status, recorded_at) VALUES "
                        + "(UUID_TO_BIN(UUID()), UUID_TO_BIN(UUID()), UUID_TO_BIN(UUID()), UUID_TO_BIN(UUID()), 'INR', "
                        + "UUID_TO_BIN(UUID()), '194J', 10, 100, 200, CURDATE(), 'SYNZ00001Z', '2026-27', 'Q3', 'ACTIVE', "
                        + "'DEDUCTED_BY_CUSTOMER', NOW(6))"))
                .as("TDS above its base is refused by MySQL").hasMessageContaining("chk_customer_tds_amounts");
        jdbc.execute("SET SESSION FOREIGN_KEY_CHECKS = 1");
    }
}
