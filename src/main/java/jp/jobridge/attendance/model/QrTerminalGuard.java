package jp.jobridge.attendance.model;

/** PRE-D02 logical row only. No ORM, initialization hook or schema changes. */
public record QrTerminalGuard(long terminalId, State state, String pendingRequestHash,
        String pendingFingerprint, Long pendingSinceEpochMs, Reason stopReason,
        long updatedAtEpochMs, long version) {
    public enum State { READY, RESERVED, PROCESSING, RESULT_READY, BLOCKED }
    public enum Reason { INITIAL, INCONSISTENT, UNCERTAIN, RECOVERY, ADMINISTRATOR }
    public QrTerminalGuard {
        boolean any = pendingRequestHash != null || pendingFingerprint != null || pendingSinceEpochMs != null;
        boolean all = Terminal.validHash(pendingRequestHash) && Terminal.validHash(pendingFingerprint)
                && pendingSinceEpochMs != null && pendingSinceEpochMs >= 0 && pendingSinceEpochMs <= updatedAtEpochMs;
        if (terminalId <= 0 || state == null || updatedAtEpochMs < 0 || version <= 0
                || any && !all || (state == State.BLOCKED) != (stopReason != null)
                || state == State.READY && any || state != State.READY && state != State.BLOCKED && !all)
            throw new IllegalArgumentException("INVALID_QR_GUARD");
    }
    public static QrTerminalGuard initial(long terminalId, long now) {
        return new QrTerminalGuard(terminalId, State.BLOCKED, null, null, null, Reason.INITIAL, now, 1);
    }
    @Override public String toString() { return "QrTerminalGuard[" + state + "]"; }
}
