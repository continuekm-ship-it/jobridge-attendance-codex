package jp.jobridge.attendance.config;

import java.sql.Connection;
import java.sql.Driver;
import java.sql.SQLException;
import java.util.Properties;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.sql.DataSource;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import jp.jobridge.attendance.config.migration.FoundationMigrationTool.ConnectionRequest;
import org.springframework.core.env.Environment;

/** Fixed runtime refusal and a package-local pool assembly path for injected drivers. */
public final class DatabaseConnectionFactory {
    private DatabaseConnectionFactory() { }

    static void requireDatabaseFree(Environment environment) {
        String[] profiles = environment.getActiveProfiles();
        if (!(profiles.length == 0 || (profiles.length == 1 && "unit".equals(profiles[0])))) {
            throw new DatabaseConnectionValidator.Rejected(DatabaseConnectionValidator.Reason.POLICY_UNAPPROVED);
        }
    }

    // 生成関数は現在決して呼ばない。環境変数・profile等による解除経路を設けない。
    static Connection openApprovedConnection(Supplier<Connection> creator) {
        throw new DatabaseConnectionValidator.Rejected(DatabaseConnectionValidator.Reason.POLICY_UNAPPROVED);
    }

    // 接続先・資格情報は設定しない。HikariDataSourceは生成しない。
    static HikariConfig prepareConfiguration() {
        // HikariConfigの外部設定ファイル読み込みを許可しない。
        if (System.getProperty("hikaricp.configurationFile") != null) {
            throw new DatabaseConnectionValidator.Rejected(DatabaseConnectionValidator.Reason.FORBIDDEN_SETTING);
        }
        var config = new HikariConfig();
        config.setMaximumPoolSize(4);
        config.setMinimumIdle(1);
        config.setConnectionTimeout(3000);
        config.setValidationTimeout(1000);
        config.setIdleTimeout(600000);
        config.setMaxLifetime(1800000);
        config.setTransactionIsolation("TRANSACTION_REPEATABLE_READ");
        config.setAutoCommit(true);
        config.setRegisterMbeans(false);
        config.setAllowPoolSuspension(false);
        // Keep driver options separate from the fixed URL.
        config.addDataSourceProperty("connectTimeout", "3000");
        config.addDataSourceProperty("socketTimeout", "10000");
        config.addDataSourceProperty("allowMultiQueries", "false");
        config.addDataSourceProperty("allowLocalInfile", "false");
        config.addDataSourceProperty("createDatabaseIfNotExist", "false");
        config.addDataSourceProperty("permitRedirect", "false");
        config.addDataSourceProperty("transactionReplay", "false");
        config.addDataSourceProperty("dumpQueriesOnException", "false");
        return config;
    }

    // No production entry point supplies a Driver or environment expectations.
    static ValidatingDataSource preparePool(String profile, String username, String password,
            DatabaseSessionValidator.Expected expected, Driver driver) {
        return preparePool(profile, username, password, expected, driver, false);
    }

    /** Consumes a request that only the fixed-refusal migration tool can mint internally. */
    public static void withMigrationSource(ConnectionRequest request, Consumer<DataSource> operation) {
        if (request == null || operation == null) {
            throw new DatabaseConnectionValidator.Rejected(DatabaseConnectionValidator.Reason.POLICY_UNAPPROVED);
        }
        var expected = new DatabaseSessionValidator.Expected(request.version(), request.schema(),
                request.account(), request.dataDirectory(), request.sqlModes());
        try (var source = preparePool(request.profile(), request.username(), request.password(),
                expected, request.driver(), true)) {
            try (var connection = source.getConnection()) {
                if (connection.isClosed()) {
                    throw new SQLException("DATABASE_CONNECTION_REJECTED");
                }
            }
            operation.accept(source);
        } catch (SQLException failure) {
            throw new DatabaseSessionValidator.Rejected(DatabaseSessionValidator.Reason.INSPECTION_FAILED);
        }
    }

    private static ValidatingDataSource preparePool(String profile, String username, String password,
            DatabaseSessionValidator.Expected expected, Driver driver, boolean migration) {
        return preparePool(profile, username, password, expected, driver, migration, new ValidatingDataSource.Stop());
    }

