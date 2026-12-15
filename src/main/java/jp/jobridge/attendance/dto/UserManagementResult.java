package jp.jobridge.attendance.dto;

import java.util.List;
import java.util.Set;
import jp.jobridge.attendance.model.User;
import jp.jobridge.attendance.model.UserStatusHistory;
import jp.jobridge.attendance.service.UserChangePolicy.Confirmation;

/** 画面側に返す型。生の例外、SQL、処理開始権は含めない。 */
public final class UserManagementResult {
    private UserManagementResult() {}
    public enum Status { SUCCESS, CREATED, UPDATED, UNCHANGED, ALREADY_COMPLETED,
        ISSUED, READY, CONFIRMED, CONFIRMATION_REQUIRED, RECONFIRM_REQUIRED,
        PROCESSING, DENIED, INVALID_INPUT, NOT_FOUND, CONFLICT, INCONSISTENT_STATE,
        CLOCK_REGRESSION, VERSION_OVERFLOW, UNAVAILABLE, CAPACITY, TOKEN_REJECTED,
        NOT_STARTED, ROLLED_BACK, COMMIT_UNKNOWN, COMMITTED_UNSAFE, INTERNAL_ERROR }
    public record Issued(Status status, String token) {
        public Issued { if (status == null || ((status == Status.ISSUED) != (token != null)))
            throw new IllegalArgumentException("INVALID_USER_ISSUED_RESULT"); }
        @Override public String toString() { return "UserIssued[" + status + "]"; }
    }
    public record Mutation(Status status, Long userId, Set<Confirmation> confirmations) {
        public Mutation {
            if (status == null || confirmations == null || ((status == Status.CREATED || status == Status.UPDATED
                    || status == Status.UNCHANGED || status == Status.ALREADY_COMPLETED) != (userId != null))
                    || (userId != null && userId <= 0)
                    || (status != Status.CONFIRMATION_REQUIRED && !confirmations.isEmpty()))
                throw new IllegalArgumentException("INVALID_USER_MUTATION_RESULT");
            confirmations = Set.copyOf(confirmations);
        }
        public static Mutation of(Status status) { return new Mutation(status, null, Set.of()); }
        @Override public String toString() { return "UserMutation[" + status + "]"; }
    }
    public record Listing(Status status, List<User> users, long total, long page) {
        public Listing {
            if (status == null || users == null || total < 0 || page < 1
                    || (status != Status.SUCCESS && (!users.isEmpty() || total != 0 || page != 1)))
                throw new IllegalArgumentException("INVALID_USER_LIST_RESULT");
            users = List.copyOf(users);
        }
        public static Listing failure(Status status) { return new Listing(status, List.of(), 0, 1); }
        @Override public String toString() { return "UserListing[" + status + "]"; }
    }
    public record Detail(Status status, User user, List<UserStatusHistory> histories) {
        public Detail {
            if (status == null || histories == null || ((status == Status.SUCCESS) != (user != null))
                    || (user == null && !histories.isEmpty()))
                throw new IllegalArgumentException("INVALID_USER_DETAIL_RESULT");
            histories = List.copyOf(histories);
        }
        public static Detail failure(Status status) { return new Detail(status, null, List.of()); }
        @Override public String toString() { return "UserDetail[" + status + "]"; }
    }
}
