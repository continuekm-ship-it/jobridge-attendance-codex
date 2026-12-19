package jp.jobridge.attendance.config.migration;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.BufferedReader;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.UnaryOperator;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;
import jp.jobridge.attendance.config.migration.C05MigrationVerification.Backend;
import jp.jobridge.attendance.config.migration.C05MigrationVerification.Column;
import jp.jobridge.attendance.config.migration.C05MigrationVerification.Constraint;
import jp.jobridge.attendance.config.migration.C05MigrationVerification.History;
import jp.jobridge.attendance.config.migration.C05MigrationVerification.Index;
import jp.jobridge.attendance.config.migration.C05MigrationVerification.IndexPart;
import jp.jobridge.attendance.config.migration.C05MigrationVerification.Rejected;
import jp.jobridge.attendance.config.migration.C05MigrationVerification.Snapshot;
import jp.jobridge.attendance.config.migration.C05MigrationVerification.Table;

class C05MigrationVerificationTests {
    @Test void closedCdItTargetReusesTheVerifiedC05Inventory() {
        var resources = VerifiedMigrationResourceProvider.fromApplicationArtifact();
        var verification = C05MigrationVerification.load(resources, MigrationSafetyValidator.Target.CD_IT);
        assertEquals(15, verification.businessTables().size());
        assertEquals(144, verification.businessColumns().size());
        assertTrue(verification.businessConstraints().stream().filter(c -> c.refSchema() != null)
                .allMatch(c -> "jobridge_attendance_cd_it".equals(c.refSchema())));
    }

    @Test void cdItChecksActualTableQueriesAndAllMetadataAgainstDedicatedSchema() throws SQLException {
        var dedicated = C05MigrationVerification.load(resources, MigrationSafetyValidator.Target.CD_IT);
        var snapshot = fixture(dedicated);
        var queries = new ArrayList<String>();
        BiConsumer<String, List<Object[]>> capture = (sql, data) -> {
            assertFalse(sql.contains("jobridge_attendance_test"));
            assertTrue(sql.contains("jobridge_attendance_cd_it"));
            queries.add(sql);
        };
        dedicated.requireEmpty(source(snapshot, true, capture));
        assertThrows(Rejected.class, () -> dedicated.requireEmpty(source(snapshot, false, capture)));
        dedicated.verify(dedicated.read(source(snapshot, false, capture)));
        assertEquals(3, queries.stream().filter(q -> q.contains("information_schema.TABLES")).count());
        assertEquals(15, queries.stream().filter(q -> q.startsWith("SELECT COUNT(*)")).count());
    }

    private static final String HISTORY = "flyway_schema_history";
    private static final String SCHEMA = "jobridge_attendance_test";
    private static VerifiedMigrationResourceProvider resources;
    private static C05MigrationVerification verifier;

    @BeforeAll
    static void loadDesign() {
        resources = VerifiedMigrationResourceProvider.fromApplicationArtifact();
        verifier = C05MigrationVerification.load(resources);
    }

    @ParameterizedTest
    @ValueSource(strings = {"HOME", "SCHOOL", "HOME_IGNORED", "SCHOOL_SQL_ERROR", "SCHOOL_INDEX_CHANGED"})
    void fixedEnvironmentIndexMetadata(String scenario) throws SQLException {
        boolean school = scenario.startsWith("SCHOOL");
        var env = school ? jp.jobridge.attendance.config.DatabaseEnvironment.SCHOOL
                : jp.jobridge.attendance.config.DatabaseEnvironment.HOME;
        var source = source(fixture(), false, (sql, data) -> {
            if (!sql.contains("information_schema.STATISTICS")) return;
            assertEquals(school, sql.contains("INDEX_COMMENT,'NO' AS IGNORED,"));
            assertEquals(!school, sql.contains("INDEX_COMMENT,IGNORED,"));
            if ("HOME_IGNORED".equals(scenario)) data.getFirst()[6] = "YES";
            if ("SCHOOL_INDEX_CHANGED".equals(scenario)) data.getFirst()[10] = 7;
        });
        if ("SCHOOL_SQL_ERROR".equals(scenario)) {
            var statement = source.getConnection().createStatement();
            doThrow(new SQLException("fixture-detail", "42S22", 1054)).when(statement)
                    .executeQuery(contains("information_schema.STATISTICS"));
        }
        if ("HOME".equals(scenario) || "SCHOOL".equals(scenario)) {
            assertDoesNotThrow(() -> verifier.verify(verifier.read(source, env)));
        } else {
            assertThrows(Rejected.class, () -> verifier.verify(verifier.read(source, env)));
        }
        verify(source.getConnection().createStatement(), times(1)).executeQuery(contains("information_schema.STATISTICS"));
    }

    @Test
    void resumeExistingUsesFullVerificationAndNeverRunsInitialMigration() {
        Backend backend = mock(Backend.class);
        when(backend.snapshot()).thenReturn(fixture());
        when(backend.migrate()).thenReturn(0);
        var run = verifier.new Run(backend);
        assertThrows(Rejected.class, () -> run.resumeExisting(false));
        verifyNoInteractions(backend);
        assertEquals(0, run.resumeExisting(true));
        verify(backend, never()).requireEmpty();
        verify(backend, never()).migrate();
        assertThrows(Rejected.class, () -> run.resumeExisting(true));
        assertThrows(Rejected.class, run::t06);
        assertThrows(Rejected.class, () -> run.t07(false));
        assertEquals(0, run.t07(true));
        var order = inOrder(backend);
        order.verify(backend, times(2)).snapshot();
        order.verify(backend).requireNoPending();
        order.verify(backend).migrate();
        order.verify(backend).snapshot();
        order.verify(backend).validate();
        verifyNoMoreInteractions(backend);
        assertThrows(Rejected.class, () -> run.t07(true));
    }

    @ParameterizedTest
    @ValueSource(strings = {"HISTORY_COUNT", "HISTORY_CHECKSUM", "HISTORY_FAILED", "ROWS", "INDEX",
            "PENDING", "BEFORE_T07", "NONZERO", "AFTER_T07", "VALIDATE"})
    void resumeExistingStopsOnMismatchWithoutRetry(String scenario) {
        Backend backend = mock(Backend.class);
        var s = fixture();
        var history = new ArrayList<>(s.history());
        var rows = new HashMap<>(s.rowCounts());
        var indexes = new ArrayList<>(s.indexes());
        if ("HISTORY_COUNT".equals(scenario)) history.removeLast();
        if ("HISTORY_CHECKSUM".equals(scenario) || "HISTORY_FAILED".equals(scenario)) {
            var h = history.getFirst();
            history.set(0, new History(h.rank(), h.version(), h.description(), h.type(), h.script(),
                    h.checksum() + ("HISTORY_CHECKSUM".equals(scenario) ? 1 : 0), h.installedBy(),
                    h.installedOn(), h.executionTime(), !"HISTORY_FAILED".equals(scenario)));
        }
        if ("ROWS".equals(scenario)) rows.put("users", 1L);
        if ("INDEX".equals(scenario)) indexes.removeFirst();
        when(backend.snapshot()).thenReturn(new Snapshot(s.tables(), s.columns(), s.constraints(), indexes, rows, history));
        if ("PENDING".equals(scenario)) doThrow(new IllegalStateException("pending")).when(backend).requireNoPending();
        if ("BEFORE_T07".equals(scenario)) when(backend.snapshot()).thenReturn(s, changedHistory(s));
        if ("AFTER_T07".equals(scenario)) when(backend.snapshot()).thenReturn(s, s, changedHistory(s));
        if ("NONZERO".equals(scenario)) when(backend.migrate()).thenReturn(1);
        if ("VALIDATE".equals(scenario)) doThrow(new IllegalStateException("validate")).when(backend).validate();
        var run = verifier.new Run(backend);
        if (List.of("PENDING", "BEFORE_T07", "NONZERO", "AFTER_T07", "VALIDATE").contains(scenario)) {
            assertEquals(0, run.resumeExisting(true));
            assertThrows(IllegalStateException.class, () -> run.t07(true));
        } else {
            assertThrows(Rejected.class, () -> run.resumeExisting(true));
        }
        assertThrows(Rejected.class, () -> run.resumeExisting(true));
        assertThrows(Rejected.class, run::t06);
        assertThrows(Rejected.class, () -> run.t07(true));
        verify(backend, never()).requireEmpty();
        verify(backend, times(List.of("NONZERO", "AFTER_T07", "VALIDATE").contains(scenario) ? 1 : 0)).migrate();
    }

    @Test
    void c05A01_fixedDesignMatchesAllDdlStatementsAndRejectsAlteredBytes() throws Exception {
        byte[] bytes;
        try (var resource = getClass().getResourceAsStream("/c05-verification/expected-schema.json")) {
            assertNotNull(resource);
            bytes = resource.readAllBytes();
        }
        var design = new ObjectMapper().readTree(bytes);
        var tableLines = new HashMap<String, List<String>>();
        for (var table : design.path("tables")) tableLines.put(table.path("table").asText(), new ArrayList<>());
        for (var column : design.path("columns")) {
            tableLines.get(column.path("table").asText()).add("`" + column.path("column").asText() + "` "
                    + column.path("sql_declaration").asText());
        }
        for (var definition : design.path("definitions")) {
            tableLines.get(definition.path("table").asText()).add(definition.path("sql_definition").asText());
        }
        for (var migration : verifier.migrations()) {
            int tables = 0;
            try (var reader = new BufferedReader(resources.getResource(migration.script()).read())) {
                for (String line; (line = reader.readLine()) != null;) {
                    if (line.isBlank() || line.startsWith("--")) continue;
                    assertTrue(line.matches("CREATE TABLE `[a-z_]+` \\("));
                    String table = line.split("`")[1];
                    assertNotNull(tableLines.get(table));
                    List<String> expected = tableLines.remove(table);
                    for (int i = 0; i < expected.size(); i++) {
                        assertEquals(expected.get(i) + (i + 1 == expected.size() ? "" : ","),
                                reader.readLine().stripLeading(), table);
                    }
                    assertEquals(") ENGINE=InnoDB DEFAULT CHARACTER SET=utf8mb4 COLLATE=utf8mb4_general_ci;",
                            reader.readLine());
                    tables++;
                }
            }
            assertEquals(migration.tables(), tables);
        }
        assertTrue(tableLines.isEmpty());
        bytes[0] ^= 1;
        assertEquals("C05_EXPECTED_HASH", assertThrows(Rejected.class,
                () -> C05MigrationVerification.decode(bytes, resources)).getMessage());
        var ddl = new HashMap<String, byte[]>();
        for (var migration : verifier.migrations()) {
            try (var stream = getClass().getResourceAsStream("/db/migration/" + migration.script())) {
                ddl.put(migration.script(), stream.readAllBytes());
            }
        }
        ddl.values().iterator().next()[0] ^= 1;
        assertEquals("MIGRATION_RESOURCE_HASH_MISMATCH", assertThrows(IllegalStateException.class,
                () -> MigrationSafetyValidator.verify(ddl)).getMessage());
    }

    @Test
    void c05A02_fixedReadAcceptsFixtureAndReleasesResources() throws SQLException {
        var snapshot = fixture();
        var source = source(snapshot, false);
        assertDoesNotThrow(() -> verifier.verify(verifier.read(source)));
        verify(source.getConnection().createStatement(), times(15))
                .executeQuery(matches("SELECT COUNT\\(\\*\\) FROM `jobridge_attendance_test`\\.`[a-z_]+`"));
        verify(source.getConnection()).close();
        assertDoesNotThrow(() -> verifier.requireEmpty(source(snapshot, true)));
        assertThrows(Rejected.class, () -> verifier.requireEmpty(source));
    }

