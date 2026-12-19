package jp.jobridge.attendance.config;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import jp.jobridge.attendance.dto.StaffManagementResult.Status;
import jp.jobridge.attendance.model.User;
import jp.jobridge.attendance.model.UserStatus;
import jp.jobridge.attendance.repository.QrCredentialRepository;
import jp.jobridge.attendance.repository.TerminalRepository;
import jp.jobridge.attendance.security.PasswordHashService;
import jp.jobridge.attendance.service.QrCredentialService;
import jp.jobridge.attendance.service.QrGuardService;
import jp.jobridge.attendance.service.QrTokenGenerator;
import jp.jobridge.attendance.service.TerminalRegistrationService;
import jp.jobridge.attendance.service.operations.RecoverySafetyPolicy.StartupEvidence;
import jp.jobridge.attendance.service.QrRequestIdService.KeyMaterial;

/** QR-IMPL22 (candidate, unwired): the operator actions of the local-integration entry. Each one acts only through the already built, re-authorizing
 * repositories; the administrator is always re-read from the database (never typed in as a fact). Nothing here prints a secret to the evidence log:
 * a new terminal / QR token goes only to the {@code secretOut} sink (the person's console) and exists nowhere else. */
final class LocalIntegrationOperator {
    private static final int TX_TIMEOUT_SECONDS = 5;
    private final ValidatingDataSource source;
    private final Clock clock;
    private final Consumer<String> evidence;
    private final Consumer<String> secretOut;
    private final Consumer<String> qrImageOut;
    private final QrTokenGenerator tokens = new QrTokenGenerator();

    LocalIntegrationOperator(ValidatingDataSource source, Clock clock, Consumer<String> evidence, Consumer<String> secretOut) {
        this(source, clock, evidence, secretOut, token -> { });
    }
    /** {@code qrImageOut} receives the new QR token for in-memory display/printing only (QR-IMPL26); it never writes a file. */
    LocalIntegrationOperator(ValidatingDataSource source, Clock clock, Consumer<String> evidence, Consumer<String> secretOut, Consumer<String> qrImageOut) {
        this.source = source; this.clock = clock; this.evidence = evidence; this.secretOut = secretOut; this.qrImageOut = qrImageOut;
    }

