package jp.jobridge.attendance.service;

import java.time.*;
import java.util.*;
import jp.jobridge.attendance.dto.ScheduleManagementResult.*;
import jp.jobridge.attendance.model.*;
import jp.jobridge.attendance.repository.ScheduleRepository;
import jp.jobridge.attendance.repository.ScheduleRepository.*;
import jp.jobridge.attendance.security.*;
import jp.jobridge.attendance.service.ScheduleChangePolicy.*;

/** DB-free orchestration; no Spring registration. Controller owns CSRF, explicit activity and HTTP closure. */
public final class ScheduleService {
    private static final ZoneId JST=ZoneId.of("Asia/Tokyo");
    private final ScheduleRepository repository;
    private final SessionService sessions;
    private final Clock clock;
    private final ScheduleChangePolicy policy=new ScheduleChangePolicy();
    private final ScheduleResolver resolver=new ScheduleResolver();
    public ScheduleService(ScheduleRepository repository,SessionService sessions,Clock clock){this.repository=repository;this.sessions=Objects.requireNonNull(sessions);this.clock=Objects.requireNonNull(clock);}
    public boolean available(){return repository!=null;}
    private boolean authorized(SessionService.Handle h,StaffPrincipal a){return a!=null&&a.staffId()>0&&a.authVersion()>0&&new AuthorizationPolicy().isAllowed(ActorType.STAFF,a.role(),a.mustChangePassword(),Permission.MANAGE_SCHEDULES)&&sessions.validate(h,a,false)!=null;}
    private static boolean dateValid(LocalDate d){return d!=null&&d.getYear()>=1000&&d.getYear()<=9999;}
    private static boolean commandValid(Command c){
        if(c==null||c.kind()==null||c.userId()<=0||c.targetId()<0||c.expectedVersion()<0||(c.targetId()==0)!=(c.expectedVersion()==0)||!dateValid(c.date())||c.times()==null||c.copyMode()==null)return false;
        if(c.copyMode()==CopyMode.PREVIOUS_BASE&&c.kind()!=Kind.BASE||c.copyMode()==CopyMode.EFFECTIVE_BASE&&c.kind()!=Kind.DAILY)return false;
        var r=new ScheduleInputPolicy().validateTimeRange(c.times().start(),c.times().end());return r==ScheduleInputPolicy.Result.VALID||r==ScheduleInputPolicy.Result.WARNING_SAME_TIME;
    }
    private static Status status(Result r){return switch(r){
        case CREATE_PLAN,UPDATE_PLAN,UNCHANGED_PLAN->Status.READY;case DENIED->Status.DENIED;case INVALID_INPUT->Status.INVALID_INPUT;
        case NOT_FOUND->Status.NOT_FOUND;case DATE_CONFLICT,VERSION_CONFLICT,DATE_IMMUTABLE->Status.CONFLICT;
        case PAST_DATE->Status.PAST_DATE;case OUTSIDE_ENROLLMENT->Status.OUTSIDE_ENROLLMENT;case READ_ONLY->Status.READ_ONLY;
        case COPY_UNAVAILABLE->Status.COPY_UNAVAILABLE;case COPY_CHANGED->Status.RECONFIRM_REQUIRED;
        case INCONSISTENT_STATE->Status.INCONSISTENT_STATE;case CLOCK_REGRESSION->Status.CLOCK_REGRESSION;case VERSION_OVERFLOW->Status.VERSION_OVERFLOW;};}
    /** Input is canonical LocalDate/LocalTime; strings must pass strict ScheduleInputPolicy at Web boundary. */
    public Preview prepare(SessionService.Handle h,StaffPrincipal a,Command command){
        try{
            var store=sessions.scheduleTokens(h,a);if(store==null)return Preview.failure(Status.DENIED);
            if(!commandValid(command))return Preview.failure(Status.INVALID_INPUT);
            if(!available())return Preview.failure(Status.UNAVAILABLE);
            Instant requested=clock.instant();var read=Objects.requireNonNull(repository.read(a,command.userId(),requested));
            if(read.status()!=Status.READY)return Preview.failure(read.status());
            if(!authorized(h,a))return Preview.failure(Status.DENIED);
            Instant now=clock.instant();if(now.isBefore(requested))return Preview.failure(Status.CLOCK_REGRESSION);
            Plan plan=policy.plan(a,command,read.snapshot(),now);if(!plan.planned())return Preview.failure(status(plan.result()));
            var issued=store.issue(h,a,plan);if(issued.token()==null)return Preview.failure(issued.status());
            var impact=plan.premises().impact();
            return new Preview(issued.status(),issued.token(),command,plan.before(),impact.nextBaseExclusive(),impact.dailyOverrides(),
                impact.activeAffected().stream().map(AttendanceRef::date).distinct().toList(),impact.deletedAffected().stream().map(AttendanceRef::date).distinct().toList(),plan.premises().warnings());
        }catch(RuntimeException e){return Preview.failure(Status.INTERNAL_ERROR);}
    }
    public Mutation confirm(SessionService.Handle h,StaffPrincipal a,String token,Command command){return act(h,a,token,command,true,null);}
    public Mutation submit(SessionService.Handle h,StaffPrincipal a,String token,Command command,String address){return act(h,a,token,command,false,address);}
    private Mutation act(SessionService.Handle h,StaffPrincipal a,String token,Command command,boolean confirm,String address){
        try{
            var store=sessions.scheduleTokens(h,a);if(store==null)return Mutation.of(Status.DENIED);
            if(!commandValid(command))return Mutation.of(Status.INVALID_INPUT);
            if(!available())return Mutation.of(Status.UNAVAILABLE);
            var d=store.access(h,a,token,command,confirm);
            if(d.claim()==null){if(d.status()==Status.ALREADY_COMPLETED)return new Mutation(Status.ALREADY_COMPLETED,d.outcome().scheduleId(),d.outcome().version());return Mutation.of(d.status());}
            return write(h,a,command,address,store,d);
        }catch(RuntimeException e){return Mutation.of(Status.INTERNAL_ERROR);}
    }
    private Mutation write(SessionService.Handle h,StaffPrincipal a,Command command,String address,ScheduleConfirmationStore store,ScheduleConfirmationStore.Decision d){
        // No Store/Handle monitor is held across repository or staff queries.
        var claim=d.claim();
        try{
            if(!authorized(h,a)){var failure=Mutation.of(Status.DENIED);store.finish(claim,failure,false);return failure;}
            Instant requested=clock.instant();
            Status before=store.check(claim,requested);if(before!=Status.READY){var f=Mutation.of(before);store.finish(claim,f,false);return f;}
            var gate=new Guard(store,claim,d.plan(),a,command,requested);
            WriteResult result;
            try{result=Objects.requireNonNull(repository.change(a,command,requested,address,gate));}finally{gate.active=false;}
            if(gate.misused||result.status()==Status.COMMIT_UNKNOWN||result.status()==Status.COMMITTED_UNSAFE)return uncertain(store,claim,result.status()==Status.COMMITTED_UNSAFE?Status.COMMITTED_UNSAFE:Status.COMMIT_UNKNOWN);
            if(success(result.status())){
                if(gate.approved==null||result.status()!=successStatus(gate.approved.result())||result.version().longValue()!=gate.approved.nextVersion()||
                        (command.targetId()!=0&&result.scheduleId().longValue()!=command.targetId()))return uncertain(store,claim,Status.COMMITTED_UNSAFE);
                // A commit is not a safe notification if the current session/account is no longer valid.
                if(!authorized(h,a))return uncertain(store,claim,Status.COMMITTED_UNSAFE);
                var out=new Mutation(result.status(),result.scheduleId(),result.version());
                return store.finishSuccess(claim,out)?out:uncertain(store,claim,Status.COMMITTED_UNSAFE);
            }
            // Definite no-write/rollback result only, as required by Repository contract.
            var out=Mutation.of(result.status());store.finish(claim,out,false);return out;
        }catch(RuntimeException e){return uncertain(store,claim,Status.COMMIT_UNKNOWN);}
    }
    private static Mutation uncertain(ScheduleConfirmationStore s,ScheduleConfirmationStore.Claim c,Status status){var out=Mutation.of(status);s.uncertain(c,out);return out;}
    private static boolean success(Status s){return s==Status.CREATED||s==Status.UPDATED||s==Status.UNCHANGED;}
    private static Status successStatus(Result r){return switch(r){case CREATE_PLAN->Status.CREATED;case UPDATE_PLAN->Status.UPDATED;case UNCHANGED_PLAN->Status.UNCHANGED;default->throw new IllegalStateException("INVALID_PLAN");};}
    private final class Guard implements WriteGuard {
        final ScheduleConfirmationStore store;final ScheduleConfirmationStore.Claim claim;final Plan previous;final StaffPrincipal actor;final Command command;final Instant requested;final Thread owner=Thread.currentThread();
        volatile boolean active=true,misused;boolean called;Plan approved;
        Guard(ScheduleConfirmationStore store,ScheduleConfirmationStore.Claim claim,Plan previous,StaffPrincipal actor,Command command,Instant requested){this.store=store;this.claim=claim;this.previous=previous;this.actor=actor;this.command=command;this.requested=requested;}
        @Override public Gate recheck(Snapshot latest,Instant time){
            if(Thread.currentThread()!=owner||!active||called){misused=true;return Gate.reject(Status.INTERNAL_ERROR);}
            called=true;
            if(time==null||time.isBefore(requested))return Gate.reject(Status.CLOCK_REGRESSION);
            Status valid=store.check(claim,time);if(valid!=Status.READY)return Gate.reject(valid);
            Plan next=policy.plan(actor,command,latest,time);if(!next.planned())return Gate.reject(status(next.result()));
            if(!previous.premises().equals(next.premises()))return Gate.reject(Status.RECONFIRM_REQUIRED);
            // A second time check after possibly expensive comparison; no DB query under locks.
            valid=store.check(claim,time);if(valid!=Status.READY)return Gate.reject(valid);
            approved=next;return new Gate(Status.READY,next);
        }
    }
    private record ViewRead(Status status,Snapshot snapshot,LocalDate today){}
    private ViewRead readView(SessionService.Handle h,StaffPrincipal a,long id){
        if(!authorized(h,a))return new ViewRead(Status.DENIED,null,null);
        if(id<=0)return new ViewRead(Status.INVALID_INPUT,null,null);
        if(!available())return new ViewRead(Status.UNAVAILABLE,null,null);
        Instant requested=clock.instant();Read read=Objects.requireNonNull(repository.read(a,id,requested));
        if(read.status()!=Status.READY)return new ViewRead(read.status(),null,null);
        if(!authorized(h,a))return new ViewRead(Status.DENIED,null,null);
        Instant now=clock.instant();LocalDate today=now.atZone(JST).toLocalDate();
        if(now.isBefore(requested)||!dateValid(today))return new ViewRead(Status.CLOCK_REGRESSION,null,null);
        Snapshot s=read.snapshot();User u=s.user();var hist=s.latest();long epoch=now.toEpochMilli();
        if(u.id()!=id||hist==null||hist.userId()!=id||hist.status()!=u.status()||!hist.enrollmentStartDate().equals(u.enrollmentStartDate())||!Objects.equals(hist.enrollmentEndDate(),u.enrollmentEndDate())||!dateValid(hist.effectiveFromDate())||hist.effectiveFromDate().isAfter(today)||!dateValid(u.enrollmentStartDate())||(u.enrollmentEndDate()!=null&&!dateValid(u.enrollmentEndDate()))||u.createdAtEpochMs()<0||hist.recordedAtEpochMs()<u.createdAtEpochMs()||hist.recordedAtEpochMs()>u.updatedAtEpochMs()||u.updatedAtEpochMs()>epoch||
                s.bases().stream().anyMatch(b->b.userId()!=id||!dateValid(b.effectiveFromDate())||b.createdAtEpochMs()<0||b.updatedAtEpochMs()<b.createdAtEpochMs()||b.updatedAtEpochMs()>epoch)||
                s.dailies().stream().anyMatch(d->d.userId()!=id||!dateValid(d.scheduleDate())||d.createdAtEpochMs()<0||d.updatedAtEpochMs()<d.createdAtEpochMs()||d.updatedAtEpochMs()>epoch))return new ViewRead(Status.INCONSISTENT_STATE,null,null);
        // Resolver validates duplicate row IDs and dates, including rows not selected for today.
        resolver.resolve(id,today,s.bases(),s.dailies());return new ViewRead(Status.READY,s,today);
    }
    public BaseView getBaseView(SessionService.Handle h,StaffPrincipal a,long id){
        try{var r=readView(h,a,id);if(r.status()!=Status.READY)return BaseView.failure(r.status());var s=r.snapshot();LocalDate today=r.today();var current=resolver.resolve(id,today,s.bases(),List.of());
            var currentRow=s.bases().stream().filter(b->Objects.equals(b.id(),current.sourceScheduleId())).findFirst().orElse(null);
            return new BaseView(Status.READY,s.user(),today,current,currentRow,s.bases().stream().filter(b->!b.effectiveFromDate().isAfter(today)&&!Objects.equals(b.id(),current.sourceScheduleId())).sorted(Comparator.comparing(BaseSchedule::effectiveFromDate).reversed()).toList(),s.bases().stream().filter(b->b.effectiveFromDate().isAfter(today)).sorted(Comparator.comparing(BaseSchedule::effectiveFromDate)).toList());
        }catch(RuntimeException e){return BaseView.failure(Status.INTERNAL_ERROR);}
    }
    public DailyView getDailyView(SessionService.Handle h,StaffPrincipal a,long id,YearMonth month,LocalDate date){
        try{if(month==null||date==null||!dateValid(date)||!YearMonth.from(date).equals(month))return DailyView.failure(Status.INVALID_INPUT);
            var r=readView(h,a,id);if(r.status()!=Status.READY)return DailyView.failure(r.status());var s=r.snapshot();return new DailyView(Status.READY,s.user(),month,date,s.dailies().stream().filter(d->YearMonth.from(d.scheduleDate()).equals(month)).sorted(Comparator.comparing(DailySchedule::scheduleDate)).toList(),resolver.resolve(id,date,s.bases(),s.dailies()),week(id,date,s.bases(),s.dailies()));
        }catch(RuntimeException e){return DailyView.failure(Status.INTERNAL_ERROR);}
    }
    private java.util.List<WeekDay> week(long id,LocalDate date,List<BaseSchedule> bases,List<DailySchedule> dailies){
        LocalDate monday=date.minusDays(date.getDayOfWeek().getValue()-1L);var out=new java.util.ArrayList<WeekDay>();
        for(int i=0;i<7;i++){LocalDate d=monday.plusDays(i);var dow=d.getDayOfWeek().getValue();out.add(new WeekDay(resolver.resolve(id,d,bases,dailies),"月火水木金土日".substring(dow-1,dow),dow>=6));}
        return out;
    }
    public CopyResult copyTimes(SessionService.Handle h,StaffPrincipal a,long id,Kind kind,LocalDate date){
        try{if(kind==null||!dateValid(date))return new CopyResult(Status.INVALID_INPUT,null);var r=readView(h,a,id);if(r.status()!=Status.READY)return new CopyResult(r.status(),null);var s=r.snapshot();
            if(date.isBefore(r.today())||kind==Kind.BASE&&!date.isAfter(r.today()))return new CopyResult(Status.COPY_UNAVAILABLE,null);
            if(s.user().status()!=UserStatus.ACTIVE&&s.user().status()!=UserStatus.SUSPENDED)return new CopyResult(Status.READ_ONLY,null);
            if(new ScheduleInputPolicy().validateEnrollmentPeriod(s.user().enrollmentStartDate(),s.user().enrollmentEndDate(),date)!=ScheduleInputPolicy.Result.VALID)return new CopyResult(Status.OUTSIDE_ENROLLMENT,null);
            return policy.copyTimes(kind,id,date,s).map(t->new CopyResult(Status.READY,t)).orElse(new CopyResult(Status.COPY_UNAVAILABLE,null));
        }catch(RuntimeException e){return new CopyResult(Status.INTERNAL_ERROR,null);}
    }
}
