package jp.jobridge.attendance.service.operations;

import java.time.Instant;
import jp.jobridge.attendance.repository.operations.SettingsRepository;
import jp.jobridge.attendance.repository.operations.SettingsRepository.Outcome;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.service.operations.SettingsPolicy.Key;

/** Caller must establish authenticated current session and trusted operation time.
 * No web binding; Repository must reauthorize and verify current row under TX. */
public final class SettingsService {
    public enum Result { CONFIRMED, DENIED, INVALID, UNAVAILABLE, CONFLICT, ROLLED_BACK, UNKNOWN }
    private final SettingsRepository repository;
    public SettingsService(SettingsRepository repository) { this.repository = repository; }

    public Result change(StaffPrincipal actor, String key, String value, long expectedVersion, Instant trustedTime) {
        if (!SettingsPolicy.authorized(actor)) return Result.DENIED;
        if (SettingsPolicy.validate(key,value,expectedVersion) != SettingsPolicy.Input.VALID
                || trustedTime == null || trustedTime.isBefore(Instant.EPOCH)) return Result.INVALID;
        if (repository == null) return Result.UNAVAILABLE;
        try {
            Outcome outcome = repository.change(new SettingsRepository.Update(Key.NOTIFICATION_SOUND,
                    "true".equals(value), expectedVersion, actor, trustedTime));
            if (outcome == null) return Result.UNKNOWN;
            return switch (outcome) {
                case COMMITTED -> Result.CONFIRMED;
                case DENIED -> Result.DENIED;
                case CONFLICT -> Result.CONFLICT;
                case ROLLED_BACK -> Result.ROLLED_BACK;
                case UNKNOWN -> Result.UNKNOWN;
                case NOT_STARTED -> Result.UNAVAILABLE;
            };
        } catch (RuntimeException failure) {
            // Do not leak exception text, infer rollback, or call the repository again.
            return Result.UNKNOWN;
        }
    }
}
