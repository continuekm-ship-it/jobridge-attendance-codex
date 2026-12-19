package jp.jobridge.attendance.config;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import jp.jobridge.attendance.config.ValidatingDataSource.C05Jdbc;

/** 接続済みセッションの検証。C-02Aでは偽JDBC接続だけで使用する。 */
final class DatabaseSessionValidator {
    private static final String CD_VERSION = "10.11.20-MariaDB";
    private static final String CD_DATA_DIRECTORY = "C:\\dev\\codex\\mariadb-isolated\\data\\";

    static Expected cdExpected(boolean verify) {
        String username = verify ? DatabaseConnectionValidator.CD_VERIFY : DatabaseConnectionValidator.CD_APP;
        return new Expected(CD_VERSION, DatabaseConnectionValidator.CD_SCHEMA, username + "@localhost",
                CD_DATA_DIRECTORY, SQL_MODES, DatabaseEnvironment.HOME);
    }
    static Expected cdItMigrationExpected() {
        return new Expected(CD_VERSION, "jobridge_attendance_cd_it", "jobridge_cd_it_migrator@localhost",
                CD_DATA_DIRECTORY, SQL_MODES, DatabaseEnvironment.HOME);
    }
    private static final String INSPECT_SQL = """
            SELECT VERSION(), @@port, DATABASE(), CURRENT_USER(), @@global.datadir,
                   @@session.default_storage_engine, @@session.foreign_key_checks,
                   @@session.check_constraint_checks, @@session.sql_mode, @@session.tx_isolation,
                   @@session.character_set_client, @@session.character_set_connection,
                   @@session.character_set_results, @@session.time_zone,
                   @@session.autocommit, @@session.innodb_lock_wait_timeout,
                   @@global.foreign_key_checks, @@global.check_constraint_checks
            """;
    private static final int QUERY_TIMEOUT_SECONDS = 5;
    static final Set<String> SQL_MODES = Set.of("STRICT_TRANS_TABLES", "ERROR_FOR_DIVISION_BY_ZERO",
            "NO_AUTO_CREATE_USER", "NO_ENGINE_SUBSTITUTION", "NO_ZERO_DATE", "NO_ZERO_IN_DATE");
    static final String INITIALIZE_SQL = "SET SESSION sql_mode = 'STRICT_TRANS_TABLES,ERROR_FOR_DIVISION_BY_ZERO,"
            + "NO_AUTO_CREATE_USER,NO_ENGINE_SUBSTITUTION,NO_ZERO_DATE,NO_ZERO_IN_DATE';";
    static final String SCHOOL_TIME_ZONE_SQL = "SET SESSION time_zone = '+09:00'";
    static final String SCHOOL_LOCK_SQL = "SET SESSION innodb_lock_wait_timeout = 2";

    record Expected(String version, String schema, String account, String dataDirectory, Set<String> sqlModes,
            DatabaseEnvironment environment) {
        Expected(String version, String schema, String account, String dataDirectory, Set<String> sqlModes) {
            this(version, schema, account, dataDirectory, sqlModes, DatabaseEnvironment.HOME);
        }
        Expected {
            sqlModes = sqlModes == null ? Set.of() : Set.copyOf(sqlModes);
        }
    }

    enum Reason {
        INVALID_EXPECTATION, CONNECTION_STATE, DATABASE_PRODUCT, SERVER_VERSION, PORT,
        SCHEMA, ACCOUNT, DATA_DIRECTORY, STORAGE_ENGINE, FOREIGN_KEYS, CHECK_CONSTRAINTS,
        SQL_MODE, ISOLATION, CHARACTER_SET, TIME_ZONE, AUTOCOMMIT, LOCK_TIMEOUT,
        QUERY_RESULT, INSPECTION_FAILED, INITIALIZATION_FAILED, CONNECTION_RELEASE_FAILED
    }

    static final class Rejected extends IllegalStateException {
        private final Reason reason;
        private final C05Jdbc jdbc;
        private final ValidatingDataSource.C05Kind jdbcKind;
        private final String sqlState;
        private final Integer vendorCode;
        private final boolean retired;

        Rejected(Reason reason) { this(reason, null, null); }

        private Rejected(Reason reason, C05Jdbc jdbc, Throwable failure) {
            super(reason.name());
            this.reason = reason;
            this.jdbc = jdbc;
            retired = failure instanceof ValidatingDataSource.Stop.Retired;
            jdbcKind = failure == null || failure instanceof Rejected ? ValidatingDataSource.C05Kind.CONTROL
                    : failure instanceof SQLException ? ValidatingDataSource.C05Kind.DRIVER_SQL
                    : ValidatingDataSource.C05Kind.DRIVER_RUNTIME;
            sqlState = failure instanceof SQLException sql ? ValidatingDataSource.diagnosticState(sql) : null;
            vendorCode = failure instanceof SQLException sql ? ValidatingDataSource.diagnosticVendor(sql) : null;
        }

