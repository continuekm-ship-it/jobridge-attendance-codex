package jp.jobridge.attendance.service;

import java.time.*;
import java.util.*;
import jp.jobridge.attendance.model.*;
import jp.jobridge.attendance.security.*;

/** Pure planning only. No storage, audit, session or confirmation consumption.
 * Snapshot must be a complete, consistent read of the specified user's current row,
 * latest history (including future rows), all base/daily schedules and attendance
 * (including deleted). Re-read under the approved common user lock before writing.
 * Never treat missing/failed reads as empty lists. No attendance mutation is exposed.
 */
public final class ScheduleChangePolicy {
    private static final ZoneId JST = ZoneId.of("Asia/Tokyo");
    private final ScheduleInputPolicy input = new ScheduleInputPolicy();
    private final ScheduleResolver resolver = new ScheduleResolver();
    private final AuthorizationPolicy authorization = new AuthorizationPolicy();
    public enum Kind { BASE, DAILY }
    public enum CopyMode { NONE, PREVIOUS_BASE, EFFECTIVE_BASE }
    public enum Result { CREATE_PLAN, UPDATE_PLAN, UNCHANGED_PLAN, DENIED, INVALID_INPUT,
        NOT_FOUND, DATE_CONFLICT, VERSION_CONFLICT, DATE_IMMUTABLE, PAST_DATE,
        OUTSIDE_ENROLLMENT, READ_ONLY, COPY_UNAVAILABLE, COPY_CHANGED,
        INCONSISTENT_STATE, CLOCK_REGRESSION, VERSION_OVERFLOW }
    public enum Warning { SAME_TIME, ATTENDANCE_EXISTS }
    public enum Recheck { SAME_PREMISES, RECONFIRM, REJECTED, CLOCK_REGRESSION }
    public record Times(LocalTime start, LocalTime end) {}
    /** Attendance identity/version only; no note, actual time, or update method. */
    public record AttendanceRef(long id, long userId, LocalDate date, long version,
                                boolean deleted, long updatedAtEpochMs) {}
    public record Command(Kind kind, long userId, long targetId, long expectedVersion,
                          LocalDate date, Times times, CopyMode copyMode) {
        @Override public String toString() { return "ScheduleCommand[REDACTED]"; }
    }
    public record Snapshot(User user, UserStatusHistory latest, List<BaseSchedule> bases,
                           List<DailySchedule> dailies, List<AttendanceRef> attendance) {
        public Snapshot {
            bases = List.copyOf(bases); dailies = List.copyOf(dailies); attendance = List.copyOf(attendance);
        }
        @Override public String toString() { return "ScheduleSnapshot[REDACTED]"; }
    }
    /** BASE: [from, nextBaseExclusive); DAILY: only from. Null upper bound is unbounded.
     * Lists contain dates with changed source/time, not every calendar day. */
    public record Impact(Kind kind, LocalDate from, LocalDate nextBaseExclusive,
                         List<LocalDate> dailyOverrides, List<AttendanceRef> activeAffected,
                         List<AttendanceRef> deletedAffected) {
        public Impact {
            dailyOverrides=List.copyOf(dailyOverrides); activeAffected=List.copyOf(activeAffected);
            deletedAffected=List.copyOf(deletedAffected);
        }
        @Override public String toString() { return "ScheduleImpact[REDACTED]"; }
    }
    /** Internal server-side comparison value, never a client confirmation field. */
    public record Premises(StaffPrincipal actor, Command command, LocalDate operationDate,
                           Snapshot snapshot, Impact impact, Set<Warning> warnings) {
        public Premises { warnings=Set.copyOf(warnings); }
        @Override public String toString() { return "SchedulePremises[REDACTED]"; }
    }
    public record Plan(Result result, Instant operationTime, long nextVersion, Times before,
                       boolean auditRequired, Premises premises) {
        public boolean planned() { return premises != null; }
        @Override public String toString() { return "SchedulePlan["+result+"]"; }
    }
    public Plan plan(StaffPrincipal actor, Command command, Snapshot snapshot, Instant now) {
        if (!allowed(actor)) return reject(Result.DENIED);
        if (!valid(command) || now==null) return reject(Result.INVALID_INPUT);
        LocalDate today; long epoch;
        try { today=now.atZone(JST).toLocalDate(); epoch=now.toEpochMilli(); }
        catch (DateTimeException|ArithmeticException e) { return reject(Result.INVALID_INPUT); }
        if (!dbDate(today) || epoch<0) return reject(Result.INVALID_INPUT);
        if (snapshot==null) return reject(Result.INCONSISTENT_STATE);
        if (snapshot.user()==null) return reject(Result.NOT_FOUND);
        User u=snapshot.user();
        if (u.id()!=command.userId()) return reject(Result.INCONSISTENT_STATE);
        Snapshot s=canonical(snapshot);
        if (!consistent(s)) return reject(Result.INCONSISTENT_STATE);
        if (future(s, today, epoch)) return reject(Result.CLOCK_REGRESSION);
        LocalDate date=command.date();
        if (input.validateScheduleDate(date,today)!=ScheduleInputPolicy.Result.VALID) return reject(Result.PAST_DATE);
        if (u.status()!=UserStatus.ACTIVE && u.status()!=UserStatus.SUSPENDED) return reject(Result.READ_ONLY);
        if (input.validateEnrollmentPeriod(u.enrollmentStartDate(),u.enrollmentEndDate(),date)!=ScheduleInputPolicy.Result.VALID)
            return reject(Result.OUTSIDE_ENROLLMENT);
        long version=0; Times before=null; LocalDate storedDate=null; boolean duplicate=false;
        if (command.kind()==Kind.BASE) {
            for (BaseSchedule row:s.bases()) {
                if (row.effectiveFromDate().equals(date)) duplicate=true;
                if (row.id()==command.targetId()) { version=row.version(); storedDate=row.effectiveFromDate(); before=new Times(row.startTime(),row.endTime()); }
            }
        } else {
            for (DailySchedule row:s.dailies()) {
                if (row.scheduleDate().equals(date)) duplicate=true;
                if (row.id()==command.targetId()) { version=row.version(); storedDate=row.scheduleDate(); before=new Times(row.startTime(),row.endTime()); }
            }
        }
        boolean create=command.targetId()==0;
        if (create && duplicate) return reject(Result.DATE_CONFLICT);
        if (!create) {
            if (version==0) return reject(Result.NOT_FOUND);
            if (version!=command.expectedVersion()) return reject(Result.VERSION_CONFLICT);
            if (!date.equals(storedDate)) return reject(Result.DATE_IMMUTABLE);
        }
        if (command.copyMode()!=CopyMode.NONE) {
            if (create || (command.copyMode()==CopyMode.PREVIOUS_BASE && !date.isAfter(today))) return reject(Result.COPY_UNAVAILABLE);
            Optional<Times> copy=copyTimes(command.kind(),u.id(),date,s);
            if (copy.isEmpty()) return reject(Result.COPY_UNAVAILABLE);
            if (!copy.get().equals(command.times())) return reject(Result.COPY_CHANGED);
        }
        boolean unchanged=!create && before.equals(command.times());
        if (!unchanged && version==Long.MAX_VALUE) return reject(Result.VERSION_OVERFLOW);
        Impact impact=impact(command,s,unchanged);
        var warnings=EnumSet.noneOf(Warning.class);
        if (!unchanged && input.validateTimeRange(command.times().start(),command.times().end())==ScheduleInputPolicy.Result.WARNING_SAME_TIME)
            warnings.add(Warning.SAME_TIME);
        if (!impact.activeAffected().isEmpty()) warnings.add(Warning.ATTENDANCE_EXISTS);
        return new Plan(create?Result.CREATE_PLAN:unchanged?Result.UNCHANGED_PLAN:Result.UPDATE_PLAN,
                now,unchanged?version:version+1,before,true,new Premises(actor,command,today,s,impact,warnings));
    }
    /** Preview only; final plan still validates authority, period, target and version.
     * Copy modes explicitly recompute the source at plan/recheck time. */
    public Optional<Times> copyTimes(Kind kind,long userId,LocalDate date,Snapshot snapshot) {
        if (kind==null || userId<=0 || !dbDate(date) || snapshot==null || snapshot.user()==null
                || snapshot.user().id()!=userId || !consistent(snapshot)) return Optional.empty();
        if (kind==Kind.BASE) return resolver.findPreviousBase(userId,date,snapshot.bases())
                .map(b->new Times(b.startTime(),b.endTime()));
        ResolvedSchedule r=resolver.resolve(userId,date,snapshot.bases(),List.of());
        return r.source()==ScheduleSource.UNSET?Optional.empty():Optional.of(new Times(r.startTime(),r.endTime()));
    }
    /** Recheck is not an authorization token. Caller must bind session, expiry and one-time claim. */
    public Recheck recheck(Plan previous, StaffPrincipal actor, Command command, Snapshot latest, Instant now) {
        if (previous==null || !previous.planned() || previous.operationTime()==null || now==null) return Recheck.REJECTED;
        if (now.isBefore(previous.operationTime())) return Recheck.CLOCK_REGRESSION;
        Plan next=plan(actor,command,latest,now);
        if (!next.planned()) return next.result()==Result.CLOCK_REGRESSION?Recheck.CLOCK_REGRESSION:Recheck.REJECTED;
        return previous.premises().equals(next.premises())?Recheck.SAME_PREMISES:Recheck.RECONFIRM;
    }
    private Impact impact(Command c,Snapshot s,boolean unchanged) {
        LocalDate upper=c.kind()==Kind.BASE?s.bases().stream().map(BaseSchedule::effectiveFromDate)
                .filter(d->d.isAfter(c.date())).min(Comparator.naturalOrder()).orElse(null):null;
        Set<LocalDate> daily=new TreeSet<>();
        if (c.kind()==Kind.BASE) for (DailySchedule row:s.dailies())
            if (inRange(c,upper,row.scheduleDate())) daily.add(row.scheduleDate());
        List<AttendanceRef> active=new ArrayList<>(),deleted=new ArrayList<>();
        ResolvedSchedule old=resolver.resolve(c.userId(),c.date(),s.bases(),
                c.kind()==Kind.BASE?List.of():s.dailies());
        ScheduleSource source=c.kind()==Kind.BASE?ScheduleSource.BASE:ScheduleSource.DAILY;
        boolean changed=!unchanged && (old.source()!=source || !Objects.equals(old.startTime(),c.times().start())
                || !Objects.equals(old.endTime(),c.times().end()));
        if (changed) for (AttendanceRef a:s.attendance()) {
            if (inRange(c,upper,a.date()) && !daily.contains(a.date())) (a.deleted()?deleted:active).add(a);
        }
        return new Impact(c.kind(),c.date(),upper,new ArrayList<>(daily),active,deleted);
    }
    private static boolean inRange(Command c,LocalDate upper,LocalDate date) {
        return c.kind()==Kind.DAILY?date.equals(c.date()):!date.isBefore(c.date()) && (upper==null || date.isBefore(upper));
    }
    private boolean allowed(StaffPrincipal a) {
        return a!=null && a.staffId()>0 && a.authVersion()>0 && authorization.isAllowed(ActorType.STAFF,a.role(),a.mustChangePassword(),Permission.MANAGE_SCHEDULES);
    }
    private boolean valid(Command c) {
        if (c==null || c.kind()==null || c.userId()<=0 || c.targetId()<0 || c.expectedVersion()<0
                || (c.targetId()==0)!=(c.expectedVersion()==0) || !dbDate(c.date()) || c.times()==null || c.copyMode()==null
                || (c.copyMode()==CopyMode.PREVIOUS_BASE && c.kind()!=Kind.BASE)
                || (c.copyMode()==CopyMode.EFFECTIVE_BASE && c.kind()!=Kind.DAILY)) return false;
        var r=input.validateTimeRange(c.times().start(),c.times().end());
        return r==ScheduleInputPolicy.Result.VALID || r==ScheduleInputPolicy.Result.WARNING_SAME_TIME;
    }
    private static boolean dbDate(LocalDate date) { return date!=null && date.getYear()>=1000 && date.getYear()<=9999; }
    private static boolean consistent(Snapshot s) {
        User u=s.user(); UserStatusHistory h=s.latest();
        if (h==null || h.userId()!=u.id() || h.status()!=u.status() || !h.enrollmentStartDate().equals(u.enrollmentStartDate())
                || !Objects.equals(h.enrollmentEndDate(),u.enrollmentEndDate()) || !dbDate(h.effectiveFromDate())
                || !dbDate(u.enrollmentStartDate()) || (u.enrollmentEndDate()!=null && !dbDate(u.enrollmentEndDate()))
                || u.createdAtEpochMs()<0 || h.recordedAtEpochMs()<u.createdAtEpochMs() || h.recordedAtEpochMs()>u.updatedAtEpochMs()) return false;
        Set<Long> ids=new HashSet<>(); Set<LocalDate> dates=new HashSet<>();
        for (BaseSchedule b:s.bases()) if (b.userId()!=u.id() || !ids.add(b.id()) || !dates.add(b.effectiveFromDate())
                || !dbDate(b.effectiveFromDate()) || b.createdAtEpochMs()<0 || b.updatedAtEpochMs()<b.createdAtEpochMs()) return false;
        ids.clear(); dates.clear();
        for (DailySchedule d:s.dailies()) if (d.userId()!=u.id() || !ids.add(d.id()) || !dates.add(d.scheduleDate())
                || !dbDate(d.scheduleDate()) || d.createdAtEpochMs()<0 || d.updatedAtEpochMs()<d.createdAtEpochMs()) return false;
        ids.clear(); dates.clear();
        for (AttendanceRef a:s.attendance()) if (a.id()<=0 || a.userId()!=u.id() || a.version()<=0 || !ids.add(a.id())
                || !dbDate(a.date()) || a.updatedAtEpochMs()<0 || (!a.deleted() && !dates.add(a.date()))) return false;
        return true;
    }
    private static boolean future(Snapshot s,LocalDate today,long epoch) {
        return s.user().updatedAtEpochMs()>epoch || s.latest().effectiveFromDate().isAfter(today)
                || s.bases().stream().anyMatch(b->b.updatedAtEpochMs()>epoch)
                || s.dailies().stream().anyMatch(d->d.updatedAtEpochMs()>epoch)
                || s.attendance().stream().anyMatch(a->a.updatedAtEpochMs()>epoch);
    }
    private static Snapshot canonical(Snapshot s) {
        return new Snapshot(s.user(),s.latest(),s.bases().stream().sorted(Comparator.comparing(BaseSchedule::effectiveFromDate).thenComparingLong(BaseSchedule::id)).toList(),
                s.dailies().stream().sorted(Comparator.comparing(DailySchedule::scheduleDate).thenComparingLong(DailySchedule::id)).toList(),
                s.attendance().stream().sorted(Comparator.comparing(AttendanceRef::date,Comparator.nullsFirst(Comparator.naturalOrder())).thenComparingLong(AttendanceRef::id)).toList());
    }
    private static Plan reject(Result r) { return new Plan(r,null,0,null,false,null); }
}
