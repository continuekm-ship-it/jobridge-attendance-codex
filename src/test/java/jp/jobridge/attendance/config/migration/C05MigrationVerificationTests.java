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
    private static final String HISTORY = "flyway_schema_history";
    private static final String SCHEMA = "jobridge_attendance_test";
    private static VerifiedMigrationResourceProvider resources;
    private static C05MigrationVerification verifier;

    @BeforeAll
    static void loadDesign() {
        resources = VerifiedMigrationResourceProvider.fromApplicationArtifact();
        verifier = C05MigrationVerification.load(resources);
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
        verify(source.getConnection().createStatement(), times(14))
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
            "HISTORY_COUNT", "HISTORY_FAILED", "HISTORY_CHECKSUM", "HISTORY_INDEX"})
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
        when(backend.migrate()).thenReturn(5, 0);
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
        when(backend.migrate()).thenReturn("INITIAL_COUNT".equals(failure) ? 4 : 5, "REAPPLIED".equals(failure) ? 1 : 0);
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
                    script.substring(6, script.length() - 4).replace('_', ' '), "SQL", script,
                    migration.checksum(), "jobridge_test_migrator", "2000-01-01 00:00:00", 0, true));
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
        when(statement.executeQuery(anyString())).thenAnswer(call -> {
            String sql = call.getArgument(0);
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
                        new Object[]{c.table(), c.name(), c.deleteRule(), c.updateRule(), c.refTable(), SCHEMA, "NONE"}));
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
                assertEquals(SCHEMA, identifier[1]);
                assertTrue(snapshot.rowCounts().containsKey(identifier[3]));
                data.add(new Object[]{snapshot.rowCounts().get(identifier[3])});
            } else if (sql.contains(SCHEMA + "." + HISTORY)) {
                snapshot.history().forEach(h -> data.add(new Object[]{h.rank(), h.version(), h.description(), h.type(),
                        h.script(), h.checksum(), h.installedBy(), h.installedOn(), h.executionTime(), h.success() ? 1 : 0}));
            } else {
                fail("Unexpected fixture query");
            }
            adjust.accept(sql, data);
            return rows(data);
        });
        return source;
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

    private static ResultSet rows(List<Object[]> data) throws SQLException {
        var cursor = new AtomicInteger(-1);
        ResultSet rows = mock(ResultSet.class);
        when(rows.next()).thenAnswer(ignored -> cursor.incrementAndGet() < data.size());
        when(rows.getObject(anyInt(), any(Class.class))).thenAnswer(call ->
                data.get(cursor.get())[call.<Integer>getArgument(0) - 1]);
        when(rows.getString(anyInt())).thenAnswer(call -> data.get(cursor.get())[call.<Integer>getArgument(0) - 1]);
        return rows;
    }
}