        Reason reason() { return reason; }
        C05Jdbc jdbc() { return jdbc; }
        ValidatingDataSource.C05Kind jdbcKind() { return jdbcKind; }
        String sqlState() { return sqlState; }
        Integer vendorCode() { return vendorCode; }
        boolean retired() { return retired; }
    }

    private static void require(boolean condition, Reason reason) {
        if (!condition) { throw new Rejected(reason); }
    }

    private static boolean hasText(String value) { return value != null && !value.isBlank(); }

    private static boolean strictMode(String value, Set<String> expected) {
        if (value == null) { return false; }
        var values = value.toUpperCase(Locale.ROOT).split(",", -1);
        var modes = new HashSet<>(Arrays.asList(values));
        return modes.containsAll(List.of("STRICT_TRANS_TABLES", "NO_ZERO_DATE", "NO_ZERO_IN_DATE"))
                && !modes.contains("ALLOW_INVALID_DATES") && values.length == modes.size()
                && modes.equals(expected);
    }

    void validate(Connection connection, Expected expected) {
        inspect(connection, expected, true, true, () -> { }, false);
    }

    void validateMigrationLoan(Connection connection, Expected expected, boolean expectedAutoCommit) {
        validateMigrationLoan(connection, expected, expectedAutoCommit, () -> { });
    }

    @FunctionalInterface
    interface BeforeJdbc { void check() throws SQLException; }

    void validateMigrationLoan(Connection connection, Expected expected, boolean expectedAutoCommit, BeforeJdbc before) {
        inspect(connection, expected, true, expectedAutoCommit, before, true);
    }

    void initialize(Connection connection, Expected expected) {
        initialize(connection, expected, () -> { }, false);
    }

    void initialize(Connection connection, Expected expected, BeforeJdbc before) {
        initialize(connection, expected, before, true);
    }

    private void initialize(Connection connection, Expected expected, BeforeJdbc before, boolean c05) {
        inspect(connection, expected, false, true, before, c05);
        try {
            before.check();
        } catch (SQLException failure) {
            if (failure instanceof ValidatingDataSource.Stop.Retired) {
                throw new Rejected(Reason.INITIALIZATION_FAILED, null, failure);
            }
            throw new Rejected(Reason.INITIALIZATION_FAILED);
        }
        C05Jdbc jdbc = C05Jdbc.CREATE_STATEMENT;
        try (var statement = connection.createStatement()) {
            jdbc = C05Jdbc.SET_QUERY_TIMEOUT;
            before.check();
            statement.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
            jdbc = C05Jdbc.EXECUTE_UPDATE;
            if (expected.environment() == DatabaseEnvironment.SCHOOL) {
                before.check();
                require(statement.executeUpdate(SCHOOL_TIME_ZONE_SQL) == 0, Reason.INITIALIZATION_FAILED);
                before.check();
                require(statement.executeUpdate(SCHOOL_LOCK_SQL) == 0, Reason.INITIALIZATION_FAILED);
            }
            before.check();
            require(statement.executeUpdate(INITIALIZE_SQL) == 0, Reason.INITIALIZATION_FAILED);
            jdbc = C05Jdbc.CLOSE;
        } catch (SQLException | RuntimeException failure) {
            throw c05 ? new Rejected(Reason.INITIALIZATION_FAILED, jdbc, failure)
                    : new Rejected(Reason.INITIALIZATION_FAILED);
        }
        inspect(connection, expected, true, true, before, c05);
    }