    @ParameterizedTest
    @ValueSource(strings = {"MISSING", "EXTRA", "DUPLICATE", "ORDINAL", "TYPE", "LENGTH", "PRECISION", "SIGN",
            "NULLABILITY", "DEFAULT", "EXTRA_ATTRIBUTE", "COLLATION", "EXPRESSION"})
    void c05A03_rejectsColumnDifferences(String change) {
        var snapshot = fixture();
        var columns = new ArrayList<>(snapshot.columns());
        int position = 0;
        for (int i = 0; i < columns.size(); i++) {
            if ("attendance".equals(columns.get(i).table()) && "active_slot".equals(columns.get(i).name())) {
                position = i;
                break;
            }
        }
        Column c = columns.get(position);
        switch (change) {
            case "MISSING" -> columns.remove(position);
            case "EXTRA" -> columns.add(new Column(c.table(), "unexpected", c.ordinal(), c.type(), c.length(),
                    c.precision(), c.scale(), c.timePrecision(), c.unsigned(), c.nullable(), c.defaultValue(),
                    c.extra(), c.charset(), c.collation(), c.expression()));
            case "DUPLICATE" -> columns.add(c);
            default -> columns.set(position, new Column(c.table(), c.name(),
                    "ORDINAL".equals(change) ? 99 : c.ordinal(), "TYPE".equals(change) ? "int" : c.type(),
                    "LENGTH".equals(change) ? Integer.valueOf(12) : c.length(),
                    "PRECISION".equals(change) ? Integer.valueOf(7) : c.precision(), c.scale(), c.timePrecision(),
                    "SIGN".equals(change) || c.unsigned(), "NULLABILITY".equals(change) ? !c.nullable() : c.nullable(),
                    "DEFAULT".equals(change) ? "0" : c.defaultValue(),
                    "EXTRA_ATTRIBUTE".equals(change) ? "virtual generated" : c.extra(), c.charset(),
                    "COLLATION".equals(change) ? "ascii_bin" : c.collation(),
                    "EXPRESSION".equals(change) ? c.expression().replace("then 1", "then 0") : c.expression()));
        }
        assertThrows(Rejected.class, () -> verifier.verify(new Snapshot(snapshot.tables(), columns,
                snapshot.constraints(), snapshot.indexes(), snapshot.rowCounts(), snapshot.history())));
    }

    @ParameterizedTest
    @ValueSource(strings = {"PK", "UNIQUE", "FK", "RULE", "CHECK", "INDEX", "TABLE", "ENGINE", "COLLATION", "ROWS",
            "HISTORY_COUNT", "HISTORY_FAILED", "HISTORY_CHECKSUM", "HISTORY_INDEX", "HISTORY_BASENAME",
            "HISTORY_WRONG_PATH"})
    void c05A04_rejectsStructureAndHistoryDifferences(String change) {
        var s = fixture();
        var tables = new ArrayList<>(s.tables());
        var constraints = new ArrayList<>(s.constraints());
        var indexes = new ArrayList<>(s.indexes());
        var rowCounts = new HashMap<>(s.rowCounts());
        var history = new ArrayList<>(s.history());
        switch (change) {
            case "TABLE" -> tables.add(new Table("tbl_15", "BASE TABLE", "innodb", "utf8mb4_general_ci", "utf8mb4"));
            case "ENGINE", "COLLATION" -> tables.replaceAll(table -> "users".equals(table.name())
                    ? new Table(table.name(), table.type(), "ENGINE".equals(change) ? "myisam" : table.engine(),
                            "COLLATION".equals(change) ? "utf8mb4_bin" : table.collation(), table.charset()) : table);
            case "PK", "UNIQUE", "FK" -> assertTrue(constraints.removeIf(c -> c.kind().equals(change)));
            case "RULE", "CHECK" -> constraints.replaceAll(c -> switch (c.name()) {
                case "fk_attendance_user_id" -> "RULE".equals(change)
                        ? new Constraint(c.table(), c.name(), c.kind(), c.columns(), c.refSchema(), c.refTable(),
                                c.refColumns(), "CASCADE", c.updateRule(), c.expression()) : c;
                case "chk_users_status" -> "CHECK".equals(change)
                        ? new Constraint(c.table(), c.name(), c.kind(), c.columns(), c.refSchema(), c.refTable(),
                                c.refColumns(), c.deleteRule(), c.updateRule(), c.expression().replace("ACTIVE", "active"))
                        : c;
                default -> c;
            });
            case "INDEX" -> assertTrue(indexes.removeIf(index -> "idx_users_status".equals(index.name())));
            case "HISTORY_INDEX" -> assertTrue(indexes.removeIf(index -> (HISTORY + "_s_idx").equals(index.name())));
            case "ROWS" -> rowCounts.put("users", 1L);
            case "HISTORY_COUNT" -> history.removeLast();
            case "HISTORY_BASENAME", "HISTORY_WRONG_PATH" -> history.set(0, changeHistory(history.getFirst(),
                    h -> new History(h.rank(), h.version(), h.description(), h.type(),
                            h.script().replace("db/migration/", "HISTORY_BASENAME".equals(change) ? "" : "other/"),
                            h.checksum(), h.installedBy(), h.installedOn(), h.executionTime(), h.success())));
            case "HISTORY_FAILED", "HISTORY_CHECKSUM" -> history.set(0, changeHistory(history.getFirst(),
                    "HISTORY_FAILED".equals(change) ? h -> new History(h.rank(), h.version(), h.description(),
                            h.type(), h.script(), h.checksum(), h.installedBy(), h.installedOn(), h.executionTime(), false)
                            : h -> new History(h.rank(), h.version(), h.description(), h.type(), h.script(),
                                    h.checksum() + 1, h.installedBy(), h.installedOn(), h.executionTime(), h.success())));
            default -> fail(change);
        }
        assertThrows(Rejected.class, () -> verifier.verify(new Snapshot(tables, s.columns(), constraints,
                indexes, rowCounts, history)));
    }

    private static History changeHistory(History row, UnaryOperator<History> change) { return change.apply(row); }

    @Test
    void c05A05_requiresExplicitT07AfterSuccessfulT06() {
        Backend backend = mock(Backend.class);
        when(backend.migrate()).thenReturn(6, 0);
        when(backend.snapshot()).thenReturn(fixture());
        var run = verifier.new Run(backend);
        assertThrows(Rejected.class, () -> run.t07(true));
        verifyNoInteractions(backend);
        run.t06();
        assertThrows(Rejected.class, () -> run.t07(false));
        run.t07(true);
        var order = inOrder(backend);
        order.verify(backend).requireEmpty();
        order.verify(backend).migrate();
        order.verify(backend, times(2)).snapshot();
        order.verify(backend).migrate();
        order.verify(backend).snapshot();
        order.verify(backend).validate();
        verifyNoMoreInteractions(backend);
    }

    @ParameterizedTest
    @ValueSource(strings = {"INITIAL_COUNT", "INITIAL_READ", "BEFORE_T07", "READ_AFTER", "REAPPLIED", "VALIDATE"})
    void c05A06_stopsOnFailureAndDisallowsRetries(String failure) {
        Backend backend = mock(Backend.class);
        var snapshot = fixture();
        when(backend.snapshot()).thenReturn(snapshot);
        when(backend.migrate()).thenReturn("INITIAL_COUNT".equals(failure) ? 5 : 6, "REAPPLIED".equals(failure) ? 1 : 0);
        if ("INITIAL_READ".equals(failure)) when(backend.snapshot()).thenThrow(new IllegalStateException("read"));
        if ("BEFORE_T07".equals(failure)) when(backend.snapshot()).thenReturn(snapshot, changedHistory(snapshot));
        if ("READ_AFTER".equals(failure)) when(backend.snapshot()).thenReturn(snapshot, snapshot, changedHistory(snapshot));
        if ("VALIDATE".equals(failure)) doThrow(new IllegalStateException("validate")).when(backend).validate();
        var run = verifier.new Run(backend);
        if (failure.startsWith("INITIAL")) {
            assertThrows(IllegalStateException.class, run::t06);
            assertThrows(Rejected.class, () -> run.t07(true));
            verify(backend).migrate();
        } else {
            run.t06();
            assertThrows(IllegalStateException.class, () -> run.t07(true));
            verify(backend, times("BEFORE_T07".equals(failure) ? 1 : 2)).migrate();
        }
        assertThrows(Rejected.class, run::t06);
        assertThrows(Rejected.class, () -> run.t07(true));
        verify(backend, times("VALIDATE".equals(failure) ? 1 : 0)).validate();
    }

    private static Snapshot changedHistory(Snapshot snapshot) {
        var rows = new ArrayList<>(snapshot.history());
        var h = rows.getFirst();
        rows.set(0, new History(h.rank(), h.version(), h.description(), h.type(), h.script(), h.checksum(),
                h.installedBy(), "2000-01-01 00:00:01", h.executionTime(), h.success()));
        return new Snapshot(snapshot.tables(), snapshot.columns(), snapshot.constraints(), snapshot.indexes(),
                snapshot.rowCounts(), rows);
    }

    private static Snapshot fixture() {
        return fixture(verifier);
    }

    static Snapshot fixture(C05MigrationVerification verifier) {
        var tables = new ArrayList<>(verifier.businessTables());
        tables.add(new Table(HISTORY, "BASE TABLE", "innodb", "utf8mb4_general_ci", "utf8mb4"));
        var indexes = new ArrayList<>(verifier.businessIndexes());
        indexes.add(new Index(HISTORY, "PRIMARY", true, "BTREE", "", "", "NO",
                List.of(new IndexPart(1, "installed_rank", "A", null, null))));
        indexes.add(new Index(HISTORY, HISTORY + "_s_idx", false, "BTREE", "", "", "NO",
                List.of(new IndexPart(1, "success", "A", null, null))));
        var rows = new HashMap<String, Long>();
        verifier.businessTables().forEach(table -> rows.put(table.name(), 0L));
        var history = new ArrayList<History>();
        for (var migration : verifier.migrations()) {
            String script = migration.script();
            history.add(new History(history.size() + 1, script.substring(1, 4),
                    script.substring(6, script.length() - 4).replace('_', ' '), "SQL", "db/migration/" + script,
                    migration.checksum(), verifier.businessConstraints().stream().anyMatch(c -> "jobridge_attendance_cd_it".equals(c.refSchema()))
                            ? "jobridge_cd_it_migrator" : "jobridge_test_migrator", "2000-01-01 00:00:00", 0, true));
        }
        var columns = new ArrayList<>(verifier.businessColumns());
        columns.addAll(List.of(
                historyColumn("installed_rank", 1, "int", null, false, null),
                historyColumn("version", 2, "varchar", 50, true, null),
                historyColumn("description", 3, "varchar", 200, false, null),
                historyColumn("type", 4, "varchar", 20, false, null),
                historyColumn("script", 5, "varchar", 1000, false, null),
                historyColumn("checksum", 6, "int", null, true, null),
                historyColumn("installed_by", 7, "varchar", 100, false, null),
                historyColumn("installed_on", 8, "timestamp", null, false, "current_timestamp()"),
                historyColumn("execution_time", 9, "int", null, false, null),
                historyColumn("success", 10, "tinyint", null, false, null)));
        var constraints = new ArrayList<>(verifier.businessConstraints());
        constraints.add(new Constraint(HISTORY, "PRIMARY", "PK", List.of("installed_rank"), null, null, List.of(),
                null, null, null));
        return new Snapshot(tables, columns, constraints, indexes, rows, history);
    }

    private static Column historyColumn(String name, int ordinal, String type, Integer length, boolean nullable,
            String defaultValue) {
        Integer precision = switch (type) {
            case "int" -> 10;
            case "tinyint" -> 3;
            default -> null;
        };
        return new Column(HISTORY, name, ordinal, type, length, precision, precision == null ? null : 0,
                "timestamp".equals(type) ? 0 : null, false, nullable, defaultValue, "",
                length == null ? null : "utf8mb4", length == null ? null : "utf8mb4_general_ci", null);
    }

