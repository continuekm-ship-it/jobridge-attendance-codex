package jp.jobridge.attendance.service;

import java.time.*;
import java.util.*;
import jp.jobridge.attendance.dto.*;
import jp.jobridge.attendance.dto.AttendanceManagementResult.Status;
import jp.jobridge.attendance.model.*;
import jp.jobridge.attendance.repository.AttendanceQueryRepository.Candidate;
import jp.jobridge.attendance.service.DailyTargetResolver.*;
import jp.jobridge.attendance.service.DailyAttendanceCounter.*;

/** DB-free projection, using the existing target, state, schedule and metric policies.
 * Streaming accumulator retains at most two 20-row pages, one ordering key and counters.
 * Source completeness, SQL collation equivalence and bounded JDBC acquisition remain H05/06. */
public final class AttendanceQueryAssembler {
    private final DailyTargetResolver targets=new DailyTargetResolver();
    private final AttendanceCalculator calculator=new AttendanceCalculator();
    private final AttendanceStateResolver states=new AttendanceStateResolver();
    private final ScheduleResolver schedules=new ScheduleResolver();
    private final DailyAttendanceCounter counter=new DailyAttendanceCounter();

    record Projected(AttendanceSearchRow row, Entry entry) {}
    Projected project(Candidate c, LocalDate reference) {
        var u=c.user(); var date=c.date();
        AttendanceCalculator.requireDate(date);
        if(date.isAfter(reference) || c.histories().stream().anyMatch(h->h.userId()!=u.id())
                || c.bases().stream().anyMatch(b->b.userId()!=u.id())
                || c.dailies().stream().anyMatch(d->d.userId()!=u.id())) throw invalid();
        List<AttendanceRef> refs=c.attendances().stream().map(a->new AttendanceRef(a.id(),a.userId(),a.attendanceDate(),a.isDeleted())).toList();
        Evaluation t=targets.resolve(new CurrentUser(u.id(),u.status(),u.enrollmentStartDate(),u.enrollmentEndDate()),date,reference,c.histories(),refs);
        Attendance a=t.activeAttendance().map(ref->c.attendances().stream().filter(x->x.id()==ref.id()).findFirst().orElseThrow()).orElse(null);
        AttendanceRow facts=a==null?null:new AttendanceRow(t.activeAttendance().orElseThrow(),a.attendanceType(),a.scheduledStartTime(),a.scheduledEndTime(),a.actualStartAtEpochS(),a.actualEndAtEpochS());
        Entry entry=new Entry(t,facts);
        AttendanceSearchRow row=null;
        if(t.decision()==Decision.REVIEW_REQUIRED) {
            row=new AttendanceSearchRow(u.id(),u.name(),u.nameKana(),date,null,null,null,t.decision(),t.reasons(),null,null,null,null,null,null,null);
        } else if(t.decision()==Decision.TARGET) {
            if(a==null) {
                var plan=schedules.resolve(u.id(),date,c.bases(),c.dailies());
                var state=states.resolve(date,reference,true,null,null,null,false);
                row=new AttendanceSearchRow(u.id(),u.name(),u.nameKana(),date,null,null,state,t.decision(),t.reasons(),null,null,null,plan,null,null,null);
            } else {
                var state=states.resolve(date,reference,true,a.attendanceType(),a.actualStartAtEpochS(),a.actualEndAtEpochS(),false);
                var metrics=calculator.calculate(a.attendanceType(),date,a.scheduledStartTime(),a.scheduledEndTime(),a.actualStartAtEpochS(),a.actualEndAtEpochS());
                row=new AttendanceSearchRow(u.id(),u.name(),u.nameKana(),date,a.id(),a.attendanceType(),state,t.decision(),t.reasons(),a.scheduledStartTime(),a.scheduledEndTime(),a.scheduleSource(),null,a.actualStartAtEpochS(),a.actualEndAtEpochS(),metrics);
            }
        }
        return new Projected(row,entry);
    }
    private static IllegalArgumentException invalid(){return new IllegalArgumentException("INVALID_QUERY_EVIDENCE");}
    static boolean matches(AttendanceQueryCondition q, AttendanceSearchRow row) {
        if(row==null || q.userId()!=null && q.userId()!=row.userId()) return false;
        if(q.mode()==AttendanceQueryCondition.Mode.INCOMPLETE) return row.state()==AttendanceState.END_MISSING;
        var f=q.criteria();
        return contains(row.userName(),f.name()) && contains(row.nameKana(),f.kana())
            && (q.type()==null || q.type()==row.type()) && (q.state()==null || q.state()==row.state())
            && q.late().matches(row.metrics()==null?null:row.metrics().lateMinutes())
            && q.early().matches(row.metrics()==null?null:row.metrics().earlyMinutes());
    }
    private static boolean contains(String text,String term){return term==null || text!=null && text.contains(term);}
    private record Key(LocalDate date,String kana,long userId) {}
    private static final Comparator<Key> ORDER=Comparator.comparing(Key::date,Comparator.reverseOrder())
            .thenComparing(Key::kana,Comparator.nullsLast(Comparator.naturalOrder())).thenComparingLong(Key::userId);
    private static int add(int a,int b){return Math.addExact(a,b);}
    private static Counts plus(Counts a,Counts b){
        return new Counts(add(a.target(),b.target()),add(a.onsite(),b.onsite()),add(a.remote(),b.remote()),add(a.absent(),b.absent()),add(a.unconfirmed(),b.unconfirmed()),
            add(a.late(),b.late()),add(a.early(),b.early()),add(a.lateUndeterminable(),b.lateUndeterminable()),add(a.earlyUndeterminable(),b.earlyUndeterminable()),
            add(a.earlyUnconfirmed(),b.earlyUnconfirmed()),add(a.earlyMissingSchedule(),b.earlyMissingSchedule()),add(a.earlyMissingActual(),b.earlyMissingActual()),
            add(a.earlyBothMissing(),b.earlyBothMissing()),add(a.historyReview(),b.historyReview()),add(a.inconsistent(),b.inconsistent()),add(a.endMissing(),b.endMissing()));
    }
    final class Accumulator {
        private final AttendanceQueryCondition q;
        private final LocalDate reference;
        private final Thread owner=Thread.currentThread();
        private final List<AttendanceSearchRow> requested=new ArrayList<>(20), last=new ArrayList<>(20);
        private Key previous;
        private long total;
        private Counts counts;
        private volatile boolean closed, failed;
        Accumulator(AttendanceQueryCondition q,LocalDate reference){
            this.q=Objects.requireNonNull(q);this.reference=reference;q.validateReference(reference);
            counts=q.singleDay()?counter.count(q.criteria().startDate(),reference,List.of()):null;
        }
        void accept(Candidate c){
            if(closed || Thread.currentThread()!=owner){failed=true;throw invalid();}
            try {
                Objects.requireNonNull(c);
                if(!q.dateInScope(c.date(),reference)) throw invalid();
                Key key=new Key(c.date(),c.user().nameKana(),c.user().id());
                if(previous!=null && (ORDER.compare(previous,key)>=0 || previous.date().equals(key.date())&&previous.userId()==key.userId())) throw invalid();
                previous=key;
                Projected p=project(c,reference); var row=p.row();
                if(!q.singleDay() && (row==null || row.attendanceId()==null)) throw invalid();
                if(q.mode()==AttendanceQueryCondition.Mode.INCOMPLETE && row.state()!=AttendanceState.END_MISSING) throw invalid();
                if(counts!=null) counts=plus(counts,counter.count(c.date(),reference,List.of(p.entry())));
                if(!matches(q,row)) return;
                long index=total;total=Math.incrementExact(total);
                long page=index/AttendanceQueryCondition.PAGE_SIZE+1;
                if(index%AttendanceQueryCondition.PAGE_SIZE==0)last.clear();
                last.add(row);
                if(page==q.page())requested.add(row);
            } catch(RuntimeException ex){failed=true;throw ex;}
        }
        void close(){closed=true;}
        private void check(){if(!closed||failed||Thread.currentThread()!=owner)throw invalid();}
        Counts dayCounts(){check();return counts;}
        AttendanceSearchPage page(Instant asOf){
            check();long max=total==0?1:(total-1)/AttendanceQueryCondition.PAGE_SIZE+1;
            long selected=Math.min(q.page(),max);
            return new AttendanceSearchPage(Status.READY,reference,asOf,q.page()>max?last:requested,total,selected,counts);
        }
    }
    Accumulator start(AttendanceQueryCondition q,LocalDate reference){return new Accumulator(q,reference);}
}
