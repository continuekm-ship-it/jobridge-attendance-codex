package jp.jobridge.attendance.service;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import jp.jobridge.attendance.model.AttendanceType;
import jp.jobridge.attendance.model.UserStatus;
import jp.jobridge.attendance.model.UserStatusHistory;
import org.junit.jupiter.api.Test;
import static jp.jobridge.attendance.model.AttendanceType.*;
import static jp.jobridge.attendance.service.AttendanceAggregationService.*;
import static jp.jobridge.attendance.service.DailyAttendanceCounter.*;
import static jp.jobridge.attendance.service.DailyTargetResolver.*;
import static org.junit.jupiter.api.Assertions.*;

class AttendanceAggregationServiceTests {
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 10);
    private static final LocalDate D = TODAY.minusDays(7);
    private static final LocalDate START = LocalDate.of(2000, 1, 1);
    private static final ZoneId JST = ZoneId.of("Asia/Tokyo");
    private final AttendanceAggregationService service = new AttendanceAggregationService();
    private final DailyTargetResolver resolver = new DailyTargetResolver();

    private static LocalTime time(String value) { return value == null ? null : LocalTime.parse(value); }
    private static Long epoch(LocalDate date, String value) {
        return value == null ? null : date.atTime(time(value)).atZone(JST).toEpochSecond();
    }
    private static AttendanceRef ref(long user, LocalDate date, boolean deleted) {
        return new AttendanceRef(user * 10_000_000L + date.toEpochDay() + 4_000_000L, user, date, deleted);
    }
    private static AttendanceRow row(long user, LocalDate date, AttendanceType type,
            String ps, String pe, String s, String e) {
        return new AttendanceRow(ref(user, date, false), type, time(ps), time(pe), epoch(date, s), epoch(date, e));
    }
    private Entry resolve(long user, LocalDate date, LocalDate reference, UserStatus status,
            LocalDate start, boolean known, AttendanceRow row, List<AttendanceRef> refs) {
        var current = new CurrentUser(user, status, start, null);
        List<UserStatusHistory> histories = known ? List.of(new UserStatusHistory(user + 1000,
                user, START, status, start, null, 1, START.atStartOfDay(JST).toInstant().toEpochMilli())) : List.of();
        return new Entry(resolver.resolve(current, date, reference, histories, refs), row);
    }
    private Entry entry(long user, LocalDate date, AttendanceRow row) {
        return resolve(user, date, TODAY, UserStatus.ACTIVE, START, true, row,
                row == null ? List.of() : List.of(row.ref()));
    }
    private Entry visit(long user, LocalDate date, AttendanceType type, String ps, String pe, String s, String e) {
        return entry(user, date, row(user, date, type, ps, pe, s, e));
    }
    private Entry normal(long user, LocalDate date, AttendanceType type) {
        return type == ABSENT ? visit(user, date, type, "09:00", "15:00", null, null)
                : visit(user, date, type, "09:00", "15:00", "09:00", "15:00");
    }
    private Entry shortVisit(long user, LocalDate date, AttendanceType type, int seconds) {
        return visit(user, date, type, "09:00", "15:00", "09:00:00", LocalTime.of(9, 0).plusSeconds(seconds).toString());
    }
    private PeriodResult result(Entry... rows) {
        var min = Arrays.stream(rows).map(e -> e.target().targetDate()).min(Comparator.naturalOrder()).orElseThrow();
        var max = Arrays.stream(rows).map(e -> e.target().targetDate()).max(Comparator.naturalOrder()).orElseThrow();
        return service.aggregate(min, max, TODAY, Arrays.asList(rows));
    }
    private AggregateMetrics metrics(Entry... rows) { return result(rows).facility(); }
    private List<Entry> noAttendanceRange(long user, LocalDate from, LocalDate to, LocalDate reference) {
        return from.datesUntil(to.plusDays(1)).map(date -> resolve(user, date, reference,
                UserStatus.ACTIVE, START, true, null, List.of())).toList();
    }

    @Test void imp07T09OnsiteDays() {
        var m = metrics(normal(1, D, ONSITE), visit(1, D.plusDays(1), ONSITE, "09:00", "15:00", "09:00", null));
        assertEquals(2, m.onsiteDays()); assertEquals(0, m.remoteDays()); assertEquals(1, m.usageUnconfirmed());
    }
    @Test void imp07T10RemoteDays() {
        var m = metrics(normal(1, D, REMOTE), normal(1, D.plusDays(1), REMOTE), normal(1, D.plusDays(2), REMOTE));
        assertEquals(3, m.remoteDays()); assertEquals(0, m.onsiteDays());
    }
    @Test void imp07T11AbsentDays() {
        var m = metrics(normal(1, D, ABSENT), entry(1, D.plusDays(1), null));
        assertEquals(1, m.absentDays()); assertEquals(0, m.usageDays());
    }
    @Test void imp07T12UsageDays() {
        var m = metrics(normal(1,D,ONSITE), normal(1,D.plusDays(1),ONSITE), normal(1,D.plusDays(2),REMOTE),
                normal(1,D.plusDays(3),REMOTE), normal(1,D.plusDays(4),REMOTE), normal(1,D.plusDays(5),ABSENT));
        assertEquals(2, m.onsiteDays()); assertEquals(3, m.remoteDays()); assertEquals(1, m.absentDays());
        assertEquals(5, m.usageDays());
    }
    @Test void imp07T13DeletedExcludedAuxUnit() {
        var deleted = resolve(1,D,TODAY,UserStatus.ACTIVE,START,true,null,List.of(ref(1,D,true)));
        assertEquals(0, metrics(deleted).usageDays()); assertEquals(0, metrics(deleted).totalSeconds());
        assertEquals(1, result(deleted).users().size());
        var wrong = new AttendanceRow(ref(1,D,true), ONSITE,time("09:00"),time("15:00"),epoch(D,"09:00"),epoch(D,"15:00"));
        assertThrows(IllegalArgumentException.class, () -> metrics(new Entry(deleted.target(), wrong)));
    }
    @Test void imp07T14RestoredIncludedAuxUnit() {
        var deleted = resolve(1,D,TODAY,UserStatus.ACTIVE,START,true,null,List.of(ref(1,D,true)));
        var restored = normal(1,D,ONSITE);
        assertEquals(0, metrics(deleted).onsiteDays()); assertEquals(1, metrics(restored).onsiteDays());
        assertEquals(21600, metrics(restored).onsiteSeconds());
    }
    @Test void imp07T15FacilityAndTargetSelection() {
        var a = normal(1,D,ONSITE);
        var b = row(2,D,REMOTE,"09:00","15:00","09:00","15:00");
        var outsideWithActual = resolve(2,D,TODAY,UserStatus.SUSPENDED,D.plusDays(1),true,b,List.of(b.ref()));
        var unknown = resolve(3,D,TODAY,UserStatus.ACTIVE,START,false,null,List.of());
        var outside = resolve(4,D,TODAY,UserStatus.ENDED,START,true,null,List.of());
        var zero = entry(5,D,null);
        var c = row(6,D,ABSENT,null,null,null,null);
        var unknownWithActual = resolve(6,D,TODAY,UserStatus.ACTIVE,START,false,c,List.of(c.ref()));
        var r = result(zero,unknown,outsideWithActual,outside,a,unknownWithActual);
        assertEquals(List.of(1L,2L,5L,6L), r.users().stream().map(UserAggregate::userId).toList());
        assertEquals(2,r.facility().usageDays()); assertEquals(1,r.facility().absentDays());
        assertEquals(43200,r.facility().totalSeconds()); assertEquals(0,r.users().get(2).metrics().usageDays());
        assertEquals(r.facility().totalSeconds(),r.users().stream().mapToLong(u -> u.metrics().totalSeconds()).sum());
        assertEquals(3,r.reviews().size());
        assertEquals(Set.of(Reason.NON_ACTIVE,Reason.OUTSIDE_ENROLLMENT),r.reviews().get(0).reasons());
        assertEquals(Decision.REVIEW_REQUIRED,r.reviews().get(1).decision());
        assertEquals(Set.of(Reason.HISTORY_UNKNOWN),r.reviews().get(2).reasons());
        assertEquals(Decision.TARGET,r.reviews().get(2).decision());
        assertEquals(r,result(a,outsideWithActual,unknown,outside,zero,unknownWithActual));
    }
    @Test void imp07T16LeapDayAndMonthEnd() {
        var from = LocalDate.of(2028,2,28); var to = from.plusDays(2);
        var rows = new ArrayList<>(noAttendanceRange(1,from,to,to));
        var leap = from.plusDays(1); var a = row(1,leap,ONSITE,"09:00","15:00","09:00","15:00");
        rows.set(1,resolve(1,leap,to,UserStatus.ACTIVE,START,true,a,List.of(a.ref())));
        var r=service.aggregate(from,to,to,rows);
        assertEquals(LocalDate.of(2028,2,29),leap); assertEquals(LocalDate.of(2028,3,1),r.to());
        assertEquals(1,r.facility().onsiteDays()); assertEquals(21600,r.facility().onsiteSeconds());
    }
    @Test void imp07T17Inclusive366AndInvalidPeriod() {
        var from=LocalDate.of(2024,1,1); var to=from.plusDays(365);
        var r=service.aggregate(from,to,TODAY,noAttendanceRange(1,from,to,TODAY));
        assertEquals(1,r.users().size()); assertEquals(0,r.facility().usageDays());
        assertThrows(IllegalArgumentException.class,()->service.aggregate(from,to.plusDays(1),TODAY,List.of()));
        assertThrows(IllegalArgumentException.class,()->service.aggregate(to,from,TODAY,List.of()));
        assertThrows(IllegalArgumentException.class,()->service.aggregate(from,to,null,List.of()));
        assertThrows(IllegalArgumentException.class,()->service.aggregate(LocalDate.of(999,12,31),from,TODAY,List.of()));
        assertThrows(IllegalArgumentException.class,()->service.aggregate(D,D,TODAY,null));
        assertEquals(0,service.aggregate(D,D,TODAY,List.of()).facility().usageDays());
        assertThrows(ArithmeticException.class,()->new AggregateMetrics(0,0,0,0,0,0,0,Long.MAX_VALUE,1,0,0,0,0,0,0));
    }
    @Test void imp07T18YearCrossingAndIntegrity() {
        var from=LocalDate.of(2025,12,31); var to=from.plusDays(1);
        var a=normal(1,from,ONSITE); var b=normal(1,to,REMOTE);
        assertEquals(2,service.aggregate(from,to,TODAY,List.of(a,b)).facility().usageDays());
        assertThrows(IllegalArgumentException.class,()->service.aggregate(from,to,TODAY,List.of(a)));
        assertThrows(IllegalArgumentException.class,()->service.aggregate(from,to,TODAY,List.of(a,a,b)));
        assertThrows(IllegalArgumentException.class,()->service.aggregate(from,to,TODAY,List.of(a,b,normal(1,to.plusDays(1),ONSITE))));
        assertThrows(IllegalArgumentException.class,()->service.aggregate(from,to,TODAY,Arrays.asList(a,null)));
        assertThrows(IllegalArgumentException.class,()->service.aggregate(from,to,TODAY,List.of(new Entry(a.target(),b.attendance()),b)));
        var sameId = new AttendanceRef(a.attendance().ref().id(),1,to,false);
        var wrong = new AttendanceRow(sameId,REMOTE,time("09:00"),time("15:00"),epoch(to,"09:00"),epoch(to,"15:00"));
        var duplicate = resolve(1,to,TODAY,UserStatus.ACTIVE,START,true,wrong,List.of(sameId));
        assertThrows(IllegalArgumentException.class,()->service.aggregate(from,to,TODAY,List.of(a,duplicate)));
        var future=TODAY.plusDays(1); var futureRow=entry(1,future,null);
        assertEquals(0,result(futureRow).users().size());
        var invalidFuture=new Evaluation(1,future,Decision.FUTURE_DATE,Basis.NOT_EVALUATED,Set.of(),
                Optional.of(ref(1,future,false)),Optional.empty());
        assertThrows(IllegalArgumentException.class,()->result(new Entry(invalidFuture,null)));
        var wrongBasis=new Evaluation(1,D,Decision.TARGET,Basis.CURRENT,Set.of(),Optional.empty(),Optional.empty());
        assertThrows(IllegalArgumentException.class,()->result(new Entry(wrongBasis,null)));
    }
    @Test void imp07T19LateCountAndMinutes() {
        var m=metrics(visit(1,D,ONSITE,"09:00","15:00","09:05","15:00"),
                visit(1,D.plusDays(1),REMOTE,"09:00","15:00","09:02","15:00"));
        assertEquals(2,m.lateCount()); assertEquals(7,m.lateMinutes()); assertEquals(0,m.earlyCount());
    }
    @Test void imp07T20EarlyCountAndMinutes() {
        var m=metrics(visit(1,D,ONSITE,"09:00","15:00","09:00","14:57"),
                visit(1,D.plusDays(1),REMOTE,"09:00","15:00","09:00","14:56"));
        assertEquals(2,m.earlyCount()); assertEquals(7,m.earlyMinutes()); assertEquals(0,m.lateCount());
    }
    @Test void imp07T21MinuteBoundary() {
        var a=metrics(visit(1,D,ONSITE,"09:00","15:00","09:00:59","14:59:59"));
        var b=metrics(visit(1,D,REMOTE,"09:00","15:00","09:01:00","15:00:00"));
        assertEquals(0,a.lateCount()); assertEquals(0,a.lateMinutes()); assertEquals(1,a.earlyMinutes());
        assertEquals(1,b.lateCount()); assertEquals(1,b.lateMinutes()); assertEquals(0,b.earlyMinutes());
    }
    @Test void imp07T22OnsiteSeconds() {
        var m=metrics(shortVisit(1,D,ONSITE,61),shortVisit(1,D.plusDays(1),ONSITE,59));
        assertEquals(120,m.onsiteSeconds()); assertEquals(2,m.onsiteMinutes()); assertEquals(0,m.remoteSeconds());
    }
    @Test void imp07T23RemoteSeconds() {
        var m=metrics(shortVisit(1,D,REMOTE,61),shortVisit(1,D.plusDays(1),REMOTE,60));
        assertEquals(121,m.remoteSeconds()); assertEquals(2,m.remoteMinutes()); assertEquals(0,m.onsiteSeconds());
    }
    @Test void imp07T24TotalSeconds() {
        var m=metrics(shortVisit(1,D,ONSITE,61),shortVisit(1,D.plusDays(1),REMOTE,121));
        assertEquals(182,m.totalSeconds()); assertEquals(3,m.totalMinutes());
    }
    @Test void imp07T25DailyRounding() {
        var a=shortVisit(1,D,ONSITE,59); var b=shortVisit(1,D.plusDays(1),ONSITE,59);
        assertEquals(0,metrics(a).totalMinutes()); assertEquals(0,metrics(b).totalMinutes());
        var m=metrics(a,b); assertEquals(118,m.onsiteSeconds()); assertEquals(1,m.onsiteMinutes());
    }
    @Test void imp07T26UserRounding() {
        var r=result(shortVisit(1,D,ONSITE,59),shortVisit(2,D,ONSITE,59));
        assertEquals(0,r.users().get(0).metrics().totalMinutes()); assertEquals(0,r.users().get(1).metrics().totalMinutes());
        assertEquals(118,r.facility().totalSeconds()); assertEquals(1,r.facility().totalMinutes());
    }
    @Test void imp07T27TypeRounding() {
        var m=metrics(shortVisit(1,D,ONSITE,59),shortVisit(1,D.plusDays(1),REMOTE,59));
        assertEquals(0,m.onsiteMinutes()); assertEquals(0,m.remoteMinutes());
        assertEquals(118,m.totalSeconds()); assertEquals(1,m.totalMinutes());
    }
    @Test void imp07T28UsageUnconfirmed() {
        var m=metrics(normal(1,D,ONSITE),visit(1,D.plusDays(1),REMOTE,"09:00","15:00","09:00",null));
        assertEquals(2,m.usageDays()); assertEquals(1,m.usageUnconfirmed()); assertEquals(21600,m.totalSeconds());
        assertEquals(0,m.remoteSeconds());
    }
    @Test void imp07T29MissingStartPlan() {
        var m=metrics(visit(1,D,ONSITE,null,"15:00","09:05","15:00"));
        assertEquals(1,m.lateUndeterminable()); assertEquals(0,m.lateCount()); assertEquals(0,m.lateMinutes());
        assertEquals(21300,m.totalSeconds());
    }
    @Test void imp07T30MissingEndPlanOnly() {
        var m=metrics(visit(1,D,REMOTE,"09:00",null,"09:00","15:00"));
        assertEquals(1,m.earlyUndeterminable()); assertEquals(1,m.earlyScheduleOnly());
        assertEquals(0,m.earlyActualOnly()); assertEquals(0,m.earlyBothMissing()); assertEquals(0,m.usageUnconfirmed());
        assertEquals(21600,m.totalSeconds()); assertEquals(0,m.earlyCount());
    }
    @Test void imp07T31MissingEndActualOnly() {
        var m=metrics(visit(1,D,ONSITE,"09:00","15:00","09:00",null));
        assertEquals(1,m.earlyUndeterminable()); assertEquals(1,m.earlyActualOnly());
        assertEquals(0,m.earlyScheduleOnly()); assertEquals(0,m.earlyBothMissing()); assertEquals(1,m.usageUnconfirmed());
    }
    @Test void imp07T32BothMissingNotDoubleCounted() {
        var m=metrics(visit(1,D,REMOTE,"09:00",null,"09:00",null));
        assertEquals(1,m.earlyUndeterminable()); assertEquals(1,m.earlyBothMissing());
        assertEquals(0,m.earlyActualOnly()); assertEquals(0,m.earlyScheduleOnly()); assertEquals(1,m.usageUnconfirmed());
        var all=metrics(visit(1,D,REMOTE,"09:00",null,"09:00",null),
                visit(1,D.plusDays(1),ONSITE,"09:00","15:00","09:00",null),
                visit(1,D.plusDays(2),ONSITE,"09:00",null,"09:00","15:00"));
        assertEquals(3,all.earlyUndeterminable()); assertEquals(2,all.usageUnconfirmed());
        assertEquals(1,all.earlyBothMissing()); assertEquals(1,all.earlyActualOnly()); assertEquals(1,all.earlyScheduleOnly());
    }
    @Test void imp07T33AbsentAndNoRecordNotApplicable() {
        var m=metrics(visit(1,D,ABSENT,null,null,null,null),entry(1,D.plusDays(1),null));
        assertEquals(1,m.absentDays()); assertEquals(0,m.usageDays()); assertEquals(0,m.totalSeconds());
        assertEquals(0,m.lateCount()); assertEquals(0,m.earlyCount()); assertEquals(0,m.lateMinutes()); assertEquals(0,m.earlyMinutes());
        assertEquals(0,m.usageUnconfirmed()); assertEquals(0,m.lateUndeterminable()); assertEquals(0,m.earlyUndeterminable());
    }
    @Test void imp07T34DeterminedZeroVersusMissing() {
        var zero=metrics(visit(1,D,ONSITE,"09:00","09:00","09:00","09:00"));
        var missing=metrics(visit(1,D,ONSITE,null,null,"09:00",null));
        assertEquals(0,zero.totalSeconds()); assertEquals(0,zero.lateMinutes()); assertEquals(0,zero.earlyMinutes());
        assertEquals(0,zero.usageUnconfirmed()); assertEquals(0,zero.lateUndeterminable()); assertEquals(0,zero.earlyUndeterminable());
        assertEquals(0,missing.totalSeconds()); assertEquals(1,missing.usageUnconfirmed());
        assertEquals(1,missing.lateUndeterminable()); assertEquals(1,missing.earlyUndeterminable());
        assertNotEquals(zero,missing);
    }
}
