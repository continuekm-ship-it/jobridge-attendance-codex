package jp.jobridge.attendance.service;

import java.time.*;
import java.util.*;
import jp.jobridge.attendance.dto.AttendanceManagementResult.*;
import jp.jobridge.attendance.dto.AttendanceManagementResult;
import jp.jobridge.attendance.model.Attendance;
import jp.jobridge.attendance.repository.AttendanceRepository;
import jp.jobridge.attendance.repository.AttendanceRepository.*;
import jp.jobridge.attendance.security.*;
import jp.jobridge.attendance.service.AttendanceChangePolicy.*;

/** DB-independent orchestration. A missing repository never opens a fallback write path. */
public final class AttendanceService {
    private final AttendanceRepository repository;private final SessionService sessions;private final Clock clock;
    private final AttendanceChangePolicy policy=new AttendanceChangePolicy();
    public AttendanceService(AttendanceRepository repository,SessionService sessions,Clock clock){this.repository=repository;this.sessions=Objects.requireNonNull(sessions);this.clock=Objects.requireNonNull(clock);}
    public boolean available(){return repository!=null;}
    private boolean authorized(SessionService.Handle h,StaffPrincipal a,Permission p){return AttendanceChangePolicy.allowed(a,p)&&sessions.validate(h,a,false)!=null;}
    public Preview prepare(SessionService.Handle h,StaffPrincipal a,Command c){
        if(!available())return Preview.of(Status.UNAVAILABLE);
        if(!AttendanceChangePolicy.validCommand(c))return Preview.of(Status.INPUT_INVALID);
        if(!authorized(h,a,AttendanceChangePolicy.permission(c.operation())))return Preview.of(Status.DENIED);
        try{Instant now=clock.instant();Read read=Objects.requireNonNull(repository.read(a,c,now));if(read.status()!=Status.READY)return Preview.of(read.status());
            Plan p=policy.plan(a,c,read.snapshot(),now);if(!p.planned())return Preview.of(p.status());
            var store=sessions.attendanceTokens(h,a,AttendanceChangePolicy.permission(c.operation()));return store==null?Preview.of(Status.DENIED):store.issue(h,a,p);
        }catch(RuntimeException e){return Preview.of(Status.INTERNAL_ERROR);}
    }
    public Mutation confirm(SessionService.Handle h,StaffPrincipal a,String token,Command c){return act(h,a,token,c,true,null);}
    public Mutation submit(SessionService.Handle h,StaffPrincipal a,String token,Command c,String address){return act(h,a,token,c,false,address);}
    private Mutation act(SessionService.Handle h,StaffPrincipal a,String token,Command c,boolean confirm,String address){
        if(!available())return Mutation.of(Status.UNAVAILABLE);
        if(!AttendanceChangePolicy.validCommand(c))return Mutation.of(Status.INPUT_INVALID);
        Permission permission=AttendanceChangePolicy.permission(c.operation());if(!authorized(h,a,permission))return Mutation.of(Status.DENIED);
        var store=sessions.attendanceTokens(h,a,permission);if(store==null)return Mutation.of(Status.DENIED);
        var decision=store.act(h,a,token,c,confirm);if(decision.outcome()!=null)return decision.outcome();if(decision.claim()==null)return Mutation.of(decision.status());
        var claim=decision.claim();
        try{
            if(!authorized(h,a,permission)){var m=Mutation.of(Status.DENIED);store.finish(claim,m,false);return m;}
            Instant requested=clock.instant();Status check=store.check(claim,requested);if(check!=Status.READY){var m=Mutation.of(check);store.finish(claim,m,false);return m;}
            Guard guard=new Guard(store,claim,decision.plan(),a,c,requested);WriteResult result;
            try{result=Objects.requireNonNull(repository.change(a,c,requested,address,guard));}finally{guard.active=false;}
            if(guard.misused||result.status()==Status.COMMIT_UNKNOWN||result.status()==Status.COMMITTED_UNSAFE)return uncertain(store,claim,result.status()==Status.COMMITTED_UNSAFE?Status.COMMITTED_UNSAFE:Status.COMMIT_UNKNOWN);
            if(AttendanceManagementResult.successful(result.status())){
                if(guard.approved==null||result.status()!=guard.approved.status()||!guard.approved.after(result.saved().id()).equals(result.saved()))return uncertain(store,claim,Status.COMMITTED_UNSAFE);
                if(!authorized(h,a,permission))return uncertain(store,claim,Status.COMMITTED_UNSAFE);
                var out=new Mutation(result.status(),result.saved().id(),result.saved().version());
                return store.finish(claim,out,true)?out:uncertain(store,claim,Status.COMMITTED_UNSAFE);
            }
            // Contract: non-success returned here is definite no-write/rollback, not unknown commit.
            if(result.status()==Status.READY||result.status()==Status.CONFIRMED||result.status()==Status.CONFIRMATION_REQUIRED)return uncertain(store,claim,Status.COMMIT_UNKNOWN);
            var out=Mutation.of(result.status());store.finish(claim,out,false);return out;
        }catch(RuntimeException e){return uncertain(store,claim,Status.COMMIT_UNKNOWN);}
    }
    private Mutation uncertain(AttendanceConfirmationStore store,AttendanceConfirmationStore.Claim claim,Status status){store.uncertain(claim);return Mutation.of(status);}
    private final class Guard implements WriteGuard {
        final AttendanceConfirmationStore store;final AttendanceConfirmationStore.Claim claim;final Plan previous;final StaffPrincipal actor;final Command command;final Instant requested;final Thread owner=Thread.currentThread();
        volatile boolean active=true,misused;boolean called;Plan approved;
        Guard(AttendanceConfirmationStore s,AttendanceConfirmationStore.Claim c,Plan p,StaffPrincipal a,Command cmd,Instant t){store=s;claim=c;previous=p;actor=a;command=cmd;requested=t;}
        public Gate recheck(Snapshot latest,Instant time){
            if(Thread.currentThread()!=owner||!active||called){misused=true;return Gate.reject(Status.INTERNAL_ERROR);}called=true;
            if(time==null||time.isBefore(requested)){store.uncertain(claim);return Gate.reject(Status.CLOCK_INVALID);}
            Status checked=store.check(claim,time);if(checked!=Status.READY)return Gate.reject(checked);
            Plan p=policy.plan(actor,command,latest,time);if(!p.planned())return Gate.reject(p.status());
            if(!previous.premises().equals(p.premises()))return Gate.reject(Status.RECONFIRM_REQUIRED);
            checked=store.check(claim,time);if(checked!=Status.READY)return Gate.reject(checked);
            approved=p;return new Gate(Status.READY,p);
        }
    }
    public Detail getDetail(SessionService.Handle h,StaffPrincipal a,long id){
        if(!available())return Detail.of(Status.UNAVAILABLE);if(id<=0)return Detail.of(Status.INPUT_INVALID);
        if(!authorized(h,a,Permission.VIEW_ATTENDANCE))return Detail.of(Status.DENIED);
        try{Instant n=clock.instant();var r=repository.detail(a,id,n);if(r.status()!=Status.READY)return Detail.of(r.status());Attendance row=r.row();
            if(row.id()!=id)return Detail.of(Status.INTERNAL_ERROR);
            if(row.isDeleted()&&!authorized(h,a,Permission.RESTORE_ATTENDANCE))return Detail.of(Status.DENIED);
            if(!authorized(h,a,Permission.VIEW_ATTENDANCE))return Detail.of(Status.DENIED);
            var state=new AttendanceStateResolver().resolve(row.attendanceDate(),n.atZone(ZoneId.of("Asia/Tokyo")).toLocalDate(),true,row.attendanceType(),row.actualStartAtEpochS(),row.actualEndAtEpochS(),row.isDeleted());
            return new Detail(Status.READY,row,state,new AttendanceCalculator().calculate(row.attendanceType(),row.attendanceDate(),row.scheduledStartTime(),row.scheduledEndTime(),row.actualStartAtEpochS(),row.actualEndAtEpochS()));
        }catch(RuntimeException e){return Detail.of(Status.INTERNAL_ERROR);}
    }
    public HistoryView getHistory(SessionService.Handle h,StaffPrincipal a,long id){
        if(!available())return new HistoryView(Status.UNAVAILABLE,List.of());if(id<=0)return new HistoryView(Status.INPUT_INVALID,List.of());
        if(!authorized(h,a,Permission.VIEW_ATTENDANCE_HISTORY))return new HistoryView(Status.DENIED,List.of());
        try{var result=Objects.requireNonNull(repository.history(a,id,clock.instant()));if(!authorized(h,a,Permission.VIEW_ATTENDANCE_HISTORY))return new HistoryView(Status.DENIED,List.of());
            if(result.status()!=Status.READY)return new HistoryView(result.status(),List.of());
            if(result.target().id()!=id)return new HistoryView(Status.INTERNAL_ERROR,List.of());
            if(result.target().isDeleted()&&!authorized(h,a,Permission.RESTORE_ATTENDANCE))return new HistoryView(Status.DENIED,List.of());
            long lastTime=Long.MIN_VALUE,lastId=0;Set<Long> ids=new HashSet<>();var serializer=new AttendanceHistorySerializer();
            for(var r:result.rows()){
                if(r.attendanceId()!=id||!ids.add(r.id())||r.operatedAtEpochMs()<lastTime||(r.operatedAtEpochMs()==lastTime&&r.id()<=lastId))return new HistoryView(Status.INTERNAL_ERROR,List.of());
                Attendance before=r.beforeJson()==null?null:serializer.read(r.beforeJson()),after=serializer.read(r.afterJson());
                if(after.id()!=id||after.userId()!=result.target().userId()||!after.attendanceDate().equals(result.target().attendanceDate())||after.version()>result.target().version())return new HistoryView(Status.INTERNAL_ERROR,List.of());
                serializer.change(Operation.valueOf(r.operation()),before,after,r.staffId(),r.reason(),r.operatedAtEpochMs());
                lastTime=r.operatedAtEpochMs();lastId=r.id();
            }
            return new HistoryView(Status.READY,result.rows());
        }catch(RuntimeException e){return new HistoryView(Status.INTERNAL_ERROR,List.of());}
    }
    public Listing list(SessionService.Handle h,StaffPrincipal a,LocalDate date,boolean deleted,Long userId,long page){
        if(!available())return Listing.of(Status.UNAVAILABLE);
        Permission permission=deleted?Permission.RESTORE_ATTENDANCE:Permission.VIEW_ATTENDANCE;
        if(!authorized(h,a,permission))return Listing.of(Status.DENIED);
        try{
            var n=clock.instant();var today=LocalDate.ofInstant(n,ZoneId.of("Asia/Tokyo"));
            if(date==null||date.isAfter(today)||date.getYear()<1000||date.getYear()>9999||userId!=null&&userId<=0||page<1||page-1>Long.MAX_VALUE/AttendanceRepository.PAGE_SIZE)return Listing.of(Status.INPUT_INVALID);
            var result=Objects.requireNonNull(repository.list(a,new ListCriteria(date,deleted,userId,page),n));
            if(result.status()!=Status.READY)return Listing.of(result.status());
            long size=AttendanceRepository.PAGE_SIZE,max=result.total()==0?1:(result.total()-1)/size+1,expected=Math.min(page,max);
            if(result.page()!=expected||result.rows().size()!=Math.min(size,result.total()-(expected-1)*size))return Listing.of(Status.INTERNAL_ERROR);
            var ids=new HashSet<Long>();var activeUsers=new HashSet<Long>();var rows=new ArrayList<ListRow>();long prevUser=0,prevId=0;
            for(var entry:result.rows()){
                var r=entry.row();var u=entry.user();
                if(!ids.add(r.id())||r.userId()!=u.id()||!r.attendanceDate().equals(date)||r.isDeleted()!=deleted||userId!=null&&r.userId()!=userId||!deleted&&!activeUsers.add(r.userId())||r.userId()<prevUser||r.userId()==prevUser&&r.id()<=prevId)return Listing.of(Status.INTERNAL_ERROR);
                prevUser=r.userId();prevId=r.id();
                var state=new AttendanceStateResolver().resolve(date,today,true,r.attendanceType(),r.actualStartAtEpochS(),r.actualEndAtEpochS(),deleted);
                var metrics=new AttendanceCalculator().calculate(r.attendanceType(),date,r.scheduledStartTime(),r.scheduledEndTime(),r.actualStartAtEpochS(),r.actualEndAtEpochS());
                rows.add(new ListRow(r,u.name(),state,metrics));
            }
            return authorized(h,a,permission)?new Listing(Status.READY,rows,result.total(),result.page()):Listing.of(Status.DENIED);
        }catch(RuntimeException e){return Listing.of(Status.INTERNAL_ERROR);}
    }
}
