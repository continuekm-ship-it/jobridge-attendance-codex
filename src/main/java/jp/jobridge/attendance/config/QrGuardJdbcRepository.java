package jp.jobridge.attendance.config;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Objects;
import java.util.function.Function;
import jp.jobridge.attendance.model.QrTerminalGuard;
import jp.jobridge.attendance.model.QrTerminalGuard.Reason;
import jp.jobridge.attendance.model.QrTerminalGuard.State;
import jp.jobridge.attendance.model.Terminal;
import jp.jobridge.attendance.repository.QrGuardRepository;
import jp.jobridge.attendance.repository.QrPunchRepository.Bundle;
import jp.jobridge.attendance.repository.QrPunchRepository.Fence;
import jp.jobridge.attendance.repository.QrPunchRepository.Outcome;
import jp.jobridge.attendance.model.Attendance;
import jp.jobridge.attendance.service.QrGuardPolicy;
import jp.jobridge.attendance.service.QrPunchPolicy;
import jp.jobridge.attendance.service.QrPunchService;
import jp.jobridge.attendance.service.QrRequestFingerprint;
import jp.jobridge.attendance.service.QrRequestIdService;
import jp.jobridge.attendance.service.QrTokenGenerator;

/** QR-IMPL01/02 unwired candidate: terminal guard transitions (stage 1) and the QR punch business TX-B
 * (stage 2: preparePunch/savePunch/findFinal). No connection factory, no Spring registration, not in APPLICATION.
 * QR-IMPL04 adds the administrator reconcile (staff -> terminal -> guard locks, DB-verified evidence). QR-IMPL06: an unknown or revoked
 * credential is stored as an INVALID_QR rejection (no user, no attendance, no scan state). Never retries.
 * Deviation to confirm: for CHECK_IN, preparePunch INSERTs the attendance row (inside the same TX) because the
 * Bundle must carry the real generated id; every refusal afterwards rolls the whole TX back. */
final class QrGuardJdbcRepository implements QrGuardRepository {
    private static final int TX_TIMEOUT_SECONDS = 5;
    private final ValidatingDataSource source;
    private final Clock clock;
    private final QrGuardTrust trust;

    QrGuardJdbcRepository(ValidatingDataSource source, Clock clock, QrGuardTrust trust) {
        this.source = Objects.requireNonNull(source);
        this.clock = Objects.requireNonNull(clock);
        this.trust = Objects.requireNonNull(trust);
    }

    /** Internal marker: a null callback result must roll back (no writes). */
    private static final class NoResult extends IllegalStateException {
        NoResult() { super("QR_GUARD_NO_RESULT"); }
    }

    @Override public <T> Completion<T> transact(long terminalId, Stage stage, Work<T> work) {
        if (terminalId <= 0 || stage == null || work == null) return new Completion<>(Outcome.NOT_STARTED, null);
        QrGuardTrust.AdminEvidence admin = stage == Stage.RECONCILE ? trust.reconcileAdmin() : null;
        if (stage == Stage.RECONCILE && admin == null) return new Completion<>(Outcome.NOT_STARTED, null);
        try {
            T value = source.inTransaction(TX_TIMEOUT_SECONDS, (Function<Connection, T>) connection -> {
                var tx = new Tx(connection, terminalId, stage);
                if (admin != null) tx.lockAdministrator(admin); // lock order: staff first, then terminal, then guard
                T result = work.run(tx);
                if (result == null) throw new NoResult();
                return result;
            });
            return new Completion<>(Outcome.COMMITTED, Objects.requireNonNull(value));
        } catch (SQLException | RuntimeException failure) {
            return new Completion<>(classify(failure), null);
        }
    }

    static Outcome classify(Throwable failure) {
        if (failure instanceof ValidatingDataSource.TransactionNotStarted) return Outcome.NOT_STARTED;
        ValidatingDataSource.TransactionFailure proof = failure instanceof ValidatingDataSource.TransactionFailure tx ? tx : null;
        for (Throwable suppressed : failure.getSuppressed()) {
            if (suppressed instanceof ValidatingDataSource.TransactionFailure tx) {
                if (proof != null) return Outcome.UNKNOWN;
                proof = tx;
            }
        }
        if (proof == null) return Outcome.UNKNOWN;
        return switch (proof.outcome()) {
            case NOT_STARTED -> Outcome.NOT_STARTED;
            case ROLLED_BACK -> Outcome.ROLLED_BACK;
            default -> Outcome.UNKNOWN; // COMMITTED with a failure, ACTIVE or UNKNOWN: never claim success
        };
    }

