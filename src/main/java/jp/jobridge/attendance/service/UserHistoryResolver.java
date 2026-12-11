package jp.jobridge.attendance.service;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import jp.jobridge.attendance.model.UserStatusHistory;

/** 日単位の履歴選択。現在値からの補完・打刻時点の選択は行わない。 */
public final class UserHistoryResolver {
    private static final Comparator<UserStatusHistory> ORDER = Comparator
            .comparing(UserStatusHistory::effectiveFromDate)
            .thenComparingLong(UserStatusHistory::recordedAtEpochMs)
            .thenComparingLong(UserStatusHistory::id);

    /** 対象利用者の対象日以前の最新履歴。不明はOptional.empty。 */
    public Optional<UserStatusHistory> resolveForDate(long userId, LocalDate targetDate,
                                                      List<UserStatusHistory> histories) {
        if (userId <= 0 || targetDate == null || histories == null) {
            throw new IllegalArgumentException("INVALID_HISTORY_QUERY");
        }
        Set<Long> seenIds = new HashSet<>();
        UserStatusHistory latest = null;
        for (UserStatusHistory history : histories) {
            if (history == null || !seenIds.add(history.id())) {
                throw new IllegalArgumentException("INVALID_HISTORY_LIST");
            }
            if (history.userId() != userId || history.effectiveFromDate().isAfter(targetDate)) {
                continue;
            }
            if (latest == null || ORDER.compare(history, latest) > 0) {
                latest = history;
            }
        }
        return Optional.ofNullable(latest);
    }
}