    @ParameterizedTest
    @ValueSource(strings = {"OK", "UNSIGNED", "UNKNOWN_WIDTH", "NULL_LITERAL", "TIME_PRECISION", "GENERATED", "CHECK_LITERAL",
            "FK_RULE", "INDEX_PREFIX", "ROWS", "COUNT_NULL", "COUNT_EXTRA", "READ_FAILURE", "HISTORY_MISSING",
            "HISTORY_EXTRA", "HISTORY_TYPE", "HISTORY_DEFAULT", "HISTORY_CHECKSUM", "HISTORY_ROWS_MISSING"})
    void c05A07_usesIndependentMetadataAndExercisesActualReader(String scenario) throws SQLException {
        var source = source(fixture(), false, (sql, rows) -> {
            if (sql.contains("information_schema.COLUMNS")) {
                replace(rows, "users", "id", new Object[]{"users", "id", 1, "bigint",
                        switch (scenario) {
                            case "UNSIGNED" -> "bigint(20) unsigned";
                            case "UNKNOWN_WIDTH" -> "bigint(8)";
                            default -> "bigint(20)";
                        },
                        null, 19, 0, null, "NO", null, "auto_increment", null, null, ""});
                replace(rows, "users", "name_kana", new Object[]{"users", "name_kana", 3, "varchar", "varchar(100)",
                        100, null, null, null, "YES", "NULL_LITERAL".equals(scenario) ? "'NULL'" : "NULL",
                        "", "utf8mb4", "utf8mb4_general_ci", ""});
                boolean fraction = "TIME_PRECISION".equals(scenario);
                replace(rows, "attendance", "scheduled_start_time", new Object[]{"attendance", "scheduled_start_time",
                        5, "time", fraction ? "time(6)" : "time", null, null, null, fraction ? 6 : 0,
                        "YES", "NULL", "", null, null, ""});
                replace(rows, "attendance", "active_slot", new Object[]{"attendance", "active_slot", 23, "tinyint",
                        "tinyint(4)", null, 3, 0, null, "YES", null,
                        "GENERATED".equals(scenario) ? "VIRTUAL GENERATED" : "STORED GENERATED",
                        null, null, "((CASE WHEN `is_deleted` = 0 THEN 1 ELSE NULL END))"});
                replace(rows, HISTORY, "installed_on", new Object[]{HISTORY, "installed_on", 8, "timestamp",
                        "HISTORY_TYPE".equals(scenario) ? "timestamp(6)" : "timestamp", null, null, null,
                        "HISTORY_TYPE".equals(scenario) ? 6 : 0, "NO",
                        "HISTORY_DEFAULT".equals(scenario) ? null : "CURRENT_TIMESTAMP", "", null, null, ""});
                if ("HISTORY_MISSING".equals(scenario)) rows.removeIf(row -> HISTORY.equals(row[0]) && "checksum".equals(row[1]));
                if ("HISTORY_EXTRA".equals(scenario)) rows.add(new Object[]{HISTORY, "extra_col", 11, "int",
                        "int(11)", null, 10, 0, null, "NO", null, "", null, null, ""});
            } else if (sql.contains("information_schema.CHECK_CONSTRAINTS")) {
                replace(rows, "users", "chk_users_status", new Object[]{"users", "chk_users_status",
                        "((`status` IN ('" + ("CHECK_LITERAL".equals(scenario) ? "active" : "ACTIVE")
                                + "', 'SUSPENDED', 'GRADUATED', 'ENDED')))"});
            } else if (sql.contains("information_schema.REFERENTIAL_CONSTRAINTS")) {
                replace(rows, "attendance", "fk_attendance_user_id", new Object[]{"attendance",
                        "fk_attendance_user_id", "FK_RULE".equals(scenario) ? "CASCADE" : "RESTRICT", "RESTRICT",
                        "users", SCHEMA, "NONE"});
            } else if (sql.contains("information_schema.STATISTICS")) {
                replace(rows, "users", "idx_users_status", new Object[]{"users", "idx_users_status", 1, "BTREE",
                        "", "", "NO", 1, "status", "A", "INDEX_PREFIX".equals(scenario) ? 5 : null, null});
            } else if (sql.equals("SELECT COUNT(*) FROM `jobridge_attendance_test`.`users`")) {
                if ("ROWS".equals(scenario)) rows.set(0, new Object[]{1L});
                if ("COUNT_NULL".equals(scenario)) rows.set(0, new Object[]{null});
                if ("COUNT_EXTRA".equals(scenario)) rows.add(new Object[]{0L});
            } else if (sql.contains(SCHEMA + "." + HISTORY)) {
                if ("HISTORY_CHECKSUM".equals(scenario)) rows.getFirst()[5] = 1 + (Integer) rows.getFirst()[5];
                if ("HISTORY_ROWS_MISSING".equals(scenario)) rows.removeLast();
            }
        });
        if ("READ_FAILURE".equals(scenario)) {
            var statement = source.getConnection().createStatement();
            doThrow(new SQLException("fixture-jdbc-detail")).when(statement).executeQuery(contains("information_schema.COLUMNS"));
        }
        if ("OK".equals(scenario)) assertDoesNotThrow(() -> verifier.verify(verifier.read(source)));
        else {
            var error = assertThrows(Rejected.class, () -> verifier.verify(verifier.read(source)));
            assertFalse(error.getMessage().contains("fixture-jdbc-detail"));
            if ("ROWS".equals(scenario)) assertEquals("C05_BUSINESS_ROWS_users", error.getMessage());
        }
        verify(source.getConnection()).close();
    }

    private static void replace(List<Object[]> rows, String table, String name, Object[] replacement) {
        for (int i = 0; i < rows.size(); i++) {
            if (table.equals(rows.get(i)[0]) && name.equals(rows.get(i)[1])) {
                rows.set(i, replacement);
                return;
            }
        }
        fail("Fixture row missing");
    }

    private static DataSource source(Snapshot snapshot, boolean empty) throws SQLException {
        return source(snapshot, empty, (sql, data) -> { });
    }

    private static DataSource source(Snapshot snapshot, boolean empty, BiConsumer<String, List<Object[]>> adjust)
            throws SQLException {
        DataSource source = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        when(source.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery(anyString())).thenAnswer(call ->
                metadataRows(snapshot, empty, call.getArgument(0), adjust));
        return source;
    }

    static ResultSet metadataRows(Snapshot snapshot, boolean empty, String sql,
            BiConsumer<String, List<Object[]>> adjust) throws SQLException {
        List<Object[]> data = new ArrayList<>();
        if (sql.contains("information_schema.TABLES")) {
            if (!empty) snapshot.tables().forEach(t -> data.add(
                    new Object[]{t.name(), t.type(), t.engine(), t.collation(), t.charset()}));
        } else if (sql.contains("information_schema.COLUMNS")) {
            snapshot.columns().forEach(c -> data.add(columnRow(c)));
        } else if (sql.contains("information_schema.TABLE_CONSTRAINTS")) {
            snapshot.constraints().forEach(c -> data.add(new Object[]{c.table(), c.name(), switch (c.kind()) {
                case "PK" -> "PRIMARY KEY";
                case "FK" -> "FOREIGN KEY";
                default -> c.kind();
            }}));
        } else if (sql.contains("information_schema.KEY_COLUMN_USAGE")) {
            snapshot.constraints().forEach(c -> {
                for (int i = 0; i < c.columns().size(); i++) {
                    boolean fk = "FK".equals(c.kind());
                    data.add(new Object[]{c.table(), c.name(), i + 1, c.columns().get(i), c.refSchema(),
                            c.refTable(), fk ? c.refColumns().get(i) : null, fk ? i + 1 : null});
                }
            });
        } else if (sql.contains("information_schema.REFERENTIAL_CONSTRAINTS")) {
            snapshot.constraints().stream().filter(c -> "FK".equals(c.kind())).forEach(c -> data.add(
                    new Object[]{c.table(), c.name(), c.deleteRule(), c.updateRule(), c.refTable(), c.refSchema(), "NONE"}));
        } else if (sql.contains("information_schema.CHECK_CONSTRAINTS")) {
            snapshot.constraints().stream().filter(c -> "CHECK".equals(c.kind())).forEach(c -> data.add(
                    new Object[]{c.table(), c.name(), "(" + c.expression() + ")"}));
        } else if (sql.contains("information_schema.STATISTICS")) {
            snapshot.indexes().forEach(index -> index.parts().forEach(part -> data.add(new Object[]{
                    index.table(), index.name(), index.unique() ? 0 : 1, index.type(), index.comment(),
                    index.indexComment(), index.ignored(), part.ordinal(), part.column(), part.direction(),
                    part.prefix(), part.packed()})));
        } else if (sql.startsWith("SELECT COUNT(*)")) {
            String[] identifier = sql.split("`");
            assertEquals(snapshot.constraints().stream().anyMatch(c -> "jobridge_attendance_cd_it".equals(c.refSchema()))
                    ? "jobridge_attendance_cd_it" : SCHEMA, identifier[1]);
            assertTrue(snapshot.rowCounts().containsKey(identifier[3]));
            data.add(new Object[]{snapshot.rowCounts().get(identifier[3])});
        } else if (sql.contains(SCHEMA + "." + HISTORY) || sql.contains("jobridge_attendance_cd_it." + HISTORY)) {
            snapshot.history().forEach(h -> data.add(new Object[]{h.rank(), h.version(), h.description(), h.type(),
                    h.script(), h.checksum(), h.installedBy(), h.installedOn(), h.executionTime(), h.success() ? 1 : 0}));
        } else {
            fail("Unexpected fixture query");
        }
        adjust.accept(sql, data);
        return rows(data);
    }

    private static Object[] columnRow(Column c) {
        String type = switch (c.type()) {
            case "int" -> "int(11)";
            case "bigint" -> "bigint(20)";
            case "tinyint" -> HISTORY.equals(c.table()) && "success".equals(c.name()) ? "tinyint(1)" : "tinyint(4)";
            case "char", "varchar" -> c.type() + "(" + c.length() + ")";
            default -> c.type();
        };
        return new Object[]{c.table(), c.name(), c.ordinal(), c.type(), type, c.length(), c.precision(), c.scale(),
                c.timePrecision(), c.nullable() ? "YES" : "NO", c.defaultValue(), c.extra().toUpperCase(Locale.ROOT),
                c.charset(), c.collation(), c.expression()};
    }

    @Test
    void measuredRun07SchemaAndHistory() throws SQLException {
        var snapshot = verifier.read(measuredSource((kind, data) -> { }));
        assertEquals(16, snapshot.tables().size());
        assertEquals(154, snapshot.columns().size());
        assertEquals(63, snapshot.constraints().stream().filter(c -> "CHECK".equals(c.kind())).count());
        assertEquals(6, snapshot.history().size());
        assertEquals(List.of(-735003332, -1054180723, -846848979, -987599104, 187240470, -2071509815),
                snapshot.history().stream().map(History::checksum).toList());
        assertDoesNotThrow(() -> verifier.verify(snapshot));
    }

    @ParameterizedTest
    @ValueSource(strings = {"GROUPING", "BETWEEN_BOUND", "NULL", "FUNCTION", "LITERAL", "OPERATOR",
            "EXTRA_CONDITION", "MISSING_CONDITION", "INVALID_BETWEEN", "TRAILING_TOKEN", "UNSUPPORTED",
            "DEPTH", "TOKEN_LIMIT", "CHAR_LIMIT"})
    void rejectsChangedOrUnsupportedCheckInMeasuredMetadata(String change) throws SQLException {
        boolean literal = "LITERAL".equals(change);
        String name = literal ? "chk_users_status" : "chk_attendance_scheduled_end_time";
        var source = measuredSource((kind, data) -> {
            if (!"CHECK".equals(kind)) return;
            var row = data.stream().filter(candidate -> name.equals(candidate[1])).findFirst().orElseThrow();
            String clause = (String) row[2];
            row[2] = switch (change) {
                case "GROUPING" -> "(" + clause.replace(" and second(", ") and second(");
                case "BETWEEN_BOUND" -> clause.replace("23:59:00", "23:59:59");
                case "NULL" -> clause.replace(" is null", " is not null");
                case "FUNCTION" -> clause.replace("second(", "char_length(");
                case "LITERAL" -> clause.replace("'ACTIVE'", "'active'");
                case "OPERATOR" -> clause.replace("= 0", ">= 0");
                case "EXTRA_CONDITION" -> clause + " and scheduled_end_time is not null";
                case "MISSING_CONDITION" -> clause.substring(0, clause.indexOf(" and second("));
                case "INVALID_BETWEEN" -> clause.replace("and '23:59:00'", "or '23:59:00'");
                case "TRAILING_TOKEN" -> clause + " scheduled_end_time";
                case "UNSUPPORTED" -> clause.replace("second(", "minute(");
                case "DEPTH" -> "(".repeat(33) + clause + ")".repeat(33);
                case "TOKEN_LIMIT" -> clause + " or (1=1)".repeat(90);
                case "CHAR_LIMIT" -> clause + " ".repeat(1_024);
                default -> throw new AssertionError(change);
            };
        });
        var failure = assertThrows(Rejected.class, () -> verifier.verify(verifier.read(source)));
        boolean format = switch (change) {
            case "INVALID_BETWEEN", "TRAILING_TOKEN", "UNSUPPORTED", "DEPTH", "TOKEN_LIMIT", "CHAR_LIMIT" -> true;
            default -> false;
        };
        assertEquals((format ? "C05_EXPRESSION_FORMAT_" : "C05_CONSTRAINT_")
                + (literal ? "users." : "attendance.") + name, failure.getMessage());
    }

