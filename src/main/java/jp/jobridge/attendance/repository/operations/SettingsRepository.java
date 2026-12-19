package jp.jobridge.attendance.repository.operations;

import java.time.Instant;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.service.operations.SettingsPolicy.Key;

/** Contract only; no SQL, Spring bean or fallback. All row-lock/atomicity claims require IT. */
public interface SettingsRepository {
    enum Outcome { COMMITTED, DENIED, CONFLICT, ROLLED_BACK, UNKNOWN, NOT_STARTED }
    record Update(Key key, boolean enabled, long expectedVersion, StaffPrincipal actor, Instant requestedAt) {
        @Override public String toString() { return "SettingsUpdate[REDACTED]"; }
    }

    /**
     * Re-read and lock actual staff and existing settings row; reauthorize against locked,
     * current role/status/authVersion; check exact version. Never initialize an absent row here.
     * Update exactly one row, increment version, record before/after (boolean only), actor,
     * timestamp and fixed audit vocabulary in THE SAME transaction. Return COMMITTED only
     * after confirmed commit of both. Unknown outcome is not replay permission.
     */
    Outcome change(Update update);
}