    private static IllegalStateException rejected() { return new IllegalStateException("QR_GUARD_JDBC_OPERATION_REJECTED"); }

    private final class Tx implements Transaction {
        private final Connection c;
        private final long terminalId;
        private final Stage stage;
        private QrTerminalGuard locked;
        private long lastNow = -1;
        private Long pinnedNow;          // trusted time taken once after the business locks (preparePunch)
        private long terminalVersion = -1;
        private final QrPunchJdbc punch;
        private final QrAdminJdbc admin;
        private QrGuardTrust.AdminEvidence adminEvidence;
        private boolean adminAuthorized;
        private Reconciliation reconciliation;

        Tx(Connection c, long terminalId, Stage stage) { this.c = c; this.punch = new QrPunchJdbc(c); this.admin = new QrAdminJdbc(c); this.terminalId = terminalId; this.stage = stage; }

        void lockAdministrator(QrGuardTrust.AdminEvidence evidence) {
            adminAuthorized = admin.lockAdministrator(evidence.staffId(), evidence.authVersion());
            adminEvidence = evidence;
        }

        @Override public Context context() {
            boolean shared = stage == Stage.LOOKUP;
            Terminal terminal = terminal(shared);
            QrTerminalGuard guard = guard(shared);
            long now = pinnedNow != null ? pinnedNow : clock.millis(); // sampled after both locks
            if (pinnedNow != null && clock.millis() < pinnedNow) throw rejected();
            if (now < 0 || now < lastNow || now < guard.updatedAtEpochMs() || now < terminal.issuedAtEpochMs()) throw rejected();
            var key = trust.key();
            var safety = trust.safety();
            if (key == null || safety == null) throw rejected();
            lastNow = now;
            locked = guard;
            terminalVersion = terminal.version();
            return new Context(terminal, guard, now, key, safety, trust.verifiedPostCsrf());
        }

        @Override public void transition(QrTerminalGuard expected, QrTerminalGuard next, Audit audit) {
            if (stage == Stage.LOOKUP || expected == null || next == null || audit == null
                    || locked == null || !locked.equals(expected) || !legal(expected, next, audit)
                    || next.updatedAtEpochMs() < lastNow) throw rejected();
            var params = new java.util.ArrayList<Object>();
            params.add(next.state().name());
            if (next.pendingRequestHash() != null) {
                params.add(next.pendingRequestHash()); params.add(next.pendingFingerprint()); params.add(next.pendingSinceEpochMs());
            }
            if (next.stopReason() != null) params.add(next.stopReason().name());
            params.add(next.updatedAtEpochMs()); params.add(terminalId);
            params.add(expected.state().name()); params.add(expected.version()); params.add(expected.updatedAtEpochMs());
            if (expected.pendingRequestHash() != null) {
                params.add(expected.pendingRequestHash()); params.add(expected.pendingFingerprint()); params.add(expected.pendingSinceEpochMs());
            }
            if (expected.stopReason() != null) params.add(expected.stopReason().name());
            execute(QrJdbcSql.transition(expected, next), params.toArray());
            if (audit == Audit.ADMIN_RECONCILED)
                admin.auditReconciled(next.updatedAtEpochMs(), adminEvidence.staffId(), terminalId, adminEvidence.reasonCode());
            else execute(QrJdbcSql.audit(audit), next.updatedAtEpochMs(), terminalId, Long.toString(terminalId));
            locked = next;
        }