    private static DataSource measuredSource(BiConsumer<String, List<Object[]>> adjust) throws SQLException {
        var groups = new HashMap<String, List<Object[]>>();
        for (String line : RUN07_METADATA.lines().toList()) {
            var fields = line.split("\\t", -1);
            String kind = fields[0];
            Object[] row = java.util.Arrays.copyOfRange(fields, 1, fields.length, Object[].class);
            for (int i = 0; i < row.length; i++) {
                if ("NULL".equals(row[i])) row[i] = null;
            }
            if ("HISTORY".equals(kind)) {
                row[6] = "jobridge_test_migrator";
                row[7] = "2000-01-01 00:00:00";
            }
            groups.computeIfAbsent(kind, ignored -> new ArrayList<>()).add(row);
        }
        DataSource source = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        when(source.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery(anyString())).thenAnswer(call -> {
            String sql = call.getArgument(0);
            String kind;
            if (sql.contains("information_schema.CHECK_CONSTRAINTS")) kind = "CHECK";
            else if (sql.contains("information_schema.TABLE_CONSTRAINTS")) kind = "CONSTRAINT";
            else if (sql.contains("information_schema.KEY_COLUMN_USAGE")) kind = "KEY_COLUMN";
            else if (sql.contains("information_schema.REFERENTIAL_CONSTRAINTS")) kind = "REFERENCE";
            else if (sql.contains("information_schema.TABLES")) kind = "TABLE";
            else if (sql.contains("information_schema.COLUMNS")) kind = "COLUMN";
            else if (sql.contains("information_schema.STATISTICS")) kind = "INDEX";
            else if (sql.contains(SCHEMA + "." + HISTORY)) kind = "HISTORY";
            else if (sql.startsWith("SELECT COUNT(*)")) {
                // No business row counts were collected. Empty tables are a fixture assumption.
                return rows(List.<Object[]>of(new Object[]{0L}));
            } else {
                throw new AssertionError("Unexpected metadata query");
            }
            var data = new ArrayList<>(groups.get(kind));
            adjust.accept(kind, data);
            return rows(data, true);
        });
        return source;
    }

