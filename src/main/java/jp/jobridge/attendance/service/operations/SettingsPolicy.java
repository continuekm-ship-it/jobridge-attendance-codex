package jp.jobridge.attendance.service.operations;

import jp.jobridge.attendance.security.ActorType;
import jp.jobridge.attendance.security.AuthorizationPolicy;
import jp.jobridge.attendance.security.Permission;
import jp.jobridge.attendance.security.StaffPrincipal;

/** OPS-D01 / BR-17. Internal typed key, NOT a persisted key or default value. */
public final class SettingsPolicy {
    public enum Key { NOTIFICATION_SOUND }
    public enum Input { VALID, REJECTED }
    private SettingsPolicy() {}

    public static boolean authorized(StaffPrincipal actor) {
        return actor != null && actor.staffId() > 0 && actor.authVersion() > 0
                && new AuthorizationPolicy().isAllowed(ActorType.STAFF, actor.role(),
                    actor.mustChangePassword(), Permission.MANAGE_SETTINGS);
    }

    /** Exact allowlist; fixed rules, secrets, paths and arbitrary keys cannot be changed. */
    public static Input validate(String key, String value, long expectedVersion) {
        return Key.NOTIFICATION_SOUND.name().equals(key)
                && ("true".equals(value) || "false".equals(value))
                && expectedVersion > 0 && expectedVersion < Long.MAX_VALUE
                ? Input.VALID : Input.REJECTED;
    }
}