        @Override public Bundle preparePunch(Fence fence, String rawQr) {
            if (stage != Stage.PUNCH || fence == null || locked == null || pinnedNow != null
                    || !new QrTokenGenerator().validateFormat(rawQr) || fence.terminalId() != terminalId
                    || fence.terminalVersion() != terminalVersion
                    || !QrGuardPolicy.matches(locked, State.PROCESSING, fence.processingGuardVersion(), fence.requestId(), fence.fingerprint())
                    || !fence.fingerprint().equals(new QrRequestFingerprint().compute(terminalId, fence.requestId(), rawQr))) throw rejected();
            // Order: existing request -> user -> credential -> scan -> (time) -> attendance/schedule.
            punch.requireNoRequest(fence.requestId());
            String hash = new QrTokenGenerator().hash(rawQr);
            var ref = punch.credentialRef(hash);
            if (ref == null) return invalidQr(fence);
            var user = punch.lockUser(ref.userId());
            if (!punch.lockCredential(ref, hash)) return invalidQr(fence);
            Long lastSuccess = punch.lockScan(user.id());
            long now = clock.millis(); // once, after the locks; shared by the plan and the final context
            if (now < lastNow || now < locked.updatedAtEpochMs() || now - locked.pendingSinceEpochMs() >= QrRequestIdService.NEW_LIMIT_MS)
                throw rejected();
            var date = new QrPunchPolicy().targetDate(now);
            var rows = punch.attendance(user.id(), date);
            var schedule = punch.schedule(user.id(), date);
            var plan = new QrPunchService().plan(user, terminalId, now, lastSuccess, rows, schedule);
            if (plan.state() == QrPunchService.State.STOP) throw rejected();
            pinnedNow = now;
            long resultVersion = fence.processingGuardVersion() + 1;
            if (plan.state() == QrPunchService.State.BUSINESS_REJECT)
                return new Bundle(fence, plan, null, plan.resultCandidate(null), null, resultVersion);
            Attendance saved;
            if (plan.before() == null) {
                punch.insertAttendance(plan, schedule, now);
                var after = punch.attendance(user.id(), date).stream().filter(a -> !a.isDeleted()).toList();
                if (after.size() != 1) throw rejected();
                saved = plan.after(after.get(0).id());
                if (!saved.equals(after.get(0))) throw rejected();
            } else saved = plan.after(plan.before().id());
            return new Bundle(fence, plan, saved, plan.resultCandidate(saved), now, resultVersion);
        }
        /** Unknown or revoked QR: stored rejection, nothing else is written. The guard moves to RESULT_READY like any result. */
        private Bundle invalidQr(Fence fence) {
            long now = clock.millis();
            if (now < lastNow || now < locked.updatedAtEpochMs() || now - locked.pendingSinceEpochMs() >= QrRequestIdService.NEW_LIMIT_MS)
                throw rejected();
            var plan = new QrPunchService().invalidQr(terminalId, now);
            if (plan.state() != QrPunchService.State.BUSINESS_REJECT) throw rejected();
            pinnedNow = now;
            return new Bundle(fence, plan, null, plan.resultCandidate(null), null, fence.processingGuardVersion() + 1);
        }
        @Override public void savePunch(QrTerminalGuard expected, QrTerminalGuard next, Bundle bundle) {
            if (stage != Stage.PUNCH || pinnedNow == null || expected == null || next == null || bundle == null || locked == null
                    || !locked.equals(expected) || next.version() != bundle.resultGuardVersion()
                    || bundle.plan().operationEpochMs() != pinnedNow || next.updatedAtEpochMs() != pinnedNow
                    || bundle.fence().terminalId() != terminalId || bundle.fence().terminalVersion() != terminalVersion
                    || !QrGuardPolicy.matches(expected, State.PROCESSING, bundle.fence().processingGuardVersion(),
                            bundle.fence().requestId(), bundle.fence().fingerprint())
                    || clock.millis() < pinnedNow || clock.millis() - expected.pendingSinceEpochMs() >= QrRequestIdService.NEW_LIMIT_MS)
                throw rejected();
            var plan = bundle.plan();
            if (plan.state() == QrPunchService.State.PLAN) {
                var date = new QrPunchPolicy().targetDate(pinnedNow);
                if (plan.before() != null) punch.checkOut(plan, bundle.saved());
                var rows = punch.attendance(plan.userId(), date).stream().filter(a -> !a.isDeleted()).toList();
                if (rows.size() != 1 || !rows.get(0).equals(bundle.saved())) throw rejected(); // saved rows must equal the plan
                punch.saveScan(plan.userId(), plan.expectedLastSuccessEpochMs(), pinnedNow);
            } else if (plan.state() != QrPunchService.State.BUSINESS_REJECT) throw rejected();
            punch.insertRequest(bundle.fence().requestId(), terminalId, bundle.fence().fingerprint(), bundle.result(), pinnedNow);
            transition(expected, next, Audit.RESULT_READY);
        }
        @Override public FinalRow findFinal(String requestId) {
            if ((stage != Stage.LOOKUP && stage != Stage.ACK) || locked == null || terminalVersion <= 0
                    || !new QrRequestIdService().validateFormat(requestId)) throw rejected();
            var row = punch.readRequest(requestId);
            if (row == null) return null;
            if (row.terminalId() != terminalId) throw rejected();
            return new FinalRow(terminalId, terminalVersion, requestId, row.fingerprint(), row.result());
        }
        @Override public Reconciliation reconciliation() {
            if (stage != Stage.RECONCILE || adminEvidence == null || locked == null) throw rejected();
            reconciliation = admin.evaluate(locked, terminalId, adminEvidence.staffId(), adminAuthorized,
                    adminEvidence.workerDrainedAndFenced(), adminEvidence.reasonCode() != null);
            return reconciliation;
        }

