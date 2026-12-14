package jp.jobridge.attendance.dto;

import java.util.List;

/** Public results only: no credential material, raw exceptions or SQL. */
public final class StaffManagementResult {
    private StaffManagementResult() {}
    public enum Status {
        SUCCESS, NO_CHANGE, DENIED, INVALID_INPUT, CONFLICT, DUPLICATE_LOGIN,
        LAST_ADMIN_PROTECTED, NOT_FOUND, UNAVAILABLE, RATE_LIMIT, BUSY,
        ROLLED_BACK, COMMIT_UNKNOWN, COMMITTED_UNSAFE, NOT_STARTED, INTERNAL_ERROR
    }
    public record Listing(Status status, List<StaffSummary> staff) {
        public Listing {
            if (status == null || staff == null || (status != Status.SUCCESS && !staff.isEmpty()))
                throw new IllegalArgumentException("INVALID_STAFF_LIST_RESULT");
            staff = List.copyOf(staff);
        }
        public static Listing failure(Status status) { return new Listing(status, List.of()); }
    }
}
