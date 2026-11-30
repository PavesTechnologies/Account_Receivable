package com.AccountReceivableManagement.integration_mysql;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * G-27 guard (no database needed): Flyway can only manage the migration
 * history if versions are unique and contiguous, and scripts from V12 on -
 * the ones Flyway will actually execute after an environment is baselined -
 * must be additive: they never remove or rewrite existing data.
 */
class MigrationScriptsTest {

    /**
     * {@code V<major>__name.sql}, or {@code V<major>_<minor>__name.sql} where one release
     * added more than one script. Flyway reads the underscore in the version as a dot, so
     * {@code V8_2} is version 8.2 - distinct from 8.1, and still ordered inside major 8.
     * Several scripts therefore share a release without colliding, and the baseline a DBA
     * verified ("V1..V11 applied by hand", see application.properties) keeps its meaning.
     */
    private static final Pattern NAME = Pattern.compile("V(\\d+)(?:_(\\d+))?__[a-z0-9_]+\\.sql");

    /** First version Flyway executes on a database baselined at V11. */
    private static final int FIRST_MANAGED_VERSION = 12;

    private static final Pattern DESTRUCTIVE = Pattern.compile(
            "\\b(DROP\\s+(TABLE|COLUMN|INDEX)|DELETE\\s+FROM|TRUNCATE|UPDATE\\s+\\w+\\s+SET|RENAME)\\b");

    /**
     * {@code MODIFY COLUMN} is handled separately from {@link #DESTRUCTIVE} rather than banned
     * outright, because one use of it is unavoidable and loses nothing: widening a native MySQL
     * {@code ENUM} to a string type. An ENUM column rejects any value the Java enum gains later
     * and {@code ddl-auto=update} never alters it, so the conversion is the only way to add a
     * constant to an existing database - and every existing row survives it unchanged.
     *
     * <p>Any other {@code MODIFY COLUMN} - narrowing a string back to an ENUM, changing a numeric
     * or temporal type, shortening a column - can lose or reject data and is still rejected.</p>
     */
    private static final Pattern MODIFY_COLUMN = Pattern.compile("\\bMODIFY\\s+COLUMN\\b");

    /** The first column type named after {@code MODIFY COLUMN} decides whether it widens. */
    private static final Pattern COLUMN_TYPE = Pattern.compile(
            "\\b(VARCHAR|TEXT|TINYTEXT|MEDIUMTEXT|LONGTEXT|ENUM|CHAR|JSON|BLOB"
                    + "|TINYINT|SMALLINT|MEDIUMINT|BIGINT|INT|DECIMAL|NUMERIC|FLOAT|DOUBLE"
                    + "|DATETIME|TIMESTAMP|DATE|TIME|YEAR)\\b");

    private static final java.util.Set<String> WIDENED_TO =
            java.util.Set.of("VARCHAR", "TEXT", "TINYTEXT", "MEDIUMTEXT", "LONGTEXT");

    /** A Flyway version, ordered as Flyway orders it: by major, then by minor. */
    private record Version(int major, int minor) implements Comparable<Version> {
        @Override
        public int compareTo(Version other) {
            return major != other.major
                    ? Integer.compare(major, other.major)
                    : Integer.compare(minor, other.minor);
        }

        @Override
        public String toString() {
            return minor == 0 ? "V" + major : "V" + major + "_" + minor;
        }
    }

    private static TreeMap<Version, Resource> scripts() throws IOException {
        TreeMap<Version, Resource> byVersion = new TreeMap<>();
        for (Resource resource : new PathMatchingResourcePatternResolver()
                .getResources("classpath:db/migration/*.sql")) {
            Matcher name = NAME.matcher(resource.getFilename());
            assertThat(name.matches()).as("Flyway name: " + resource.getFilename()).isTrue();
            Version version = new Version(Integer.parseInt(name.group(1)),
                    name.group(2) == null ? 0 : Integer.parseInt(name.group(2)));
            Resource previous = byVersion.put(version, resource);
            assertThat(previous).as("duplicate version " + version).isNull();
        }
        return byVersion;
    }