    static ValidatingDataSource preparePool(String profile, String username, String password,
            DatabaseSessionValidator.Expected expected, Driver driver, ValidatingDataSource.Stop stop) {
        return preparePool(profile, username, password, expected, driver, false, stop);
    }

    private static ValidatingDataSource preparePool(String profile, String username, String password,
            DatabaseSessionValidator.Expected expected, Driver driver, boolean migration, ValidatingDataSource.Stop stop) {
        if (!"dev".equals(profile) && !"test".equals(profile)) {
            throw new DatabaseConnectionValidator.Rejected(DatabaseConnectionValidator.Reason.INVALID_PROFILE);
        }
        String schema = "jobridge_attendance_" + profile;
        String accountBase = "jobridge_" + profile;
        String principal = accountBase + (migration ? "_migrator" : "_app");
        String url = "jdbc:mariadb://127.0.0.1:3307/" + schema;
        var allowed = new DatabaseConnectionValidator.AllowedConnection(
                url, principal, accountBase + (migration ? "_app" : "_migrator"));
        DatabaseConnectionValidator.validateConnection(allowed, url, username, password);
        if (expected == null || driver == null || !schema.equals(expected.schema())
                || expected.account() == null
                || !expected.account().matches(principal + "@[A-Za-z0-9][A-Za-z0-9.:-]*")
                || expected.version() == null || expected.version().isBlank()
                || expected.dataDirectory() == null || expected.dataDirectory().isBlank()
                || !DatabaseSessionValidator.SQL_MODES.equals(expected.sqlModes())) {
            throw new DatabaseSessionValidator.Rejected(DatabaseSessionValidator.Reason.INVALID_EXPECTATION);
        }

        HikariConfig config = prepareConfiguration();
        Properties driverProperties = new Properties();
        driverProperties.putAll(config.getDataSourceProperties());
        driverProperties.setProperty("user", principal);
        driverProperties.setProperty("password", password);
        config.getDataSourceProperties().clear();
        var physical = new ValidatingDataSource(
                () -> initializePhysical(driver, url, driverProperties, expected, stop),
                expected, connection -> { }, () -> { }, false, null, stop);
        config.setDataSource(physical);
        // Lazy construction permits cleanup even when pool startup subsequently fails.
        var pool = new HikariDataSource();
        config.copyStateTo(pool);
        return new ValidatingDataSource(pool::getConnection, expected,
                pool::evictConnection, pool::close, true, migration ? null : ApprovedJdbcOperations.APPLICATION, stop);
    }

    private static Connection initializePhysical(Driver driver, String url, Properties properties,
            DatabaseSessionValidator.Expected expected, ValidatingDataSource.Stop stop) throws SQLException {
        Connection connection;
        try (var connect = stop.admit(ValidatingDataSource.Stop.Admission.CONNECT)) {
            var arguments = (Properties) properties.clone();
            connect.delegate();
            connection = driver.connect(url, arguments);
        }
        // Initialization is separately admitted, so a stopped connect cannot start it.
        try (var initialization = stop.admit()) {
            initialization.delegate();
            new DatabaseSessionValidator().initialize(connection, expected);
            return connection;
        } catch (SQLException | RuntimeException failure) {
            if (connection != null) {
                try {
                    connection.close();
                } catch (SQLException | RuntimeException closeFailure) {
                    stop.physicalCloseFailed(failure);
                    throw stop.rejection();
                }
            }
            throw failure;
        }
    }

    // 未プールの候補接続に対する検証・失敗時解放。現段階では偽接続の試験からのみ呼ぶ。
    // 実プールへの組込時には物理接続の生成・貸出・evictの保証を別途検証する。
    static Connection validateCandidate(Connection candidate, DatabaseSessionValidator.Expected expected) {
        try {
            new DatabaseSessionValidator().validate(candidate, expected);
            return candidate;
        } catch (RuntimeException exception) {
            if (candidate != null) {
                try { candidate.close(); }
                catch (SQLException | RuntimeException closeFailure) {
                    throw new DatabaseSessionValidator.Rejected(DatabaseSessionValidator.Reason.CONNECTION_RELEASE_FAILED);
                }
            }
            if (exception instanceof DatabaseSessionValidator.Rejected rejected) { throw rejected; }
            throw new DatabaseSessionValidator.Rejected(DatabaseSessionValidator.Reason.INSPECTION_FAILED);
        }
    }
}
