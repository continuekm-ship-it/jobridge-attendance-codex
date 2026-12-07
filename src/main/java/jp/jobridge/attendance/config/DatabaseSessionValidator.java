package jp.jobridge.attendance.config;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

/** 接続済みセッションの検証。C-02Aでは偽JDBC接続だけで使用する。 */
final class DatabaseSessionValidator {
    private static final String INSPECT_SQL = """
            SELECT VERSION(), @@port, DATABASE(), CURRENT_USER(), @@global.datadir,
                   @@session.default_storage_engine, @@session.foreign_key_checks,
                   @@session.check_constraint_checks, @@session.sql_mode, @@session.tx_isolation,
                   @@session.character_set_client, @@session.character_set_connection,
                   @@session.character_set_results, @@session.time_zone,
                   @@session.autocommit, @@session.innodb_lock_wait_timeout
            """;
    private static final int QUERY_TIMEOUT_SECONDS = 5;

    // 版・認証済みuser@host・datadirの実測値はC-02Bで確定する。実環境値はここに登録しない。
    record Expected(String version, String schema, String account, String dataDirectory) { }

    enum Reason {
        INVALID_EXPECTATION, CONNECTION_STATE, DATABASE_PRODUCT, SERVER_VERSION, PORT,
        SCHEMA, ACCOUNT, DATA_DIRECTORY, STORAGE_ENGINE, FOREIGN_KEYS, CHECK_CONSTRAINTS,
        SQL_MODE, ISOLATION, CHARACTER_SET, TIME_ZONE, AUTOCOMMIT, LOCK_TIMEOUT,
        QUERY_RESULT, INSPECTION_FAILED, CONNECTION_RELEASE_FAILED
    }

    static final class Rejected extends IllegalStateException {
        Rejected(Reason reason) { super(reason.name()); }
    }

    private static void require(boolean condition, Reason reason) {
        if (!condition) { throw new Rejected(reason); }
    }

    private static boolean hasText(String value) { return value != null && !value.isBlank(); }

    private static boolean strictMode(String value) {
        if (value == null) { return false; }
        var modes = new HashSet<>(Arrays.asList(value.toUpperCase(Locale.ROOT).split(",", -1)));
        return modes.containsAll(List.of("STRICT_TRANS_TABLES", "NO_ZERO_DATE", "NO_ZERO_IN_DATE"))
                && !modes.contains("ALLOW_INVALID_DATES");
    }

    void validate(Connection connection, Expected expected) {
        require(expected != null && hasText(expected.version()) && hasText(expected.schema())
                && hasText(expected.account()) && hasText(expected.dataDirectory()), Reason.INVALID_EXPECTATION);
        try {
            require(connection != null && !connection.isClosed() && connection.isValid(1), Reason.CONNECTION_STATE);
            require("MariaDB".equalsIgnoreCase(connection.getMetaData().getDatabaseProductName()),
                    Reason.DATABASE_PRODUCT);
            // 貸出前の境界でのみ検証する。業務tx中にautocommit=trueを要求しない。
            require(connection.getAutoCommit(), Reason.AUTOCOMMIT);
            require(connection.getTransactionIsolation() == Connection.TRANSACTION_REPEATABLE_READ, Reason.ISOLATION);
            try (var statement = connection.createStatement()) {
                statement.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
                try (var rows = statement.executeQuery(INSPECT_SQL)) {
                    require(rows.next(), Reason.QUERY_RESULT);
                    require(expected.version().equals(rows.getString(1)), Reason.SERVER_VERSION);
                    require("3307".equals(rows.getString(2)), Reason.PORT);
                    require(expected.schema().equals(rows.getString(3)), Reason.SCHEMA);
                    require(expected.account().equals(rows.getString(4)), Reason.ACCOUNT);
                    require(expected.dataDirectory().equals(rows.getString(5)), Reason.DATA_DIRECTORY);
                    require("InnoDB".equalsIgnoreCase(rows.getString(6)), Reason.STORAGE_ENGINE);
                    require("1".equals(rows.getString(7)), Reason.FOREIGN_KEYS);
                    require("1".equals(rows.getString(8)), Reason.CHECK_CONSTRAINTS);
                    require(strictMode(rows.getString(9)), Reason.SQL_MODE);
                    require("REPEATABLE-READ".equalsIgnoreCase(rows.getString(10)), Reason.ISOLATION);
                    for (int column = 11; column <= 13; column++) {
                        require("utf8mb4".equalsIgnoreCase(rows.getString(column)), Reason.CHARACTER_SET);
                    }
                    require("+09:00".equals(rows.getString(14)), Reason.TIME_ZONE);
                    require("1".equals(rows.getString(15)), Reason.AUTOCOMMIT);
                    require("2".equals(rows.getString(16)), Reason.LOCK_TIMEOUT);
                    require(!rows.next(), Reason.QUERY_RESULT);
                }
            }
        } catch (Rejected exception) {
            throw new Rejected(Reason.valueOf(exception.getMessage()));
        } catch (SQLException | RuntimeException exception) {
            // ドライバ例外の内容・原因・suppressedを外部へ伝播しない。
            throw new Rejected(Reason.INSPECTION_FAILED);
        }
    }
}
