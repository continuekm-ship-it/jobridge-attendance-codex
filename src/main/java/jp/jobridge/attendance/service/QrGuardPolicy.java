package jp.jobridge.attendance.service;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import jp.jobridge.attendance.model.QrTerminalGuard;
import jp.jobridge.attendance.model.QrTerminalGuard.State;
import jp.jobridge.attendance.service.operations.RecoverySafetyPolicy;
import jp.jobridge.attendance.repository.QrGuardRepository.Context;

/** Pure business rules. No storage or authorization by this class alone. */
public final class QrGuardPolicy {
    private QrGuardPolicy() {}
    public static String requestHash(String id) {
        if (!new QrRequestIdService().validateFormat(id)) throw new IllegalArgumentException("INVALID_REQUEST");
        return HexFormat.of().formatHex(QrTokenGenerator.sha256(
                ("JOBRIDGE:QR:GUARD-REQUEST:V1\0"+id).getBytes(StandardCharsets.US_ASCII)));
    }
    public static boolean safe(Context c, long terminalId) {
        return c != null && c.guard() != null && c.terminal() != null && c.terminal().id() == terminalId
                && c.guard().terminalId() == terminalId && c.now() >= c.guard().updatedAtEpochMs()
                && c.guard().version() < Long.MAX_VALUE && c.key() != null
                && RecoverySafetyPolicy.normalOperationCandidate(c.safety());
    }
    public static boolean matches(QrTerminalGuard g, State state, long version, String id, String fingerprint) {
        return g != null && g.state() == state && g.version() == version
                && new QrRequestIdService().validateFormat(id)
                && requestHash(id).equals(g.pendingRequestHash()) && fingerprint != null
                && fingerprint.equals(g.pendingFingerprint());
    }
    public static QrTerminalGuard reserve(QrTerminalGuard g, String id, String fingerprint, long now) {
        require(g, State.READY, now);
        // Reserve enough version space for all four updates; do not strand a normal request.
        if (g.version() > Long.MAX_VALUE - 5) throw new IllegalArgumentException("GUARD_VERSION_EXHAUSTED");
        return new QrTerminalGuard(g.terminalId(), State.RESERVED, requestHash(id), fingerprint, now, null, now, g.version()+1);
    }
    public static QrTerminalGuard process(QrTerminalGuard g, long now) {
        require(g, State.RESERVED, now);
        if (!withinNew(g, now)) throw new IllegalArgumentException("RESERVATION_EXPIRED");
        return pending(g, State.PROCESSING, now);
    }
    public static QrTerminalGuard result(QrTerminalGuard g, long now) {
        require(g, State.PROCESSING, now);
        if (!withinNew(g, now)) throw new IllegalArgumentException("RESERVATION_EXPIRED");
        return pending(g, State.RESULT_READY, now);
    }
    public static boolean withinNew(QrTerminalGuard g, long now) {
        return g != null && g.pendingSinceEpochMs() != null && now >= g.updatedAtEpochMs()
                && now - g.pendingSinceEpochMs() < QrRequestIdService.NEW_LIMIT_MS;
    }
    static QrTerminalGuard release(QrTerminalGuard g, long now) {
        require(g, State.RESULT_READY, now);
        return ready(g, now);
    }
    static QrTerminalGuard reconciled(QrTerminalGuard g, long now) {
        if (g == null || g.state() == State.READY) throw new IllegalArgumentException("NO_STOP_TO_RECONCILE");
        require(g, g.state(), now);
        return ready(g, now);
    }
    private static QrTerminalGuard ready(QrTerminalGuard g, long now) {
        return new QrTerminalGuard(g.terminalId(), State.READY, null, null, null, null, now, g.version()+1);
    }
    private static QrTerminalGuard pending(QrTerminalGuard g, State state, long now) {
        return new QrTerminalGuard(g.terminalId(), state, g.pendingRequestHash(), g.pendingFingerprint(),
                g.pendingSinceEpochMs(), null, now, g.version()+1);
    }
    private static void require(QrTerminalGuard g, State state, long now) {
        if (g == null || g.state() != state || now < g.updatedAtEpochMs() || g.version() == Long.MAX_VALUE)
            throw new IllegalArgumentException("INVALID_GUARD_TRANSITION");
    }
}