    private record Admin(long staffId, long authVersion) {}
    /** The stored, active, ADMIN, password-already-changed staff row, or null. */
    private Admin admin(long staffId, boolean adminOnly) {
        try {
            return source.inTransaction(TX_TIMEOUT_SECONDS, c -> {
                try (PreparedStatement ps = c.prepareStatement(UserJdbcSql.STAFF_READ)) {
                    ps.setLong(1, staffId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) return null;
                        boolean ok = rs.getLong("id") == staffId && rs.getInt("is_active") == 1 && rs.getInt("must_change_password") == 0
                                && (!adminOnly || "ADMIN".equals(rs.getString("role")));
                        long version = rs.getLong("auth_version");
                        return ok && version > 0 && !rs.next() ? new Admin(staffId, version) : null;
                    }
                } catch (SQLException failure) { throw new IllegalStateException("OPERATOR_READ_REJECTED"); }
            });
        } catch (SQLException | RuntimeException failure) { return null; }
    }

    /** First administrator (only when no staff exists; the existing primitive refuses otherwise). The initial password must be changed at first login. */
    Status bootstrap(String login, String name, char[] password) {
        try {
            String hash = new PasswordHashService().encode(new String(password));
            return new StaffJdbcRepository(source, clock).initializeFirstAdministrator(login, name, hash, clock.instant());
        } catch (RuntimeException failure) { return Status.INVALID_INPUT; }
    }

    /** Registers a terminal; the token is shown once on the console. Returns the terminal id or 0. */
    long registerTerminal(long staffId, String name) {
        Admin admin = admin(staffId, true);
        if (admin == null) { evidence.accept("TERMINAL REFUSED administrator not valid"); return 0; }
        String token = tokens.generate();
        var plan = new TerminalRegistrationService().plan(new TerminalRepository.Intent(TerminalRepository.Operation.REGISTER, admin.staffId(), admin.authVersion(), 0, 0, name),
                new TerminalRepository.AdminSnapshot(admin.staffId(), admin.authVersion(), true), null, clock.millis(), token);
        var result = new TerminalJdbcRepository(source, clock).write(plan);
        evidence.accept("TERMINAL outcome=" + result.outcome() + (result.terminalId() == null ? "" : " id=" + result.terminalId()));
        if (result.outcome() != TerminalRepository.Outcome.COMMITTED) return 0;
        secretOut.accept("TERMINAL_ID=" + result.terminalId() + "  TERMINAL_TOKEN=" + token + "   (shown once; it is stored nowhere)");
        return result.terminalId();
    }

    private User user(long userId) {
        try {
            return source.inTransaction(TX_TIMEOUT_SECONDS, c -> {
                try (PreparedStatement ps = c.prepareStatement(UserJdbcSql.USER_READ)) {
                    ps.setLong(1, userId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) return null;
                        String end = rs.getString("enrollment_end_date");
                        return new User(rs.getLong("id"), rs.getString("name"), rs.getString("name_kana"), LocalDate.parse(rs.getString("enrollment_start_date")),
                                end == null ? null : LocalDate.parse(end), UserStatus.valueOf(rs.getString("status")), rs.getLong("version"),
                                rs.getLong("created_at_epoch_ms"), rs.getLong("updated_at_epoch_ms"));
                    }
                } catch (SQLException failure) { throw new IllegalStateException("OPERATOR_READ_REJECTED"); }
            });
        } catch (SQLException | RuntimeException failure) { return null; }
    }
    private QrCredentialRepository.Active active(long userId) {
        try {
            return source.inTransaction(TX_TIMEOUT_SECONDS, c -> {
                try (PreparedStatement ps = c.prepareStatement(QrCredentialJdbcSql.ACTIVE_LOCK)) {
                    ps.setLong(1, userId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) return null;
                        var a = new QrCredentialRepository.Active(rs.getLong("id"), rs.getLong("user_id"), rs.getString("token_hash"), rs.getLong("issued_at_epoch_ms"));
                        return rs.next() ? null : a;
                    }
                } catch (SQLException failure) { throw new IllegalStateException("OPERATOR_READ_REJECTED"); }
            });
        } catch (SQLException | RuntimeException failure) { return null; }
    }

    /** Issues (or, when one is active, reissues) a user's QR credential; the token is shown once on the console. */
    boolean issueQr(long staffId, long userId) {
        Admin admin = admin(staffId, false);
        User user = user(userId);
        if (admin == null || user == null) { evidence.accept("QR REFUSED staff or user not valid"); return false; }
        var active = active(userId);
        var op = active == null ? QrCredentialRepository.Operation.ISSUE : QrCredentialRepository.Operation.REISSUE;
        String token = tokens.generate();
        var plan = new QrCredentialService().plan(op, user, active, admin.staffId(), clock.millis(), token);
        var result = new QrCredentialJdbcRepository(source, clock).write(plan, admin.authVersion());
        evidence.accept("QR outcome=" + result.outcome() + " operation=" + op + " plan=" + plan.decision());
        if (result.outcome() != QrCredentialRepository.Outcome.COMMITTED) return false;
        secretOut.accept("USER_ID=" + userId + "  QR_TOKEN=" + token + "   (shown once; it is stored nowhere)");
        try { qrImageOut.accept(token); } catch (RuntimeException | LinkageError imageFailure) { evidence.accept("QR IMAGE NOT SHOWN " + imageFailure.getClass().getSimpleName() + " (use the typed token above)"); }
        return true;
    }

    /** Operator-attested first activation of a new (BLOCKED/INITIAL) terminal. The person has typed the attestation that no other worker handles it;
     * the guard transition itself, its re-checks and its audit stay in QrGuardService / QrGuardJdbcRepository. */
    boolean activateTerminal(long staffId, long terminalId, java.util.function.Supplier<KeyMaterial> key, java.util.function.Supplier<StartupEvidence> safety) {
        Admin admin = admin(staffId, true);
        if (admin == null) { evidence.accept("ACTIVATE REFUSED administrator not valid"); return false; }
        long version;
        try {
            Long v = source.inTransaction(TX_TIMEOUT_SECONDS, c -> {
                try (PreparedStatement ps = c.prepareStatement(QrJdbcSql.GUARD_SHARED)) {
                    ps.setLong(1, terminalId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) return null;
                        boolean initial = "BLOCKED".equals(rs.getString("guard_state")) && "INITIAL".equals(rs.getString("stop_reason")) && rs.getString("pending_request_hash") == null;
                        return initial ? rs.getLong("version") : null;
                    }
                } catch (SQLException failure) { throw new IllegalStateException("OPERATOR_READ_REJECTED"); }
            });
            if (v == null) { evidence.accept("ACTIVATE REFUSED terminal is not in its initial BLOCKED state"); return false; }
            version = v;
        } catch (SQLException | RuntimeException failure) { evidence.accept("ACTIVATE REFUSED guard unreadable"); return false; }
        QrGuardTrust trust = new QrGuardTrust() {
            @Override public KeyMaterial key() { return key.get(); }
            @Override public StartupEvidence safety() { return safety.get(); }
            @Override public boolean verifiedPostCsrf() { return true; }   // the typed operator approval stands for the request verification
            @Override public AdminEvidence reconcileAdmin() { return new AdminEvidence(admin.staffId(), admin.authVersion(), true, "INITIAL_ACTIVATION"); }
        };
        boolean ok = new QrGuardService(new QrGuardJdbcRepository(source, clock, trust)).reconcile(terminalId, version);
        evidence.accept("ACTIVATE terminal=" + terminalId + " result=" + (ok ? "READY" : "REFUSED"));
        return ok;
    }

    /** The eight start-up facts as a readable list (names and booleans only). */
    static List<String> describe(StartupEvidence e) {
        var out = new ArrayList<String>();
        if (e == null) { out.add("EVIDENCE=absent"); return out; }
        out.add("state=" + e.state()); out.add("verifiedExternalState=" + e.verifiedExternalState()); out.add("trustedClock=" + e.trustedClock());
        out.add("correctDatabase=" + e.correctDatabase()); out.add("schemaVerified=" + e.schemaVerified()); out.add("currentKey=" + e.currentKey());
        out.add("noUnresolvedWork=" + e.noUnresolvedWork()); out.add("exclusiveHost=" + e.exclusiveHost()); out.add("cleanOrReconciled=" + e.cleanOrReconciled());
        return out;
    }
}
