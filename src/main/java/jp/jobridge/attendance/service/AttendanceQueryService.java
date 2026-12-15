package jp.jobridge.attendance.service;

import java.time.*;
import java.util.Objects;
import jp.jobridge.attendance.dto.*;
import jp.jobridge.attendance.dto.AttendanceManagementResult.Status;
import jp.jobridge.attendance.repository.AttendanceQueryRepository;
import jp.jobridge.attendance.security.*;

/** DB-independent, no bean/fallback. All session checks here are non-extending.
 * Explicit user activity belongs to the future Web adapter, never the polling path. */
public final class AttendanceQueryService {
    private static final ZoneId JST=ZoneId.of("Asia/Tokyo");
    private final AttendanceQueryRepository repository;
    private final SessionService sessions;
    private final Clock clock;
    private final AttendanceQueryAssembler assembler=new AttendanceQueryAssembler();
    public AttendanceQueryService(AttendanceQueryRepository repository,SessionService sessions,Clock clock){
        this.repository=repository;this.sessions=Objects.requireNonNull(sessions);this.clock=Objects.requireNonNull(clock);
    }
    public boolean available(){return repository!=null;}
    private boolean authorized(SessionService.Handle h,StaffPrincipal a){
        return a!=null && a.staffId()>0 && a.authVersion()>0
                && new AuthorizationPolicy().isAllowed(ActorType.STAFF,a.role(),a.mustChangePassword(),Permission.VIEW_ATTENDANCE)
                && sessions.validate(h,a,false)!=null;
    }
    public AttendanceSearchPage search(SessionService.Handle h,StaffPrincipal a,AttendanceQueryCondition condition){
        try {
            if(!authorized(h,a))return AttendanceSearchPage.failure(Status.DENIED);
            if(condition==null)return AttendanceSearchPage.failure(Status.INPUT_INVALID);
            Instant requested=clock.instant(); LocalDate date=LocalDate.ofInstant(requested,JST);
            try{condition.validateReference(date);}catch(IllegalArgumentException invalid){return AttendanceSearchPage.failure(Status.INPUT_INVALID);}
            if(!available())return AttendanceSearchPage.failure(Status.UNAVAILABLE);
            var acc=assembler.start(condition,date);Status result;
            try{result=repository.search(a,condition,date,requested,acc::accept);}
            catch(RuntimeException failure){result=Status.INTERNAL_ERROR;}finally{acc.close();}
            if(!authorized(h,a))return AttendanceSearchPage.failure(Status.DENIED);
            if(!AttendanceQueryRepository.validStatus(result))return AttendanceSearchPage.failure(Status.INTERNAL_ERROR);
            if(result!=Status.READY)return AttendanceSearchPage.failure(result);
            Instant finished=clock.instant();if(finished.isBefore(requested))return AttendanceSearchPage.failure(Status.CLOCK_INVALID);
            return acc.page(finished);
        }catch(RuntimeException failure){return AttendanceSearchPage.failure(Status.INTERNAL_ERROR);}
    }
    public DashboardSnapshot getDashboard(SessionService.Handle h,StaffPrincipal a){
        try {
            if(!authorized(h,a))return DashboardSnapshot.failure(Status.DENIED);
            if(!available())return DashboardSnapshot.failure(Status.UNAVAILABLE);
            Instant requested=clock.instant();LocalDate date=LocalDate.ofInstant(requested,JST);
            var acc=assembler.start(AttendanceQueryCondition.day(date,1),date);
            AttendanceQueryRepository.DashboardRead result;
            try{result=Objects.requireNonNull(repository.dashboard(a,date,requested,acc::accept));}
            catch(RuntimeException failure){result=new AttendanceQueryRepository.DashboardRead(Status.INTERNAL_ERROR,null);}finally{acc.close();}
            if(!authorized(h,a))return DashboardSnapshot.failure(Status.DENIED);
            if(result.status()!=Status.READY)return DashboardSnapshot.failure(result.status());
            Instant finished=clock.instant();if(finished.isBefore(requested))return DashboardSnapshot.failure(Status.CLOCK_INVALID);
            return new DashboardSnapshot(Status.READY,date,finished,acc.dayCounts(),result.pastIncompleteCount());
        }catch(RuntimeException failure){return DashboardSnapshot.failure(Status.INTERNAL_ERROR);}
    }
    public AttendanceSearchPage findIncomplete(SessionService.Handle h,StaffPrincipal a,Long userId,long page){
        try{return search(h,a,AttendanceQueryCondition.incomplete(userId,page));}
        catch(IllegalArgumentException invalid){return AttendanceSearchPage.failure(Status.INPUT_INVALID);}
    }
}
