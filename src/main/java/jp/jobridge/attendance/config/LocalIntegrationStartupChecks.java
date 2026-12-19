package jp.jobridge.attendance.config;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import jp.jobridge.attendance.service.QrRequestIdService.KeyMaterial;

/** QR-IMPL21/22 (candidate, unwired): the eight start-up facts of {@link LocalIntegrationFactSources}, each established from the database or the person, never assumed.
 * Every check runs on every call (nothing cached) and any failure is false.
 * - correctDatabase: a pool loan succeeds, which already proves the fixed session expectation (schema, account, version, data directory, modes).
 * - schemaVerified: exactly the formal 15 tables / 144 columns are visible to the application account (a missing privilege lowers the count, so it fails closed).
 * - trustedClock: the database clock and this host's clock agree within five seconds.
 * - noUnresolvedWork: no terminal guard has a pending request. cleanOrReconciled: no terminal is blocked for a reason other than the initial one.
 * - currentKey: the in-memory key is present. verifiedExternalState / exclusiveHost: only what the person verified and typed at the console. */
final class LocalIntegrationStartupChecks {
    private LocalIntegrationStartupChecks() {}
    private static final int TX_TIMEOUT_SECONDS = 5;
    private static final long MAX_CLOCK_SKEW_MS = 5_000;

    /** What only the person can establish: the recovery state is normal and no other writer is using this schema. */
    record OperatorProof(boolean externalStateVerified, boolean exclusiveHost) {}

    private static long count(Connection c, String sql, boolean withSchema) {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            if (withSchema) ps.setString(1, LocalIntegrationTarget.SCHEMA);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new IllegalStateException("CHECK_REJECTED");
                long v = rs.getLong(1);
                if (rs.wasNull() || v < 0 || rs.next()) throw new IllegalStateException("CHECK_REJECTED");
                return v;
            }
        } catch (SQLException failure) { throw new IllegalStateException("CHECK_REJECTED"); }
    }
    private static BooleanSupplier check(ValidatingDataSource source, java.util.function.Predicate<Connection> work) {
        return () -> {
            try { return Boolean.TRUE.equals(source.inTransaction(TX_TIMEOUT_SECONDS, c -> work.test(c))); }
            catch (SQLException | RuntimeException failure) { return false; }
        };
    }

    static LocalIntegrationFactSources.Checks checks(ValidatingDataSource source, Clock clock, OperatorProof proof, Supplier<KeyMaterial> key) {
        if (source == null || clock == null || proof == null) return new LocalIntegrationFactSources.Checks(null, null, null, null, null, null, null, null);
        BooleanSupplier correctDatabase = check(source, c -> true);
        BooleanSupplier schema = check(source, c -> count(c, LocalIntegrationChecksSql.TABLE_COUNT, true) == LocalIntegrationTarget.TABLES
                && count(c, LocalIntegrationChecksSql.COLUMN_COUNT, true) == LocalIntegrationTarget.COLUMNS);
        BooleanSupplier time = check(source, c -> Math.abs(count(c, LocalIntegrationChecksSql.DB_TIME_MS, false) - clock.instant().toEpochMilli()) <= MAX_CLOCK_SKEW_MS);
        BooleanSupplier noWork = check(source, c -> count(c, LocalIntegrationChecksSql.PENDING_GUARDS, false) == 0);
        BooleanSupplier clean = check(source, c -> count(c, LocalIntegrationChecksSql.NON_INITIAL_STOPS, false) == 0);
        BooleanSupplier currentKey = () -> { try { return key != null && key.get() != null; } catch (RuntimeException failure) { return false; } };
        return new LocalIntegrationFactSources.Checks(() -> proof.externalStateVerified(), time, correctDatabase, schema, currentKey, noWork,
                () -> proof.exclusiveHost(), clean);
    }

    /** The start-up evidence the running application uses. Facts that describe the state AT START (database/session, schema, database-vs-host clock, no unresolved work,
     * clean guards, the person's proofs) are established once, here, from the database and the person, and then stay fixed: a legitimate in-flight reservation must not
     * turn "no unresolved work at start" into false on the next request. Facts that can change while running stay live and cheap: the in-memory key is still present
     * and the trusted time source (which never goes backwards) still yields a time. Any fact that failed at start stays false. */
    static LocalIntegrationFactSources.Checks established(ValidatingDataSource source, Clock clock, OperatorProof proof, Supplier<KeyMaterial> key,
            Supplier<java.time.Instant> trustedTime) {
        var live = checks(source, clock, proof, key);
        boolean external = ok(live.verifiedExternalState()), skew = ok(live.trustedClock()), database = ok(live.correctDatabase()), schema = ok(live.schemaVerified()),
                noWork = ok(live.noUnresolvedWork()), host = ok(live.exclusiveHost()), clean = ok(live.cleanOrReconciled());
        BooleanSupplier time = () -> skew && trustedTime != null && trustedTime.get() != null;
        return new LocalIntegrationFactSources.Checks(() -> external, time, () -> database, () -> schema, live.currentKey(), () -> noWork, () -> host, () -> clean);
    }
    private static boolean ok(BooleanSupplier check) {
        if (check == null) return false;
        try { return check.getAsBoolean(); } catch (RuntimeException failure) { return false; }
    }
}