    @Test
    void versionsAreUniqueAndContiguous() throws IOException {
        // Uniqueness is asserted in scripts(). Contiguity is a property of the release
        // numbers: every major from 1 upwards is present, with no gap left by a lost script.
        // How many scripts a major holds is not constrained.
        List<Integer> majors = new ArrayList<>(scripts().keySet().stream()
                .map(Version::major).distinct().toList());
        assertThat(majors).isNotEmpty();
        for (int i = 0; i < majors.size(); i++) {
            assertThat(majors.get(i)).isEqualTo(i + 1);
        }
    }

    /** The script's executable SQL: comment lines removed, upper-cased for matching. */
    private static String statementsOf(Resource script) throws IOException {
        String sql = new String(script.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return sql.lines().filter(line -> !line.trim().startsWith("--"))
                .reduce("", (a, b) -> a + "\n" + b).toUpperCase(Locale.ROOT);
    }

    /**
     * Every {@code MODIFY COLUMN} in {@code statements} whose target type is not a widening to a
     * string type - i.e. the ones that can still lose or reject data.
     */
    private static List<String> nonWideningColumnChanges(String statements) {
        List<String> offending = new ArrayList<>();
        Matcher modify = MODIFY_COLUMN.matcher(statements);
        while (modify.find()) {
            String tail = statements.substring(modify.end(),
                    Math.min(statements.length(), modify.end() + 160));
            Matcher type = COLUMN_TYPE.matcher(tail);
            if (!type.find() || !WIDENED_TO.contains(type.group(1))) {
                offending.add(("MODIFY COLUMN" + tail).lines().findFirst().orElse("").trim());
            }
        }
        return offending;
    }

    /**
     * The widening exemption is narrow on purpose. Without this, relaxing the rule for the
     * ENUM-to-VARCHAR scripts would quietly stop catching every other column change too.
     */
    @Test
    void theModifyColumnExemptionCoversWideningOnly() {
        assertThat(nonWideningColumnChanges(
                "ALTER TABLE CDC_INBOX MODIFY COLUMN `STATUS` VARCHAR(20) NOT NULL;"))
                .as("ENUM widened to VARCHAR is the allowed case").isEmpty();
        assertThat(nonWideningColumnChanges(
                "SET @DDL = CONCAT('ALTER TABLE `', V_DB, '`.`CDC_INBOX` MODIFY COLUMN `STATUS` VARCHAR(20)',"
                        + " ' CHARACTER SET ', V_CHARSET);"))
                .as("the same conversion built as dynamic SQL").isEmpty();

        assertThat(nonWideningColumnChanges(
                "ALTER TABLE CDC_INBOX MODIFY COLUMN STATUS ENUM('PENDING','FAILED') NOT NULL;"))
                .as("narrowing a string back to an ENUM can reject existing rows").isNotEmpty();
        assertThat(nonWideningColumnChanges(
                "ALTER TABLE INVOICE MODIFY COLUMN AMOUNT DECIMAL(10,2) NOT NULL;"))
                .as("changing a numeric type can lose precision").isNotEmpty();
        assertThat(nonWideningColumnChanges(
                "ALTER TABLE INVOICE MODIFY COLUMN CREATED_AT DATE NOT NULL;"))
                .as("changing a temporal type can lose the time part").isNotEmpty();
        assertThat(nonWideningColumnChanges("ALTER TABLE T MODIFY COLUMN C;"))
                .as("an unrecognised target type is never assumed safe").isNotEmpty();
    }

    @Test
    void flywayManagedScripts_areAdditive() throws IOException {
        for (var entry : scripts().tailMap(new Version(FIRST_MANAGED_VERSION, 0)).entrySet()) {
            String statements = statementsOf(entry.getValue());
            assertThat(DESTRUCTIVE.matcher(statements).find())
                    .as(entry.getKey() + " must be additive").isFalse();
            assertThat(nonWideningColumnChanges(statements))
                    .as(entry.getKey() + " may only MODIFY COLUMN to widen an ENUM to a string type")
                    .isEmpty();
        }
    }
}