    // RUN07 observations from C05-METADATA-READ02. History actor and timestamps are fixture placeholders.
    private static final String RUN07_METADATA = """
            TABLE	attendance	BASE TABLE	InnoDB	utf8mb4_general_ci	utf8mb4
            TABLE	attendance_history	BASE TABLE	InnoDB	utf8mb4_general_ci	utf8mb4
            TABLE	backup_history	BASE TABLE	InnoDB	utf8mb4_general_ci	utf8mb4
            TABLE	daily_schedules	BASE TABLE	InnoDB	utf8mb4_general_ci	utf8mb4
            TABLE	flyway_schema_history	BASE TABLE	InnoDB	utf8mb4_general_ci	utf8mb4
            TABLE	operation_logs	BASE TABLE	InnoDB	utf8mb4_general_ci	utf8mb4
            TABLE	qr_credentials	BASE TABLE	InnoDB	utf8mb4_general_ci	utf8mb4
            TABLE	qr_requests	BASE TABLE	InnoDB	utf8mb4_general_ci	utf8mb4
            TABLE	qr_scan_state	BASE TABLE	InnoDB	utf8mb4_general_ci	utf8mb4
            TABLE	qr_terminal_guard	BASE TABLE	InnoDB	utf8mb4_general_ci	utf8mb4
            TABLE	settings	BASE TABLE	InnoDB	utf8mb4_general_ci	utf8mb4
            TABLE	staff	BASE TABLE	InnoDB	utf8mb4_general_ci	utf8mb4
            TABLE	terminals	BASE TABLE	InnoDB	utf8mb4_general_ci	utf8mb4
            TABLE	users	BASE TABLE	InnoDB	utf8mb4_general_ci	utf8mb4
            TABLE	user_schedules	BASE TABLE	InnoDB	utf8mb4_general_ci	utf8mb4
            TABLE	user_status_history	BASE TABLE	InnoDB	utf8mb4_general_ci	utf8mb4
            COLUMN	attendance	id	1	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL	auto_increment	NULL	NULL	NULL
            COLUMN	attendance	user_id	2	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	attendance	attendance_date	3	date	date	NULL	NULL	NULL	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	attendance	attendance_type	4	varchar	varchar(32)	32	NULL	NULL	NULL	NO	NULL		ascii	ascii_bin	NULL
            COLUMN	attendance	scheduled_start_time	5	time	time	NULL	NULL	NULL	0	YES	NULL		NULL	NULL	NULL
            COLUMN	attendance	scheduled_end_time	6	time	time	NULL	NULL	NULL	0	YES	NULL		NULL	NULL	NULL
            COLUMN	attendance	schedule_source	7	varchar	varchar(32)	32	NULL	NULL	NULL	NO	NULL		ascii	ascii_bin	NULL
            COLUMN	attendance	actual_start_at_epoch_s	8	bigint	bigint(20)	NULL	19	0	NULL	YES	NULL		NULL	NULL	NULL
            COLUMN	attendance	actual_end_at_epoch_s	9	bigint	bigint(20)	NULL	19	0	NULL	YES	NULL		NULL	NULL	NULL
            COLUMN	attendance	contact_status	10	varchar	varchar(32)	32	NULL	NULL	NULL	YES	NULL		ascii	ascii_bin	NULL
            COLUMN	attendance	start_method	11	varchar	varchar(32)	32	NULL	NULL	NULL	YES	NULL		ascii	ascii_bin	NULL
            COLUMN	attendance	end_method	12	varchar	varchar(32)	32	NULL	NULL	NULL	YES	NULL		ascii	ascii_bin	NULL
            COLUMN	attendance	note	13	varchar	varchar(500)	500	NULL	NULL	NULL	YES	NULL		utf8mb4	utf8mb4_general_ci	NULL
            COLUMN	attendance	created_by_staff_id	14	bigint	bigint(20)	NULL	19	0	NULL	YES	NULL		NULL	NULL	NULL
            COLUMN	attendance	updated_by_staff_id	15	bigint	bigint(20)	NULL	19	0	NULL	YES	NULL		NULL	NULL	NULL
            COLUMN	attendance	terminal_id	16	bigint	bigint(20)	NULL	19	0	NULL	YES	NULL		NULL	NULL	NULL
            COLUMN	attendance	is_deleted	17	tinyint	tinyint(4)	NULL	3	0	NULL	NO	0		NULL	NULL	NULL
            COLUMN	attendance	deleted_at_epoch_ms	18	bigint	bigint(20)	NULL	19	0	NULL	YES	NULL		NULL	NULL	NULL
            COLUMN	attendance	deleted_by_staff_id	19	bigint	bigint(20)	NULL	19	0	NULL	YES	NULL		NULL	NULL	NULL
            COLUMN	attendance	version	20	bigint	bigint(20)	NULL	19	0	NULL	NO	1		NULL	NULL	NULL
            COLUMN	attendance	created_at_epoch_ms	21	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	attendance	updated_at_epoch_ms	22	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	attendance	active_slot	23	tinyint	tinyint(4)	NULL	3	0	NULL	YES	NULL	STORED GENERATED	NULL	NULL	case when `is_deleted` = 0 then 1 else NULL end
            COLUMN	attendance_history	id	1	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL	auto_increment	NULL	NULL	NULL
            COLUMN	attendance_history	attendance_id	2	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	attendance_history	operation_type	3	varchar	varchar(32)	32	NULL	NULL	NULL	NO	NULL		ascii	ascii_bin	NULL
            COLUMN	attendance_history	before_data	4	longtext	longtext	4294967295	NULL	NULL	NULL	YES	NULL		utf8mb4	utf8mb4_general_ci	NULL
            COLUMN	attendance_history	after_data	5	longtext	longtext	4294967295	NULL	NULL	NULL	NO	NULL		utf8mb4	utf8mb4_general_ci	NULL
            COLUMN	attendance_history	staff_id	6	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	attendance_history	reason	7	varchar	varchar(500)	500	NULL	NULL	NULL	YES	NULL		utf8mb4	utf8mb4_general_ci	NULL
            COLUMN	attendance_history	operated_at_epoch_ms	8	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	backup_history	id	1	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL	auto_increment	NULL	NULL	NULL
            COLUMN	backup_history	execution_type	2	varchar	varchar(32)	32	NULL	NULL	NULL	NO	NULL		ascii	ascii_bin	NULL
            COLUMN	backup_history	executed_by_staff_id	3	bigint	bigint(20)	NULL	19	0	NULL	YES	NULL		NULL	NULL	NULL
            COLUMN	backup_history	started_at_epoch_ms	4	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	backup_history	finished_at_epoch_ms	5	bigint	bigint(20)	NULL	19	0	NULL	YES	NULL		NULL	NULL	NULL
            COLUMN	backup_history	file_name	6	varchar	varchar(255)	255	NULL	NULL	NULL	YES	NULL		utf8mb4	utf8mb4_general_ci	NULL
            COLUMN	backup_history	file_size	7	bigint	bigint(20)	NULL	19	0	NULL	YES	NULL		NULL	NULL	NULL
            COLUMN	backup_history	file_hash	8	char	char(64)	64	NULL	NULL	NULL	YES	NULL		ascii	ascii_bin	NULL
            COLUMN	backup_history	result	9	varchar	varchar(32)	32	NULL	NULL	NULL	NO	NULL		ascii	ascii_bin	NULL
            COLUMN	backup_history	integrity_result	10	varchar	varchar(32)	32	NULL	NULL	NULL	YES	NULL		ascii	ascii_bin	NULL
            COLUMN	backup_history	error_code	11	varchar	varchar(64)	64	NULL	NULL	NULL	YES	NULL		ascii	ascii_bin	NULL
            COLUMN	daily_schedules	id	1	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL	auto_increment	NULL	NULL	NULL
            COLUMN	daily_schedules	user_id	2	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	daily_schedules	schedule_date	3	date	date	NULL	NULL	NULL	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	daily_schedules	start_time	4	time	time	NULL	NULL	NULL	0	YES	NULL		NULL	NULL	NULL
            COLUMN	daily_schedules	end_time	5	time	time	NULL	NULL	NULL	0	YES	NULL		NULL	NULL	NULL
            COLUMN	daily_schedules	updated_by_staff_id	6	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	daily_schedules	version	7	bigint	bigint(20)	NULL	19	0	NULL	NO	1		NULL	NULL	NULL
            COLUMN	daily_schedules	created_at_epoch_ms	8	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	daily_schedules	updated_at_epoch_ms	9	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	flyway_schema_history	installed_rank	1	int	int(11)	NULL	10	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	flyway_schema_history	version	2	varchar	varchar(50)	50	NULL	NULL	NULL	YES	NULL		utf8mb4	utf8mb4_general_ci	NULL
            COLUMN	flyway_schema_history	description	3	varchar	varchar(200)	200	NULL	NULL	NULL	NO	NULL		utf8mb4	utf8mb4_general_ci	NULL
            COLUMN	flyway_schema_history	type	4	varchar	varchar(20)	20	NULL	NULL	NULL	NO	NULL		utf8mb4	utf8mb4_general_ci	NULL
            COLUMN	flyway_schema_history	script	5	varchar	varchar(1000)	1000	NULL	NULL	NULL	NO	NULL		utf8mb4	utf8mb4_general_ci	NULL
            COLUMN	flyway_schema_history	checksum	6	int	int(11)	NULL	10	0	NULL	YES	NULL		NULL	NULL	NULL
            COLUMN	flyway_schema_history	installed_by	7	varchar	varchar(100)	100	NULL	NULL	NULL	NO	NULL		utf8mb4	utf8mb4_general_ci	NULL
            COLUMN	flyway_schema_history	installed_on	8	timestamp	timestamp	NULL	NULL	NULL	0	NO	current_timestamp()		NULL	NULL	NULL
            COLUMN	flyway_schema_history	execution_time	9	int	int(11)	NULL	10	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	flyway_schema_history	success	10	tinyint	tinyint(1)	NULL	3	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	operation_logs	id	1	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL	auto_increment	NULL	NULL	NULL
            COLUMN	operation_logs	operated_at_epoch_ms	2	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	operation_logs	actor_type	3	varchar	varchar(32)	32	NULL	NULL	NULL	NO	NULL		ascii	ascii_bin	NULL
            COLUMN	operation_logs	actor_id	4	bigint	bigint(20)	NULL	19	0	NULL	YES	NULL		NULL	NULL	NULL
            COLUMN	operation_logs	operation_type	5	varchar	varchar(64)	64	NULL	NULL	NULL	NO	NULL		ascii	ascii_bin	NULL
            COLUMN	operation_logs	target_type	6	varchar	varchar(32)	32	NULL	NULL	NULL	YES	NULL		ascii	ascii_bin	NULL
            COLUMN	operation_logs	target_id	7	varchar	varchar(128)	128	NULL	NULL	NULL	YES	NULL		ascii	ascii_bin	NULL
            COLUMN	operation_logs	result	8	varchar	varchar(32)	32	NULL	NULL	NULL	NO	NULL		ascii	ascii_bin	NULL
            COLUMN	operation_logs	reason_code	9	varchar	varchar(64)	64	NULL	NULL	NULL	YES	NULL		ascii	ascii_bin	NULL
            COLUMN	operation_logs	source_address	10	varchar	varchar(45)	45	NULL	NULL	NULL	YES	NULL		utf8mb4	utf8mb4_general_ci	NULL
            COLUMN	operation_logs	details	11	varchar	varchar(1000)	1000	NULL	NULL	NULL	YES	NULL		utf8mb4	utf8mb4_general_ci	NULL
            COLUMN	qr_credentials	id	1	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL	auto_increment	NULL	NULL	NULL
            COLUMN	qr_credentials	user_id	2	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	qr_credentials	token_hash	3	char	char(64)	64	NULL	NULL	NULL	NO	NULL		ascii	ascii_bin	NULL
            COLUMN	qr_credentials	issued_at_epoch_ms	4	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	qr_credentials	issued_by_staff_id	5	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	qr_credentials	revoked_at_epoch_ms	6	bigint	bigint(20)	NULL	19	0	NULL	YES	NULL		NULL	NULL	NULL
            COLUMN	qr_credentials	revoked_by_staff_id	7	bigint	bigint(20)	NULL	19	0	NULL	YES	NULL		NULL	NULL	NULL
            COLUMN	qr_credentials	active_slot	8	tinyint	tinyint(4)	NULL	3	0	NULL	YES	NULL	STORED GENERATED	NULL	NULL	case when `revoked_at_epoch_ms` is null then 1 else NULL end
            COLUMN	qr_requests	request_id	1	varchar	varchar(128)	128	NULL	NULL	NULL	NO	NULL		ascii	ascii_bin	NULL
            COLUMN	qr_requests	terminal_id	2	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	qr_requests	request_fingerprint	3	char	char(64)	64	NULL	NULL	NULL	NO	NULL		ascii	ascii_bin	NULL
            COLUMN	qr_requests	user_id	4	bigint	bigint(20)	NULL	19	0	NULL	YES	NULL		NULL	NULL	NULL
            COLUMN	qr_requests	attendance_id	5	bigint	bigint(20)	NULL	19	0	NULL	YES	NULL		NULL	NULL	NULL
            COLUMN	qr_requests	result_code	6	varchar	varchar(64)	64	NULL	NULL	NULL	NO	NULL		ascii	ascii_bin	NULL
            COLUMN	qr_requests	result_type	7	varchar	varchar(32)	32	NULL	NULL	NULL	YES	NULL		ascii	ascii_bin	NULL
            COLUMN	qr_requests	actual_at_epoch_s	8	bigint	bigint(20)	NULL	19	0	NULL	YES	NULL		NULL	NULL	NULL
            COLUMN	qr_requests	processed_at_epoch_ms	9	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	qr_requests	result_snapshot	10	longtext	longtext	4294967295	NULL	NULL	NULL	YES	NULL		utf8mb4	utf8mb4_general_ci	NULL
            COLUMN	qr_scan_state	user_id	1	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	qr_scan_state	last_success_at_epoch_ms	2	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	qr_terminal_guard	terminal_id	1	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	qr_terminal_guard	guard_state	2	varchar	varchar(32)	32	NULL	NULL	NULL	NO	NULL		ascii	ascii_bin	NULL
            COLUMN	qr_terminal_guard	pending_request_hash	3	char	char(64)	64	NULL	NULL	NULL	YES	NULL		ascii	ascii_bin	NULL
            COLUMN	qr_terminal_guard	pending_fingerprint	4	char	char(64)	64	NULL	NULL	NULL	YES	NULL		ascii	ascii_bin	NULL
            COLUMN	qr_terminal_guard	pending_since_epoch_ms	5	bigint	bigint(20)	NULL	19	0	NULL	YES	NULL		NULL	NULL	NULL
            COLUMN	qr_terminal_guard	stop_reason	6	varchar	varchar(64)	64	NULL	NULL	NULL	YES	NULL		ascii	ascii_bin	NULL
            COLUMN	qr_terminal_guard	updated_at_epoch_ms	7	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	qr_terminal_guard	version	8	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	settings	key	1	varchar	varchar(64)	64	NULL	NULL	NULL	NO	NULL		ascii	ascii_bin	NULL
            COLUMN	settings	value	2	text	text	65535	NULL	NULL	NULL	NO	NULL		utf8mb4	utf8mb4_general_ci	NULL
            COLUMN	settings	updated_by_staff_id	3	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	settings	version	4	bigint	bigint(20)	NULL	19	0	NULL	NO	1		NULL	NULL	NULL
            COLUMN	settings	updated_at_epoch_ms	5	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	staff	id	1	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL	auto_increment	NULL	NULL	NULL
            COLUMN	staff	login_id	2	varchar	varchar(64)	64	NULL	NULL	NULL	NO	NULL		ascii	ascii_bin	NULL
            COLUMN	staff	name	3	varchar	varchar(100)	100	NULL	NULL	NULL	NO	NULL		utf8mb4	utf8mb4_general_ci	NULL
            COLUMN	staff	password_hash	4	varchar	varchar(512)	512	NULL	NULL	NULL	NO	NULL		utf8mb4	utf8mb4_general_ci	NULL
            COLUMN	staff	role	5	varchar	varchar(32)	32	NULL	NULL	NULL	NO	NULL		ascii	ascii_bin	NULL
            COLUMN	staff	is_active	6	tinyint	tinyint(4)	NULL	3	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	staff	must_change_password	7	tinyint	tinyint(4)	NULL	3	0	NULL	NO	1		NULL	NULL	NULL
            COLUMN	staff	failed_login_count	8	int	int(11)	NULL	10	0	NULL	NO	0		NULL	NULL	NULL
            COLUMN	staff	locked_until_epoch_ms	9	bigint	bigint(20)	NULL	19	0	NULL	YES	NULL		NULL	NULL	NULL
            COLUMN	staff	auth_version	10	bigint	bigint(20)	NULL	19	0	NULL	NO	1		NULL	NULL	NULL
            COLUMN	staff	version	11	bigint	bigint(20)	NULL	19	0	NULL	NO	1		NULL	NULL	NULL
            COLUMN	staff	created_at_epoch_ms	12	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	staff	updated_at_epoch_ms	13	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	terminals	id	1	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL	auto_increment	NULL	NULL	NULL
            COLUMN	terminals	terminal_name	2	varchar	varchar(100)	100	NULL	NULL	NULL	NO	NULL		utf8mb4	utf8mb4_general_ci	NULL
            COLUMN	terminals	token_hash	3	char	char(64)	64	NULL	NULL	NULL	NO	NULL		ascii	ascii_bin	NULL
            COLUMN	terminals	is_active	4	tinyint	tinyint(4)	NULL	3	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	terminals	issued_at_epoch_ms	5	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	terminals	expires_at_epoch_ms	6	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	terminals	registered_by_staff_id	7	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	terminals	revoked_at_epoch_ms	8	bigint	bigint(20)	NULL	19	0	NULL	YES	NULL		NULL	NULL	NULL
            COLUMN	terminals	revoked_by_staff_id	9	bigint	bigint(20)	NULL	19	0	NULL	YES	NULL		NULL	NULL	NULL
            COLUMN	terminals	version	10	bigint	bigint(20)	NULL	19	0	NULL	NO	1		NULL	NULL	NULL
            COLUMN	users	id	1	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL	auto_increment	NULL	NULL	NULL
            COLUMN	users	name	2	varchar	varchar(100)	100	NULL	NULL	NULL	NO	NULL		utf8mb4	utf8mb4_general_ci	NULL
            COLUMN	users	name_kana	3	varchar	varchar(100)	100	NULL	NULL	NULL	YES	NULL		utf8mb4	utf8mb4_general_ci	NULL
            COLUMN	users	enrollment_start_date	4	date	date	NULL	NULL	NULL	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	users	enrollment_end_date	5	date	date	NULL	NULL	NULL	NULL	YES	NULL		NULL	NULL	NULL
            COLUMN	users	status	6	varchar	varchar(32)	32	NULL	NULL	NULL	NO	NULL		ascii	ascii_bin	NULL
            COLUMN	users	version	7	bigint	bigint(20)	NULL	19	0	NULL	NO	1		NULL	NULL	NULL
            COLUMN	users	created_at_epoch_ms	8	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	users	updated_at_epoch_ms	9	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	user_schedules	id	1	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL	auto_increment	NULL	NULL	NULL
            COLUMN	user_schedules	user_id	2	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	user_schedules	effective_from_date	3	date	date	NULL	NULL	NULL	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	user_schedules	start_time	4	time	time	NULL	NULL	NULL	0	YES	NULL		NULL	NULL	NULL
            COLUMN	user_schedules	end_time	5	time	time	NULL	NULL	NULL	0	YES	NULL		NULL	NULL	NULL
            COLUMN	user_schedules	updated_by_staff_id	6	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	user_schedules	version	7	bigint	bigint(20)	NULL	19	0	NULL	NO	1		NULL	NULL	NULL
            COLUMN	user_schedules	created_at_epoch_ms	8	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	user_schedules	updated_at_epoch_ms	9	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	user_status_history	id	1	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL	auto_increment	NULL	NULL	NULL
            COLUMN	user_status_history	user_id	2	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	user_status_history	effective_from_date	3	date	date	NULL	NULL	NULL	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	user_status_history	status	4	varchar	varchar(32)	32	NULL	NULL	NULL	NO	NULL		ascii	ascii_bin	NULL
            COLUMN	user_status_history	enrollment_start_date	5	date	date	NULL	NULL	NULL	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	user_status_history	enrollment_end_date	6	date	date	NULL	NULL	NULL	NULL	YES	NULL		NULL	NULL	NULL
            COLUMN	user_status_history	recorded_by_staff_id	7	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            COLUMN	user_status_history	recorded_at_epoch_ms	8	bigint	bigint(20)	NULL	19	0	NULL	NO	NULL		NULL	NULL	NULL
            KEY_COLUMN	attendance	fk_attendance_created_by_staff_id	1	created_by_staff_id	jobridge_attendance_test	staff	id	1
            KEY_COLUMN	attendance	fk_attendance_deleted_by_staff_id	1	deleted_by_staff_id	jobridge_attendance_test	staff	id	1
            KEY_COLUMN	attendance	fk_attendance_terminal_id	1	terminal_id	jobridge_attendance_test	terminals	id	1
            KEY_COLUMN	attendance	fk_attendance_updated_by_staff_id	1	updated_by_staff_id	jobridge_attendance_test	staff	id	1
            KEY_COLUMN	attendance	fk_attendance_user_id	1	user_id	jobridge_attendance_test	users	id	1
            KEY_COLUMN	attendance	PRIMARY	1	id	NULL	NULL	NULL	NULL
            KEY_COLUMN	attendance	uq_attendance_active	1	user_id	NULL	NULL	NULL	NULL
            KEY_COLUMN	attendance	uq_attendance_active	2	attendance_date	NULL	NULL	NULL	NULL
            KEY_COLUMN	attendance	uq_attendance_active	3	active_slot	NULL	NULL	NULL	NULL
            KEY_COLUMN	attendance_history	fk_attendance_history_attendance_id	1	attendance_id	jobridge_attendance_test	attendance	id	1
            KEY_COLUMN	attendance_history	fk_attendance_history_staff_id	1	staff_id	jobridge_attendance_test	staff	id	1
            KEY_COLUMN	attendance_history	PRIMARY	1	id	NULL	NULL	NULL	NULL
            KEY_COLUMN	backup_history	fk_backup_history_executed_by_staff_id	1	executed_by_staff_id	jobridge_attendance_test	staff	id	1
            KEY_COLUMN	backup_history	PRIMARY	1	id	NULL	NULL	NULL	NULL
            KEY_COLUMN	daily_schedules	fk_daily_schedules_updated_by_staff_id	1	updated_by_staff_id	jobridge_attendance_test	staff	id	1
            KEY_COLUMN	daily_schedules	fk_daily_schedules_user_id	1	user_id	jobridge_attendance_test	users	id	1
            KEY_COLUMN	daily_schedules	PRIMARY	1	id	NULL	NULL	NULL	NULL
            KEY_COLUMN	daily_schedules	uq_daily_schedules_user_date	1	user_id	NULL	NULL	NULL	NULL
            KEY_COLUMN	daily_schedules	uq_daily_schedules_user_date	2	schedule_date	NULL	NULL	NULL	NULL
            KEY_COLUMN	flyway_schema_history	PRIMARY	1	installed_rank	NULL	NULL	NULL	NULL
            KEY_COLUMN	operation_logs	PRIMARY	1	id	NULL	NULL	NULL	NULL
            KEY_COLUMN	qr_credentials	fk_qr_credentials_issued_by_staff_id	1	issued_by_staff_id	jobridge_attendance_test	staff	id	1
            KEY_COLUMN	qr_credentials	fk_qr_credentials_revoked_by_staff_id	1	revoked_by_staff_id	jobridge_attendance_test	staff	id	1
            KEY_COLUMN	qr_credentials	fk_qr_credentials_user_id	1	user_id	jobridge_attendance_test	users	id	1
            KEY_COLUMN	qr_credentials	PRIMARY	1	id	NULL	NULL	NULL	NULL
            KEY_COLUMN	qr_credentials	uq_qr_credentials_active	1	user_id	NULL	NULL	NULL	NULL
            KEY_COLUMN	qr_credentials	uq_qr_credentials_active	2	active_slot	NULL	NULL	NULL	NULL
            KEY_COLUMN	qr_credentials	uq_qr_credentials_token_hash	1	token_hash	NULL	NULL	NULL	NULL
            KEY_COLUMN	qr_requests	fk_qr_requests_attendance_id	1	attendance_id	jobridge_attendance_test	attendance	id	1
            KEY_COLUMN	qr_requests	fk_qr_requests_terminal_id	1	terminal_id	jobridge_attendance_test	terminals	id	1
            KEY_COLUMN	qr_requests	fk_qr_requests_user_id	1	user_id	jobridge_attendance_test	users	id	1
            KEY_COLUMN	qr_requests	PRIMARY	1	request_id	NULL	NULL	NULL	NULL
            KEY_COLUMN	qr_scan_state	fk_qr_scan_state_user_id	1	user_id	jobridge_attendance_test	users	id	1
            KEY_COLUMN	qr_scan_state	PRIMARY	1	user_id	NULL	NULL	NULL	NULL
            KEY_COLUMN	qr_terminal_guard	fk_qr_terminal_guard_terminal_id	1	terminal_id	jobridge_attendance_test	terminals	id	1
            KEY_COLUMN	qr_terminal_guard	PRIMARY	1	terminal_id	NULL	NULL	NULL	NULL
            KEY_COLUMN	settings	fk_settings_updated_by_staff_id	1	updated_by_staff_id	jobridge_attendance_test	staff	id	1
            KEY_COLUMN	settings	PRIMARY	1	key	NULL	NULL	NULL	NULL
            KEY_COLUMN	staff	PRIMARY	1	id	NULL	NULL	NULL	NULL
            KEY_COLUMN	staff	uq_staff_login_id	1	login_id	NULL	NULL	NULL	NULL
            KEY_COLUMN	terminals	fk_terminals_registered_by_staff_id	1	registered_by_staff_id	jobridge_attendance_test	staff	id	1
            KEY_COLUMN	terminals	fk_terminals_revoked_by_staff_id	1	revoked_by_staff_id	jobridge_attendance_test	staff	id	1
            KEY_COLUMN	terminals	PRIMARY	1	id	NULL	NULL	NULL	NULL
            KEY_COLUMN	terminals	uq_terminals_token_hash	1	token_hash	NULL	NULL	NULL	NULL
            KEY_COLUMN	users	PRIMARY	1	id	NULL	NULL	NULL	NULL
            KEY_COLUMN	user_schedules	fk_user_schedules_updated_by_staff_id	1	updated_by_staff_id	jobridge_attendance_test	staff	id	1
            KEY_COLUMN	user_schedules	fk_user_schedules_user_id	1	user_id	jobridge_attendance_test	users	id	1
            KEY_COLUMN	user_schedules	PRIMARY	1	id	NULL	NULL	NULL	NULL
            KEY_COLUMN	user_schedules	uq_user_schedules_user_date	1	user_id	NULL	NULL	NULL	NULL
            KEY_COLUMN	user_schedules	uq_user_schedules_user_date	2	effective_from_date	NULL	NULL	NULL	NULL
            KEY_COLUMN	user_status_history	fk_user_status_history_recorded_by_staff_id	1	recorded_by_staff_id	jobridge_attendance_test	staff	id	1
            KEY_COLUMN	user_status_history	fk_user_status_history_user_id	1	user_id	jobridge_attendance_test	users	id	1
            KEY_COLUMN	user_status_history	PRIMARY	1	id	NULL	NULL	NULL	NULL
            REFERENCE	attendance	fk_attendance_created_by_staff_id	RESTRICT	RESTRICT	staff	jobridge_attendance_test	NONE
            REFERENCE	attendance	fk_attendance_deleted_by_staff_id	RESTRICT	RESTRICT	staff	jobridge_attendance_test	NONE
            REFERENCE	attendance	fk_attendance_terminal_id	RESTRICT	RESTRICT	terminals	jobridge_attendance_test	NONE
            REFERENCE	attendance	fk_attendance_updated_by_staff_id	RESTRICT	RESTRICT	staff	jobridge_attendance_test	NONE
            REFERENCE	attendance	fk_attendance_user_id	RESTRICT	RESTRICT	users	jobridge_attendance_test	NONE
            REFERENCE	attendance_history	fk_attendance_history_attendance_id	RESTRICT	RESTRICT	attendance	jobridge_attendance_test	NONE
            REFERENCE	attendance_history	fk_attendance_history_staff_id	RESTRICT	RESTRICT	staff	jobridge_attendance_test	NONE
            REFERENCE	backup_history	fk_backup_history_executed_by_staff_id	RESTRICT	RESTRICT	staff	jobridge_attendance_test	NONE
            REFERENCE	daily_schedules	fk_daily_schedules_updated_by_staff_id	RESTRICT	RESTRICT	staff	jobridge_attendance_test	NONE
            REFERENCE	daily_schedules	fk_daily_schedules_user_id	RESTRICT	RESTRICT	users	jobridge_attendance_test	NONE
            REFERENCE	qr_credentials	fk_qr_credentials_issued_by_staff_id	RESTRICT	RESTRICT	staff	jobridge_attendance_test	NONE
            REFERENCE	qr_credentials	fk_qr_credentials_revoked_by_staff_id	RESTRICT	RESTRICT	staff	jobridge_attendance_test	NONE
            REFERENCE	qr_credentials	fk_qr_credentials_user_id	RESTRICT	RESTRICT	users	jobridge_attendance_test	NONE
            REFERENCE	qr_requests	fk_qr_requests_attendance_id	RESTRICT	RESTRICT	attendance	jobridge_attendance_test	NONE
            REFERENCE	qr_requests	fk_qr_requests_terminal_id	RESTRICT	RESTRICT	terminals	jobridge_attendance_test	NONE
            REFERENCE	qr_requests	fk_qr_requests_user_id	RESTRICT	RESTRICT	users	jobridge_attendance_test	NONE
            REFERENCE	qr_scan_state	fk_qr_scan_state_user_id	RESTRICT	RESTRICT	users	jobridge_attendance_test	NONE
            REFERENCE	qr_terminal_guard	fk_qr_terminal_guard_terminal_id	RESTRICT	RESTRICT	terminals	jobridge_attendance_test	NONE
            REFERENCE	settings	fk_settings_updated_by_staff_id	RESTRICT	RESTRICT	staff	jobridge_attendance_test	NONE
            REFERENCE	terminals	fk_terminals_registered_by_staff_id	RESTRICT	RESTRICT	staff	jobridge_attendance_test	NONE
            REFERENCE	terminals	fk_terminals_revoked_by_staff_id	RESTRICT	RESTRICT	staff	jobridge_attendance_test	NONE
            REFERENCE	user_schedules	fk_user_schedules_updated_by_staff_id	RESTRICT	RESTRICT	staff	jobridge_attendance_test	NONE
            REFERENCE	user_schedules	fk_user_schedules_user_id	RESTRICT	RESTRICT	users	jobridge_attendance_test	NONE
            REFERENCE	user_status_history	fk_user_status_history_recorded_by_staff_id	RESTRICT	RESTRICT	staff	jobridge_attendance_test	NONE
            REFERENCE	user_status_history	fk_user_status_history_user_id	RESTRICT	RESTRICT	users	jobridge_attendance_test	NONE
            CHECK	attendance	chk_attendance_actual_order	`actual_end_at_epoch_s` is null or `actual_start_at_epoch_s` is not null and `actual_end_at_epoch_s` >= `actual_start_at_epoch_s`
            CHECK	attendance	chk_attendance_actual_shape	`attendance_type` = 'ABSENT' and `actual_start_at_epoch_s` is null and `actual_end_at_epoch_s` is null and `start_method` is null and `end_method` is null or `attendance_type` in ('ONSITE','REMOTE') and `actual_start_at_epoch_s` is not null and `start_method` is not null and (`actual_end_at_epoch_s` is null and `end_method` is null or `actual_end_at_epoch_s` is not null and `end_method` is not null)
            CHECK	attendance	chk_attendance_attendance_type	`attendance_type` in ('ONSITE','REMOTE','ABSENT')
            CHECK	attendance	chk_attendance_delete_fields	`is_deleted` = 0 and `deleted_at_epoch_ms` is null and `deleted_by_staff_id` is null or `is_deleted` = 1 and `deleted_at_epoch_ms` is not null and `deleted_by_staff_id` is not null
            CHECK	attendance	chk_attendance_end_method	`end_method` is null or `end_method` in ('QR','MANUAL')
            CHECK	attendance	chk_attendance_is_deleted	`is_deleted` in (0,1)
            CHECK	attendance	chk_attendance_remote_method	`attendance_type` <> 'REMOTE' or `start_method` is not null and `start_method` = 'MANUAL' and (`end_method` is null or `end_method` = 'MANUAL')
            CHECK	attendance	chk_attendance_scheduled_end_time	`scheduled_end_time` is null or `scheduled_end_time` between '00:00:00' and '23:59:00' and second(`scheduled_end_time`) = 0
            CHECK	attendance	chk_attendance_scheduled_start_time	`scheduled_start_time` is null or `scheduled_start_time` between '00:00:00' and '23:59:00' and second(`scheduled_start_time`) = 0
            CHECK	attendance	chk_attendance_schedule_source	`schedule_source` in ('BASE','DAILY','CORRECTION','UNSET')
            CHECK	attendance	chk_attendance_schedule_unset	`schedule_source` <> 'UNSET' or `scheduled_start_time` is null and `scheduled_end_time` is null
            CHECK	attendance	chk_attendance_start_method	`start_method` is null or `start_method` in ('QR','MANUAL')
            CHECK	attendance	chk_attendance_time_order	`scheduled_start_time` is null or `scheduled_end_time` is null or `scheduled_start_time` <= `scheduled_end_time`
            CHECK	attendance	chk_attendance_version	`version` >= 1
            CHECK	attendance_history	chk_attendance_history_after_json	json_valid(`after_data`) = 1
            CHECK	attendance_history	chk_attendance_history_before_json	`before_data` is null or json_valid(`before_data`) = 1
            CHECK	attendance_history	chk_attendance_history_before_presence	`operation_type` = 'CREATE' and `before_data` is null or `operation_type` <> 'CREATE' and `before_data` is not null
            CHECK	attendance_history	chk_attendance_history_operation_type	`operation_type` in ('CREATE','CORRECT','DELETE','RESTORE')
            CHECK	backup_history	chk_backup_history_execution_type	`execution_type` in ('AUTO','MANUAL')
            CHECK	backup_history	chk_backup_history_file_hash	`file_hash` is null or `file_hash` regexp '^[0-9a-f]{64}$'
            CHECK	backup_history	chk_backup_history_file_size	`file_size` is null or `file_size` >= 0
            CHECK	backup_history	chk_backup_history_result	`result` in ('RUNNING','SUCCESS','FAILURE')
            CHECK	daily_schedules	chk_daily_schedules_end_time	`end_time` is null or `end_time` between '00:00:00' and '23:59:00' and second(`end_time`) = 0
            CHECK	daily_schedules	chk_daily_schedules_start_time	`start_time` is null or `start_time` between '00:00:00' and '23:59:00' and second(`start_time`) = 0
            CHECK	daily_schedules	chk_daily_schedules_time_order	`start_time` is null or `end_time` is null or `start_time` <= `end_time`
            CHECK	daily_schedules	chk_daily_schedules_version	`version` >= 1
            CHECK	operation_logs	chk_operation_logs_result	`result` in ('SUCCESS','FAILURE')
            CHECK	qr_credentials	chk_qr_credentials_revoked_order	`revoked_at_epoch_ms` is null or `revoked_at_epoch_ms` >= `issued_at_epoch_ms`
            CHECK	qr_credentials	chk_qr_credentials_token_hash	`token_hash` regexp '^[0-9a-f]{64}$'
            CHECK	qr_requests	chk_qr_requests_request_fingerprint	`request_fingerprint` regexp '^[0-9a-f]{64}$'
            CHECK	qr_requests	chk_qr_requests_result_shape	`result_type` is null and `actual_at_epoch_s` is null or `result_type` is not null and `user_id` is not null and `attendance_id` is not null and `actual_at_epoch_s` is not null and `result_snapshot` is not null
            CHECK	qr_requests	chk_qr_requests_result_type	`result_type` is null or `result_type` in ('CHECK_IN','CHECK_OUT')
            CHECK	qr_requests	chk_qr_requests_snapshot_json	`result_snapshot` is null or json_valid(`result_snapshot`) = 1
            CHECK	qr_terminal_guard	chk_qr_terminal_guard_fingerprint	`pending_fingerprint` is null or `pending_fingerprint` regexp '^[0-9a-f]{64}$'
            CHECK	qr_terminal_guard	chk_qr_terminal_guard_hash	`pending_request_hash` is null or `pending_request_hash` regexp '^[0-9a-f]{64}$'
            CHECK	qr_terminal_guard	chk_qr_terminal_guard_pending_all_or_none	`pending_request_hash` is null and `pending_fingerprint` is null and `pending_since_epoch_ms` is null or `pending_request_hash` is not null and `pending_fingerprint` is not null and `pending_since_epoch_ms` is not null and `pending_since_epoch_ms` >= 0 and `pending_since_epoch_ms` <= `updated_at_epoch_ms`
            CHECK	qr_terminal_guard	chk_qr_terminal_guard_reason	`stop_reason` is null or `stop_reason` in ('INITIAL','INCONSISTENT','UNCERTAIN','RECOVERY','ADMINISTRATOR')
            CHECK	qr_terminal_guard	chk_qr_terminal_guard_shape	`guard_state` = 'READY' and `pending_request_hash` is null and `stop_reason` is null or `guard_state` in ('RESERVED','PROCESSING','RESULT_READY') and `pending_request_hash` is not null and `stop_reason` is null or `guard_state` = 'BLOCKED' and `stop_reason` is not null
            CHECK	qr_terminal_guard	chk_qr_terminal_guard_state	`guard_state` in ('READY','RESERVED','PROCESSING','RESULT_READY','BLOCKED')
            CHECK	qr_terminal_guard	chk_qr_terminal_guard_times	`updated_at_epoch_ms` >= 0
            CHECK	qr_terminal_guard	chk_qr_terminal_guard_version	`version` >= 1
            CHECK	settings	chk_settings_version	`version` >= 1
            CHECK	staff	chk_staff_auth_version	`auth_version` >= 1
            CHECK	staff	chk_staff_failed_login_count	`failed_login_count` >= 0
            CHECK	staff	chk_staff_is_active	`is_active` in (0,1)
            CHECK	staff	chk_staff_login_id	`login_id` regexp '^[a-z0-9._-]{1,64}$' and char_length(`login_id`) = char_length(trim(`login_id`))
            CHECK	staff	chk_staff_must_change_password	`must_change_password` in (0,1)
            CHECK	staff	chk_staff_role	`role` in ('ADMIN','STAFF')
            CHECK	staff	chk_staff_version	`version` >= 1
            CHECK	terminals	chk_terminals_expiry	`expires_at_epoch_ms` > `issued_at_epoch_ms`
            CHECK	terminals	chk_terminals_is_active	`is_active` in (0,1)
            CHECK	terminals	chk_terminals_revoked_order	`revoked_at_epoch_ms` is null or `revoked_at_epoch_ms` >= `issued_at_epoch_ms`
            CHECK	terminals	chk_terminals_token_hash	`token_hash` regexp '^[0-9a-f]{64}$'
            CHECK	terminals	chk_terminals_version	`version` >= 1
            CHECK	users	chk_users_period	`enrollment_end_date` is null or `enrollment_end_date` >= `enrollment_start_date`
            CHECK	users	chk_users_status	`status` in ('ACTIVE','SUSPENDED','GRADUATED','ENDED')
            CHECK	users	chk_users_version	`version` >= 1
            CHECK	user_schedules	chk_user_schedules_end_time	`end_time` is null or `end_time` between '00:00:00' and '23:59:00' and second(`end_time`) = 0
            CHECK	user_schedules	chk_user_schedules_start_time	`start_time` is null or `start_time` between '00:00:00' and '23:59:00' and second(`start_time`) = 0
            CHECK	user_schedules	chk_user_schedules_time_order	`start_time` is null or `end_time` is null or `start_time` <= `end_time`
            CHECK	user_schedules	chk_user_schedules_version	`version` >= 1
            CHECK	user_status_history	chk_user_status_history_period	`enrollment_end_date` is null or `enrollment_end_date` >= `enrollment_start_date`
            CHECK	user_status_history	chk_user_status_history_status	`status` in ('ACTIVE','SUSPENDED','GRADUATED','ENDED')
            CONSTRAINT	attendance	chk_attendance_actual_order	CHECK
            CONSTRAINT	attendance	chk_attendance_actual_shape	CHECK
            CONSTRAINT	attendance	chk_attendance_attendance_type	CHECK
            CONSTRAINT	attendance	chk_attendance_delete_fields	CHECK
            CONSTRAINT	attendance	chk_attendance_end_method	CHECK
            CONSTRAINT	attendance	chk_attendance_is_deleted	CHECK
            CONSTRAINT	attendance	chk_attendance_remote_method	CHECK
            CONSTRAINT	attendance	chk_attendance_scheduled_end_time	CHECK
            CONSTRAINT	attendance	chk_attendance_scheduled_start_time	CHECK
            CONSTRAINT	attendance	chk_attendance_schedule_source	CHECK
            CONSTRAINT	attendance	chk_attendance_schedule_unset	CHECK
            CONSTRAINT	attendance	chk_attendance_start_method	CHECK
            CONSTRAINT	attendance	chk_attendance_time_order	CHECK
            CONSTRAINT	attendance	chk_attendance_version	CHECK
            CONSTRAINT	attendance	fk_attendance_created_by_staff_id	FOREIGN KEY
            CONSTRAINT	attendance	fk_attendance_deleted_by_staff_id	FOREIGN KEY
            CONSTRAINT	attendance	fk_attendance_terminal_id	FOREIGN KEY
            CONSTRAINT	attendance	fk_attendance_updated_by_staff_id	FOREIGN KEY
            CONSTRAINT	attendance	fk_attendance_user_id	FOREIGN KEY
            CONSTRAINT	attendance	PRIMARY	PRIMARY KEY
            CONSTRAINT	attendance	uq_attendance_active	UNIQUE
            CONSTRAINT	attendance_history	chk_attendance_history_after_json	CHECK
            CONSTRAINT	attendance_history	chk_attendance_history_before_json	CHECK
            CONSTRAINT	attendance_history	chk_attendance_history_before_presence	CHECK
            CONSTRAINT	attendance_history	chk_attendance_history_operation_type	CHECK
            CONSTRAINT	attendance_history	fk_attendance_history_attendance_id	FOREIGN KEY
            CONSTRAINT	attendance_history	fk_attendance_history_staff_id	FOREIGN KEY
            CONSTRAINT	attendance_history	PRIMARY	PRIMARY KEY
            CONSTRAINT	backup_history	chk_backup_history_execution_type	CHECK
            CONSTRAINT	backup_history	chk_backup_history_file_hash	CHECK
            CONSTRAINT	backup_history	chk_backup_history_file_size	CHECK
            CONSTRAINT	backup_history	chk_backup_history_result	CHECK
            CONSTRAINT	backup_history	fk_backup_history_executed_by_staff_id	FOREIGN KEY
            CONSTRAINT	backup_history	PRIMARY	PRIMARY KEY
            CONSTRAINT	daily_schedules	chk_daily_schedules_end_time	CHECK
            CONSTRAINT	daily_schedules	chk_daily_schedules_start_time	CHECK
            CONSTRAINT	daily_schedules	chk_daily_schedules_time_order	CHECK
            CONSTRAINT	daily_schedules	chk_daily_schedules_version	CHECK
            CONSTRAINT	daily_schedules	fk_daily_schedules_updated_by_staff_id	FOREIGN KEY
            CONSTRAINT	daily_schedules	fk_daily_schedules_user_id	FOREIGN KEY
            CONSTRAINT	daily_schedules	PRIMARY	PRIMARY KEY
            CONSTRAINT	daily_schedules	uq_daily_schedules_user_date	UNIQUE
            CONSTRAINT	flyway_schema_history	PRIMARY	PRIMARY KEY
            CONSTRAINT	operation_logs	chk_operation_logs_result	CHECK
            CONSTRAINT	operation_logs	PRIMARY	PRIMARY KEY
            CONSTRAINT	qr_credentials	chk_qr_credentials_revoked_order	CHECK
            CONSTRAINT	qr_credentials	chk_qr_credentials_token_hash	CHECK
            CONSTRAINT	qr_credentials	fk_qr_credentials_issued_by_staff_id	FOREIGN KEY
            CONSTRAINT	qr_credentials	fk_qr_credentials_revoked_by_staff_id	FOREIGN KEY
            CONSTRAINT	qr_credentials	fk_qr_credentials_user_id	FOREIGN KEY
            CONSTRAINT	qr_credentials	PRIMARY	PRIMARY KEY
            CONSTRAINT	qr_credentials	uq_qr_credentials_active	UNIQUE
            CONSTRAINT	qr_credentials	uq_qr_credentials_token_hash	UNIQUE
            CONSTRAINT	qr_requests	chk_qr_requests_request_fingerprint	CHECK
            CONSTRAINT	qr_requests	chk_qr_requests_result_shape	CHECK
            CONSTRAINT	qr_requests	chk_qr_requests_result_type	CHECK
            CONSTRAINT	qr_requests	chk_qr_requests_snapshot_json	CHECK
            CONSTRAINT	qr_requests	fk_qr_requests_attendance_id	FOREIGN KEY
            CONSTRAINT	qr_requests	fk_qr_requests_terminal_id	FOREIGN KEY
            CONSTRAINT	qr_requests	fk_qr_requests_user_id	FOREIGN KEY
            CONSTRAINT	qr_requests	PRIMARY	PRIMARY KEY
            CONSTRAINT	qr_scan_state	fk_qr_scan_state_user_id	FOREIGN KEY
            CONSTRAINT	qr_scan_state	PRIMARY	PRIMARY KEY
            CONSTRAINT	qr_terminal_guard	chk_qr_terminal_guard_fingerprint	CHECK
            CONSTRAINT	qr_terminal_guard	chk_qr_terminal_guard_hash	CHECK
            CONSTRAINT	qr_terminal_guard	chk_qr_terminal_guard_pending_all_or_none	CHECK
            CONSTRAINT	qr_terminal_guard	chk_qr_terminal_guard_reason	CHECK
            CONSTRAINT	qr_terminal_guard	chk_qr_terminal_guard_shape	CHECK
            CONSTRAINT	qr_terminal_guard	chk_qr_terminal_guard_state	CHECK
            CONSTRAINT	qr_terminal_guard	chk_qr_terminal_guard_times	CHECK
            CONSTRAINT	qr_terminal_guard	chk_qr_terminal_guard_version	CHECK
            CONSTRAINT	qr_terminal_guard	fk_qr_terminal_guard_terminal_id	FOREIGN KEY
            CONSTRAINT	qr_terminal_guard	PRIMARY	PRIMARY KEY
            CONSTRAINT	settings	chk_settings_version	CHECK
            CONSTRAINT	settings	fk_settings_updated_by_staff_id	FOREIGN KEY
            CONSTRAINT	settings	PRIMARY	PRIMARY KEY
            CONSTRAINT	staff	chk_staff_auth_version	CHECK
            CONSTRAINT	staff	chk_staff_failed_login_count	CHECK
            CONSTRAINT	staff	chk_staff_is_active	CHECK
            CONSTRAINT	staff	chk_staff_login_id	CHECK
            CONSTRAINT	staff	chk_staff_must_change_password	CHECK
            CONSTRAINT	staff	chk_staff_role	CHECK
            CONSTRAINT	staff	chk_staff_version	CHECK
            CONSTRAINT	staff	PRIMARY	PRIMARY KEY
            CONSTRAINT	staff	uq_staff_login_id	UNIQUE
            CONSTRAINT	terminals	chk_terminals_expiry	CHECK
            CONSTRAINT	terminals	chk_terminals_is_active	CHECK
            CONSTRAINT	terminals	chk_terminals_revoked_order	CHECK
            CONSTRAINT	terminals	chk_terminals_token_hash	CHECK
            CONSTRAINT	terminals	chk_terminals_version	CHECK
            CONSTRAINT	terminals	fk_terminals_registered_by_staff_id	FOREIGN KEY
            CONSTRAINT	terminals	fk_terminals_revoked_by_staff_id	FOREIGN KEY
            CONSTRAINT	terminals	PRIMARY	PRIMARY KEY
            CONSTRAINT	terminals	uq_terminals_token_hash	UNIQUE
            CONSTRAINT	users	chk_users_period	CHECK
            CONSTRAINT	users	chk_users_status	CHECK
            CONSTRAINT	users	chk_users_version	CHECK
            CONSTRAINT	users	PRIMARY	PRIMARY KEY
            CONSTRAINT	user_schedules	chk_user_schedules_end_time	CHECK
            CONSTRAINT	user_schedules	chk_user_schedules_start_time	CHECK
            CONSTRAINT	user_schedules	chk_user_schedules_time_order	CHECK
            CONSTRAINT	user_schedules	chk_user_schedules_version	CHECK
            CONSTRAINT	user_schedules	fk_user_schedules_updated_by_staff_id	FOREIGN KEY
            CONSTRAINT	user_schedules	fk_user_schedules_user_id	FOREIGN KEY
            CONSTRAINT	user_schedules	PRIMARY	PRIMARY KEY
            CONSTRAINT	user_schedules	uq_user_schedules_user_date	UNIQUE
            CONSTRAINT	user_status_history	chk_user_status_history_period	CHECK
            CONSTRAINT	user_status_history	chk_user_status_history_status	CHECK
            CONSTRAINT	user_status_history	fk_user_status_history_recorded_by_staff_id	FOREIGN KEY
            CONSTRAINT	user_status_history	fk_user_status_history_user_id	FOREIGN KEY
            CONSTRAINT	user_status_history	PRIMARY	PRIMARY KEY
            INDEX	attendance	idx_attendance_created_by_staff_id	1	BTREE			NO	1	created_by_staff_id	A	NULL	NULL
            INDEX	attendance	idx_attendance_date_active_user	1	BTREE			NO	1	attendance_date	A	NULL	NULL
            INDEX	attendance	idx_attendance_date_active_user	1	BTREE			NO	2	is_deleted	A	NULL	NULL
            INDEX	attendance	idx_attendance_date_active_user	1	BTREE			NO	3	user_id	A	NULL	NULL
            INDEX	attendance	idx_attendance_deleted_by_staff_id	1	BTREE			NO	1	deleted_by_staff_id	A	NULL	NULL
            INDEX	attendance	idx_attendance_terminal_id	1	BTREE			NO	1	terminal_id	A	NULL	NULL
            INDEX	attendance	idx_attendance_updated_by_staff_id	1	BTREE			NO	1	updated_by_staff_id	A	NULL	NULL
            INDEX	attendance	idx_attendance_user_id	1	BTREE			NO	1	user_id	A	NULL	NULL
            INDEX	attendance	PRIMARY	0	BTREE			NO	1	id	A	NULL	NULL
            INDEX	attendance	uq_attendance_active	0	BTREE			NO	1	user_id	A	NULL	NULL
            INDEX	attendance	uq_attendance_active	0	BTREE			NO	2	attendance_date	A	NULL	NULL
            INDEX	attendance	uq_attendance_active	0	BTREE			NO	3	active_slot	A	NULL	NULL
            INDEX	attendance_history	idx_attendance_history_attendance_time	1	BTREE			NO	1	attendance_id	A	NULL	NULL
            INDEX	attendance_history	idx_attendance_history_attendance_time	1	BTREE			NO	2	operated_at_epoch_ms	A	NULL	NULL
            INDEX	attendance_history	idx_attendance_history_attendance_time	1	BTREE			NO	3	id	A	NULL	NULL
            INDEX	attendance_history	idx_attendance_history_staff_id	1	BTREE			NO	1	staff_id	A	NULL	NULL
            INDEX	attendance_history	PRIMARY	0	BTREE			NO	1	id	A	NULL	NULL
            INDEX	backup_history	idx_backup_history_executed_by_staff_id	1	BTREE			NO	1	executed_by_staff_id	A	NULL	NULL
            INDEX	backup_history	idx_backup_history_started	1	BTREE			NO	1	started_at_epoch_ms	A	NULL	NULL
            INDEX	backup_history	idx_backup_history_started	1	BTREE			NO	2	id	A	NULL	NULL
            INDEX	backup_history	PRIMARY	0	BTREE			NO	1	id	A	NULL	NULL
            INDEX	daily_schedules	idx_daily_schedules_updated_by_staff_id	1	BTREE			NO	1	updated_by_staff_id	A	NULL	NULL
            INDEX	daily_schedules	PRIMARY	0	BTREE			NO	1	id	A	NULL	NULL
            INDEX	daily_schedules	uq_daily_schedules_user_date	0	BTREE			NO	1	user_id	A	NULL	NULL
            INDEX	daily_schedules	uq_daily_schedules_user_date	0	BTREE			NO	2	schedule_date	A	NULL	NULL
            INDEX	flyway_schema_history	flyway_schema_history_s_idx	1	BTREE			NO	1	success	A	NULL	NULL
            INDEX	flyway_schema_history	PRIMARY	0	BTREE			NO	1	installed_rank	A	NULL	NULL
            INDEX	operation_logs	idx_operation_logs_time	1	BTREE			NO	1	operated_at_epoch_ms	A	NULL	NULL
            INDEX	operation_logs	idx_operation_logs_time	1	BTREE			NO	2	id	A	NULL	NULL
            INDEX	operation_logs	PRIMARY	0	BTREE			NO	1	id	A	NULL	NULL
            INDEX	qr_credentials	idx_qr_credentials_issued_by_staff_id	1	BTREE			NO	1	issued_by_staff_id	A	NULL	NULL
            INDEX	qr_credentials	idx_qr_credentials_revoked_by_staff_id	1	BTREE			NO	1	revoked_by_staff_id	A	NULL	NULL
            INDEX	qr_credentials	idx_qr_credentials_user_id	1	BTREE			NO	1	user_id	A	NULL	NULL
            INDEX	qr_credentials	PRIMARY	0	BTREE			NO	1	id	A	NULL	NULL
            INDEX	qr_credentials	uq_qr_credentials_active	0	BTREE			NO	1	user_id	A	NULL	NULL
            INDEX	qr_credentials	uq_qr_credentials_active	0	BTREE			NO	2	active_slot	A	NULL	NULL
            INDEX	qr_credentials	uq_qr_credentials_token_hash	0	BTREE			NO	1	token_hash	A	NULL	NULL
            INDEX	qr_requests	idx_qr_requests_attendance_id	1	BTREE			NO	1	attendance_id	A	NULL	NULL
            INDEX	qr_requests	idx_qr_requests_processed	1	BTREE			NO	1	processed_at_epoch_ms	A	NULL	NULL
            INDEX	qr_requests	idx_qr_requests_terminal_id	1	BTREE			NO	1	terminal_id	A	NULL	NULL
            INDEX	qr_requests	idx_qr_requests_user_id	1	BTREE			NO	1	user_id	A	NULL	NULL
            INDEX	qr_requests	PRIMARY	0	BTREE			NO	1	request_id	A	NULL	NULL
            INDEX	qr_scan_state	PRIMARY	0	BTREE			NO	1	user_id	A	NULL	NULL
            INDEX	qr_terminal_guard	PRIMARY	0	BTREE			NO	1	terminal_id	A	NULL	NULL
            INDEX	settings	idx_settings_updated_by_staff_id	1	BTREE			NO	1	updated_by_staff_id	A	NULL	NULL
            INDEX	settings	PRIMARY	0	BTREE			NO	1	key	A	NULL	NULL
            INDEX	staff	PRIMARY	0	BTREE			NO	1	id	A	NULL	NULL
            INDEX	staff	uq_staff_login_id	0	BTREE			NO	1	login_id	A	NULL	NULL
            INDEX	terminals	idx_terminals_registered_by_staff_id	1	BTREE			NO	1	registered_by_staff_id	A	NULL	NULL
            INDEX	terminals	idx_terminals_revoked_by_staff_id	1	BTREE			NO	1	revoked_by_staff_id	A	NULL	NULL
            INDEX	terminals	PRIMARY	0	BTREE			NO	1	id	A	NULL	NULL
            INDEX	terminals	uq_terminals_token_hash	0	BTREE			NO	1	token_hash	A	NULL	NULL
            INDEX	users	idx_users_status	1	BTREE			NO	1	status	A	NULL	NULL
            INDEX	users	PRIMARY	0	BTREE			NO	1	id	A	NULL	NULL
            INDEX	user_schedules	idx_user_schedules_updated_by_staff_id	1	BTREE			NO	1	updated_by_staff_id	A	NULL	NULL
            INDEX	user_schedules	PRIMARY	0	BTREE			NO	1	id	A	NULL	NULL
            INDEX	user_schedules	uq_user_schedules_user_date	0	BTREE			NO	1	user_id	A	NULL	NULL
            INDEX	user_schedules	uq_user_schedules_user_date	0	BTREE			NO	2	effective_from_date	A	NULL	NULL
            INDEX	user_status_history	idx_user_status_history_recorded_by_staff_id	1	BTREE			NO	1	recorded_by_staff_id	A	NULL	NULL
            INDEX	user_status_history	idx_user_status_history_user_effective	1	BTREE			NO	1	user_id	A	NULL	NULL
            INDEX	user_status_history	idx_user_status_history_user_effective	1	BTREE			NO	2	effective_from_date	A	NULL	NULL
            INDEX	user_status_history	idx_user_status_history_user_effective	1	BTREE			NO	3	recorded_at_epoch_ms	A	NULL	NULL
            INDEX	user_status_history	idx_user_status_history_user_effective	1	BTREE			NO	4	id	A	NULL	NULL
            INDEX	user_status_history	PRIMARY	0	BTREE			NO	1	id	A	NULL	NULL
            HISTORY	1	001	create master tables	SQL	db/migration/V001__create_master_tables.sql	-735003332	<fixture-actor>	<fixture-timestamp>	17	1
            HISTORY	2	002	create schedule tables	SQL	db/migration/V002__create_schedule_tables.sql	-1054180723	<fixture-actor>	<fixture-timestamp>	14	1
            HISTORY	3	003	create attendance tables	SQL	db/migration/V003__create_attendance_tables.sql	-846848979	<fixture-actor>	<fixture-timestamp>	12	1
            HISTORY	4	004	create qr tables	SQL	db/migration/V004__create_qr_tables.sql	-987599104	<fixture-actor>	<fixture-timestamp>	14	1
            HISTORY	5	005	create operation tables	SQL	db/migration/V005__create_operation_tables.sql	187240470	<fixture-actor>	<fixture-timestamp>	12	1
            HISTORY	6	006	create qr terminal guard	SQL	db/migration/V006__create_qr_terminal_guard.sql	-2071509815	<fixture-actor>	<fixture-timestamp>	9	1
            """;

    private static ResultSet rows(List<Object[]> data) throws SQLException {
        return rows(data, false);
    }

    private static ResultSet rows(List<Object[]> data, boolean tsv) throws SQLException {
        var cursor = new AtomicInteger(-1);
        ResultSet rows = mock(ResultSet.class);
        when(rows.next()).thenAnswer(ignored -> cursor.incrementAndGet() < data.size());
        when(rows.getObject(anyInt(), any(Class.class))).thenAnswer(call -> {
            Object value = data.get(cursor.get())[call.<Integer>getArgument(0) - 1];
            if (tsv && value instanceof String field && Integer.class.equals(call.getArgument(1))) {
                return Integer.valueOf(field);
            }
            return value;
        });
        when(rows.getString(anyInt())).thenAnswer(call -> data.get(cursor.get())[call.<Integer>getArgument(0) - 1]);
        return rows;
    }
}
