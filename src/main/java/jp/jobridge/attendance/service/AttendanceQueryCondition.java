package jp.jobridge.attendance.service;

import java.time.LocalDate;
import java.util.Objects;
import jp.jobridge.attendance.model.AttendanceState;
import jp.jobridge.attendance.model.AttendanceType;
import jp.jobridge.attendance.model.AttendanceMetrics.Metric;

/** RPT-D01/02/04. All filters are ANDed before pagination. No SQL fragments. */
public record AttendanceQueryCondition(Mode mode, AttendanceSearchCriteria criteria, Long userId,
        AttendanceType type, AttendanceState state, MetricFilter late, MetricFilter early, long page) {
    public enum Mode { NORMAL, INCOMPLETE }
    public enum MetricFilter { ANY, YES, NO, UNDETERMINABLE, UNCONFIRMED;
        public boolean matches(Metric m) {
            if (this == ANY) return true;
            if (m == null) return false;
            return switch (this) {
                case YES -> m.status() == jp.jobridge.attendance.model.AttendanceMetrics.Status.DETERMINED && m.value() > 0;
                case NO -> m.status() == jp.jobridge.attendance.model.AttendanceMetrics.Status.DETERMINED && m.value() == 0;
                case UNDETERMINABLE -> m.status() == jp.jobridge.attendance.model.AttendanceMetrics.Status.UNDETERMINABLE;
                case UNCONFIRMED -> m.status() == jp.jobridge.attendance.model.AttendanceMetrics.Status.UNCONFIRMED;
                case ANY -> true;
            };
        }
    }
    public static final int PAGE_SIZE = 20;
    public AttendanceQueryCondition {
        if (mode == null || late == null || early == null || page < 1 || page - 1 > Long.MAX_VALUE / PAGE_SIZE
                || userId != null && userId <= 0 || state == AttendanceState.DELETED || late == MetricFilter.UNCONFIRMED
                || (mode == Mode.NORMAL) != (criteria != null)) throw new IllegalArgumentException("INVALID_QUERY_CONDITION");
        if (criteria != null) {
            AttendanceCalculator.requireDate(criteria.startDate());
            AttendanceCalculator.requireDate(criteria.endDate());
        } else if (type != null || state != null || late != MetricFilter.ANY || early != MetricFilter.ANY) {
            throw new IllegalArgumentException("INVALID_INCOMPLETE_FILTER");
        }
    }
    public static AttendanceQueryCondition normal(AttendanceSearchCriteria criteria, Long userId,
            AttendanceType type, AttendanceState state, MetricFilter late, MetricFilter early, long page) {
        return new AttendanceQueryCondition(Mode.NORMAL, criteria, userId, type, state, late, early, page);
    }
    public static AttendanceQueryCondition day(LocalDate date, long page) {
        return normal(new AttendanceSearchCriteria(date,date,null,null),null,null,null,MetricFilter.ANY,MetricFilter.ANY,page);
    }
    public static AttendanceQueryCondition incomplete(Long userId, long page) {
        return new AttendanceQueryCondition(Mode.INCOMPLETE,null,userId,null,null,MetricFilter.ANY,MetricFilter.ANY,page);
    }
    public boolean singleDay() { return criteria != null && criteria.startDate().equals(criteria.endDate()); }
    public void validateReference(LocalDate referenceDate) {
        AttendanceCalculator.requireDate(referenceDate);
        if (criteria != null && criteria.endDate().isAfter(referenceDate)) throw new IllegalArgumentException("FUTURE_QUERY");
    }
    public boolean dateInScope(LocalDate date, LocalDate referenceDate) {
        AttendanceCalculator.requireDate(date);
        return mode == Mode.INCOMPLETE ? date.isBefore(referenceDate)
                : !date.isBefore(criteria.startDate()) && !date.isAfter(criteria.endDate());
    }
    /** Parameter values only, ESCAPE '!'. Never concatenate into SQL. */
    public String nameLikePattern() { return criteria == null ? null : like(criteria.name()); }
    public String kanaLikePattern() { return criteria == null ? null : like(criteria.kana()); }
    private static String like(String value) {
        return value == null ? null : "%" + value.replace("!","!!").replace("%","!%").replace("_","!_") + "%";
    }
    public AttendanceQueryCondition withPage(long newPage) {
        return new AttendanceQueryCondition(mode,criteria,userId,type,state,late,early,newPage);
    }
    @Override public String toString() { return "AttendanceQueryCondition[REDACTED]"; }
}
