package jp.jobridge.attendance.service;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import jp.jobridge.attendance.model.BaseSchedule;
import jp.jobridge.attendance.model.DailySchedule;
import jp.jobridge.attendance.model.ResolvedSchedule;
import jp.jobridge.attendance.model.ScheduleSource;

/** 予定解決のみ。呼出元が利用者の実在を確認済みであることが前提。 */
public final class ScheduleResolver {
    public ResolvedSchedule resolve(long userId, LocalDate targetDate,
                                    List<BaseSchedule> baseSchedules, List<DailySchedule> dailySchedules) {
        requireQuery(userId, targetDate);
        if (dailySchedules == null) throw new IllegalArgumentException("INVALID_DAILY_LIST");
        // Validate both inputs even if a daily row wins; malformed data is not UNSET.
        Optional<BaseSchedule> base = selectBase(userId, targetDate, baseSchedules, true);
        Set<Long> ids = new HashSet<>();
        Set<LocalDate> dates = new HashSet<>();
        DailySchedule daily = null;
        for (DailySchedule row : dailySchedules) {
            if (row == null || !ids.add(row.id())) throw new IllegalArgumentException("INVALID_DAILY_LIST");
            if (row.userId() != userId) continue;
            if (!dates.add(row.scheduleDate())) throw new IllegalArgumentException("DUPLICATE_DAILY_DATE");
            if (row.scheduleDate().equals(targetDate)) daily = row;
        }
        if (daily != null) {
            return new ResolvedSchedule(userId, targetDate, daily.startTime(), daily.endTime(),
                    ScheduleSource.DAILY, daily.id(), daily.version());
        }
        if (base.isPresent()) {
            BaseSchedule row = base.get();
            return new ResolvedSchedule(userId, targetDate, row.startTime(), row.endTime(),
                    ScheduleSource.BASE, row.id(), row.version());
        }
        return new ResolvedSchedule(userId, targetDate, null, null, ScheduleSource.UNSET, null, null);
    }

    /** 取消代替のコピー候補。基準日より厳密に前の基本予定。保存・削除なし。 */
    public Optional<BaseSchedule> findPreviousBase(long userId, LocalDate referenceDate,
                                                   List<BaseSchedule> baseSchedules) {
        return selectBase(userId, referenceDate, baseSchedules, false);
    }

    private Optional<BaseSchedule> selectBase(long userId, LocalDate date,
                                              List<BaseSchedule> rows, boolean includeDate) {
        requireQuery(userId, date);
        if (rows == null) throw new IllegalArgumentException("INVALID_BASE_LIST");
        Set<Long> ids = new HashSet<>();
        Set<LocalDate> dates = new HashSet<>();
        BaseSchedule latest = null;
        for (BaseSchedule row : rows) {
            if (row == null || !ids.add(row.id())) throw new IllegalArgumentException("INVALID_BASE_LIST");
            if (row.userId() != userId) continue;
            LocalDate effective = row.effectiveFromDate();
            if (!dates.add(effective)) throw new IllegalArgumentException("DUPLICATE_BASE_DATE");
            if (effective.isAfter(date) || (!includeDate && effective.equals(date))) continue;
            if (latest == null || effective.isAfter(latest.effectiveFromDate())) latest = row;
        }
        return Optional.ofNullable(latest);
    }

    private static void requireQuery(long userId, LocalDate date) {
        if (userId <= 0 || date == null) throw new IllegalArgumentException("INVALID_SCHEDULE_QUERY");
    }
}
