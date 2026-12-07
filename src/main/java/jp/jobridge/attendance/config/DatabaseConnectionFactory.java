package jp.jobridge.attendance.config;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.function.Supplier;
import com.zaxxer.hikari.HikariConfig;
import org.springframework.core.env.Environment;

/** C-02Aの準備クラス。実接続・プール生成経路は実装しない。 */
final class DatabaseConnectionFactory {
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
        // URLに任意パラメータを加えない。Connector/Jでの実効性はC-02Bで確認する。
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