    private void inspect(Connection connection, Expected expected, boolean checkSqlMode, boolean expectedAutoCommit,
            BeforeJdbc before, boolean c05) {
        require(expected != null && hasText(expected.version()) && hasText(expected.schema())
                && hasText(expected.account()) && hasText(expected.dataDirectory()) && expected.environment() != null
                && SQL_MODES.equals(expected.sqlModes()), Reason.INVALID_EXPECTATION);
        boolean school = expected.environment() == DatabaseEnvironment.SCHOOL;
        if (DatabaseConnectionValidator.CD_SCHEMA.equals(expected.schema())
                || cdExpected(false).account().equals(expected.account()) || cdExpected(true).account().equals(expected.account())) {
            require(expected.equals(cdExpected(false)) || expected.equals(cdExpected(true))
                    || expected.equals(cdItMigrationExpected()), Reason.INVALID_EXPECTATION);
        }
        if ("jobridge_cd_it_migrator@localhost".equals(expected.account())) {
            require(expected.equals(cdItMigrationExpected()), Reason.INVALID_EXPECTATION);
        }
        // The school server hosts either the approved test schema (test accounts) or, since QR-IMPL27, the dedicated local-integration schema with its one application account.
        require(!school || (expected.environment().matchesSchoolServer(expected.version(), expected.dataDirectory())
                && (("jobridge_attendance_test".equals(expected.schema())
                        && Set.of("jobridge_test_app@localhost", "jobridge_test_migrator@localhost").contains(expected.account()))
                    || (LocalIntegrationTarget.SCHEMA.equals(expected.schema()) && (LocalIntegrationTarget.APP + "@localhost").equals(expected.account())))),
                Reason.INVALID_EXPECTATION);
        C05Jdbc jdbc = C05Jdbc.IS_CLOSED;
        try {
            before.check();
            require(connection != null && !connection.isClosed(), Reason.CONNECTION_STATE);
            jdbc = C05Jdbc.IS_VALID;
            before.check();
            require(connection.isValid(1), Reason.CONNECTION_STATE);
            jdbc = C05Jdbc.METADATA;
            before.check();
            require("MariaDB".equalsIgnoreCase(connection.getMetaData().getDatabaseProductName()),
                    Reason.DATABASE_PRODUCT);
            // 貸出前の境界でのみ検証する。業務tx中にautocommit=trueを要求しない。
            jdbc = C05Jdbc.AUTOCOMMIT;
            before.check();
            require(connection.getAutoCommit() == expectedAutoCommit, Reason.AUTOCOMMIT);
            jdbc = C05Jdbc.SESSION_STATE;
            before.check();
            require(connection.getTransactionIsolation() == Connection.TRANSACTION_REPEATABLE_READ, Reason.ISOLATION);
            jdbc = C05Jdbc.CREATE_STATEMENT;
            before.check();
            try (var statement = connection.createStatement()) {
                jdbc = C05Jdbc.SET_QUERY_TIMEOUT;
                before.check();
                statement.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
                jdbc = C05Jdbc.EXECUTE_QUERY;
                before.check();
                try (var rows = statement.executeQuery(INSPECT_SQL)) {
                    jdbc = C05Jdbc.RESULT_NEXT;
                    before.check();
                    require(rows.next(), Reason.QUERY_RESULT);
                    jdbc = C05Jdbc.RESULT_READ;
                    require(expected.version().equals(rows.getString(1)), Reason.SERVER_VERSION);
                    require(expected.environment().port().equals(rows.getString(2)), Reason.PORT);
                    require(expected.schema().equals(rows.getString(3)), Reason.SCHEMA);
                    require(expected.account().equals(rows.getString(4)), Reason.ACCOUNT);
                    require(school ? expected.environment().matchesSchoolDirectory(rows.getString(5))
                            : expected.dataDirectory().equals(rows.getString(5)), Reason.DATA_DIRECTORY);
                    require("InnoDB".equalsIgnoreCase(rows.getString(6)), Reason.STORAGE_ENGINE);
                    require("1".equals(rows.getString(7)), Reason.FOREIGN_KEYS);
                    require("1".equals(rows.getString(8)), Reason.CHECK_CONSTRAINTS);
                    if (checkSqlMode) {
                        require(strictMode(rows.getString(9), expected.sqlModes()), Reason.SQL_MODE);
                    }
                    require("REPEATABLE-READ".equalsIgnoreCase(rows.getString(10)), Reason.ISOLATION);
                    for (int column = 11; column <= 13; column++) {
                        require("utf8mb4".equalsIgnoreCase(rows.getString(column)), Reason.CHARACTER_SET);
                    }
                    require((school && !checkSqlMode) || "+09:00".equals(rows.getString(14)), Reason.TIME_ZONE);
                    require((expectedAutoCommit ? "1" : "0").equals(rows.getString(15)), Reason.AUTOCOMMIT);
                    require((school && !checkSqlMode) || "2".equals(rows.getString(16)), Reason.LOCK_TIMEOUT);
                    require("1".equals(rows.getString(17)), Reason.FOREIGN_KEYS);
                    require("1".equals(rows.getString(18)), Reason.CHECK_CONSTRAINTS);
                    jdbc = C05Jdbc.RESULT_NEXT;
                    before.check();
                    require(!rows.next(), Reason.QUERY_RESULT);
                    jdbc = C05Jdbc.CLOSE;
                }
            }
        } catch (Rejected exception) {
            throw c05 ? new Rejected(exception.reason, jdbc, null) : new Rejected(exception.reason);
        } catch (SQLException | RuntimeException exception) {
            // ドライバ例外の内容・原因・suppressedを外部へ伝播しない。
            throw c05 ? new Rejected(Reason.INSPECTION_FAILED, jdbc, exception)
                    : new Rejected(Reason.INSPECTION_FAILED);
        }
    }
}