        private boolean legal(QrTerminalGuard e, QrTerminalGuard n, Audit audit) {
            if (e.terminalId() != terminalId || n.terminalId() != terminalId || e.version() == Long.MAX_VALUE
                    || n.version() != e.version() + 1 || n.updatedAtEpochMs() < e.updatedAtEpochMs()) return false;
            boolean samePending = Objects.equals(e.pendingRequestHash(), n.pendingRequestHash())
                    && Objects.equals(e.pendingFingerprint(), n.pendingFingerprint())
                    && Objects.equals(e.pendingSinceEpochMs(), n.pendingSinceEpochMs());
            return switch (audit) {
                case RESERVED -> stage == Stage.RESERVE && e.state() == State.READY && n.state() == State.RESERVED;
                case PROCESSING -> stage == Stage.CLAIM && e.state() == State.RESERVED && n.state() == State.PROCESSING && samePending;
                case RESULT_READY -> stage == Stage.PUNCH && e.state() == State.PROCESSING && n.state() == State.RESULT_READY && samePending;
                case ACKNOWLEDGED -> stage == Stage.ACK && e.state() == State.RESULT_READY && n.state() == State.READY;
                case ADMIN_RECONCILED -> stage == Stage.RECONCILE && e.state() != State.READY && n.state() == State.READY
                        && reconciliation != null && reconciliation.complete(e.version()) && adminEvidence != null;
            };
        }

        private Terminal terminal(boolean shared) {
            try (PreparedStatement ps = c.prepareStatement(shared ? QrJdbcSql.TERMINAL_SHARED : QrJdbcSql.TERMINAL_EXCLUSIVE)) {
                ps.setLong(1, terminalId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) throw rejected(); // missing row denies
                    long id = requiredLong(rs, "id");
                    long revoked = rs.getLong("revoked_at_epoch_ms"); Long revokedAt = rs.wasNull() ? null : revoked;
                    long revokedBy = rs.getLong("revoked_by_staff_id"); Long revokedByStaff = rs.wasNull() ? null : revokedBy;
                    Terminal terminal = new Terminal(id, rs.getString("terminal_name"), rs.getString("token_hash"),
                            flag(rs, "is_active"), requiredLong(rs, "issued_at_epoch_ms"), requiredLong(rs, "expires_at_epoch_ms"),
                            requiredLong(rs, "registered_by_staff_id"), revokedAt, revokedByStaff, requiredLong(rs, "version"));
                    if (terminal.id() != terminalId || rs.next()) throw rejected();
                    return terminal;
                }
            } catch (SQLException | RuntimeException failure) { throw rejected(); }
        }

        private QrTerminalGuard guard(boolean shared) {
            try (PreparedStatement ps = c.prepareStatement(shared ? QrJdbcSql.GUARD_SHARED : QrJdbcSql.GUARD_EXCLUSIVE)) {
                ps.setLong(1, terminalId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) throw rejected(); // missing row denies
                    long since = rs.getLong("pending_since_epoch_ms"); Long pendingSince = rs.wasNull() ? null : since;
                    String reason = rs.getString("stop_reason");
                    QrTerminalGuard guard = new QrTerminalGuard(requiredLong(rs, "terminal_id"),
                            State.valueOf(rs.getString("guard_state")), rs.getString("pending_request_hash"),
                            rs.getString("pending_fingerprint"), pendingSince, reason == null ? null : Reason.valueOf(reason),
                            requiredLong(rs, "updated_at_epoch_ms"), requiredLong(rs, "version"));
                    if (guard.terminalId() != terminalId || rs.next()) throw rejected();
                    return guard;
                }
            } catch (SQLException | RuntimeException failure) { throw rejected(); }
        }

        private void execute(String sql, Object... values) {
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                for (int i = 0; i < values.length; i++) {
                    Object v = values[i];
                    if (v instanceof Long l) ps.setLong(i + 1, l);
                    else if (v instanceof String s) ps.setString(i + 1, s);
                    else throw rejected();
                }
                if (ps.executeUpdate() != 1) throw rejected();
            } catch (SQLException | RuntimeException failure) { throw rejected(); }
        }
    }

    private static long requiredLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column); if (rs.wasNull()) throw rejected(); return value;
    }
    private static boolean flag(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        if (rs.wasNull() || (value != 0 && value != 1)) throw rejected();
        return value == 1;
    }
}
