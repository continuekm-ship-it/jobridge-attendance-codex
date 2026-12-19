package jp.jobridge.attendance.service.operations;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import jp.jobridge.attendance.security.ActorType;
import jp.jobridge.attendance.security.AuthorizationPolicy;
import jp.jobridge.attendance.security.Permission;
import jp.jobridge.attendance.security.StaffPrincipal;

/** Typed candidate audit events: no free-text fields, credentials, request IDs or exception text.
 * Existing auth, staff and attendance audit implementations remain unchanged.
 * Not an adapter for legacy operation_logs rows and not a durable log sink. */
public final class OperationAuditPolicy {
    public enum Subject { STAFF, TERMINAL, SYSTEM }
    public enum Operation { SETTINGS_CHANGE, BACKUP_MANUAL, BACKUP_AUTO, RECOVERY_CHECK, QR_STOP }
    public enum Reason { NONE, DENIED, INVALID_INPUT, CONFLICT, UNAVAILABLE, SAFETY_STOP }
    public enum Result { SUCCESS, FAILURE }
    public enum Confirmation { CONFIRMED, NOT_RECORDED, UNKNOWN }
    public enum LogCategory { OPERATION_AUTHENTICATION, SYSTEM, QR_RESULT }
    private static final ZoneId JST = ZoneId.of("Asia/Tokyo");
    private OperationAuditPolicy() {}

    public record Actor(Subject subject, Long id) {
        public Actor {
            if (subject == null || (subject == Subject.SYSTEM ? id != null : id == null || id <= 0))
                throw new IllegalArgumentException("INVALID_AUDIT_ACTOR");
        }
        @Override public String toString() { return "AuditActor[REDACTED]"; }
    }
    public record Event(Actor actor, Operation operation, Result result, Reason reason, Instant at) {
        public Event {
            if (actor == null || operation == null || result == null || reason == null || at == null
                    || at.isBefore(Instant.EPOCH) || (result == Result.SUCCESS) != (reason == Reason.NONE)
                    || (result == Result.SUCCESS && actor.subject() == Subject.TERMINAL && operation != Operation.QR_STOP)
                    || (operation == Operation.BACKUP_AUTO && actor.subject() != Subject.SYSTEM)
                    || ((operation == Operation.SETTINGS_CHANGE || operation == Operation.BACKUP_MANUAL)
                        && actor.subject() != Subject.STAFF))
                throw new IllegalArgumentException("INVALID_AUDIT_EVENT");
        }
        @Override public String toString() { return "OperationAuditEvent[REDACTED]"; }
    }
    public record Search(LocalDate from, LocalDate through, Operation operation, Result result) {
        public Search {
            if (from == null || through == null || from.isAfter(through)
                    || from.getYear() < 1970 || through.getYear() > 9999)
                throw new IllegalArgumentException("INVALID_AUDIT_SEARCH");
        }
        public boolean includes(Event event) {
            if (event == null) return false;
            LocalDate date;
            try { date = event.at().atZone(JST).toLocalDate(); }
            catch (java.time.DateTimeException invalid) { return false; }
            return !date.isBefore(from) && !date.isAfter(through)
                    && (operation == null || operation == event.operation())
                    && (result == null || result == event.result());
        }
    }

    public static boolean canView(StaffPrincipal actor) {
        return actor != null && actor.staffId() > 0 && actor.authVersion() > 0
                && new AuthorizationPolicy().isAllowed(ActorType.STAFF,actor.role(),
                    actor.mustChangePassword(),Permission.VIEW_OPERATION_LOGS);
    }
    /** An acknowledgement from a trusted storage adapter, not proof that one exists. */
    public static boolean recorded(Confirmation confirmation) {
        return confirmation == Confirmation.CONFIRMED;
    }
    /** Age reporting only. No deletion permission, including QR's separate observation contract. */
    public static boolean minimumAgeElapsed(LogCategory category, Instant created, Instant trustedNow) {
        if (category == null || created == null || trustedNow == null || created.isBefore(Instant.EPOCH)
                || trustedNow.isBefore(created) || category == LogCategory.QR_RESULT) return false;
        try {
            // Calendar year in JST; system logs use elapsed 90 days. Never authorize deletion.
            Instant boundary = category == LogCategory.SYSTEM
                    ? created.plus(java.time.Duration.ofDays(90))
                    : created.atZone(JST).plusYears(1).toInstant();
            return !trustedNow.isBefore(boundary);
        } catch (RuntimeException invalidTime) { return false; }
    }
}
