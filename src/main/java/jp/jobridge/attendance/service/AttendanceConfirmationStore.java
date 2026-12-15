package jp.jobridge.attendance.service;

import java.security.SecureRandom;
import java.time.*;
import java.util.*;
import jp.jobridge.attendance.dto.AttendanceManagementResult.*;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.service.AttendanceChangePolicy.*;

/** One store per login Handle; no DB call while holding the monitor. */
final class AttendanceConfirmationStore {
    static final Duration TTL=Duration.ofMinutes(10);
    static final int LIMIT=10;
    private static final SecureRandom RANDOM=new SecureRandom();
    private final SessionService sessions;private final SessionService.Handle handle;private final StaffPrincipal owner;private final Clock clock;
    private final Map<String,Entry> entries=new HashMap<>();private Instant last;private boolean closed;
    enum Phase { WAITING, READY, PROCESSING, COMPLETED, FAILED }
    static final class Claim {private Claim(){} @Override public String toString(){return "AttendanceClaim[REDACTED]";}}
    private static final class Entry {
        final Plan plan;final Instant expires;Phase phase;Claim claim;Mutation outcome;
        Entry(Plan p,Instant time){plan=p;expires=time.plus(TTL);phase=p.warnings().isEmpty()?Phase.READY:Phase.WAITING;}
    }
    record Decision(Status status,Claim claim,Plan plan,Mutation outcome){static Decision of(Status s){return new Decision(s,null,null,null);}}
    AttendanceConfirmationStore(SessionService s,SessionService.Handle h,StaffPrincipal a,Clock c){sessions=s;handle=h;owner=a;clock=c;}
    private boolean matches(SessionService.Handle h,StaffPrincipal a){return handle==h&&owner.equals(a);}
    private Status observe(Instant now){
        if(closed)return Status.TOKEN_REJECTED;
        if(now==null||(last!=null&&now.isBefore(last))){close();return Status.CLOCK_INVALID;}
        last=now;
        if(!sessions.liveAttendanceHandle(handle,owner,now)){close();return Status.DENIED;}
        entries.values().removeIf(e->e.phase!=Phase.PROCESSING&&!now.isBefore(e.expires));return Status.READY;
    }
    private void close(){closed=true;entries.clear();sessions.invalidate(handle);}
    synchronized Preview issue(SessionService.Handle h,StaffPrincipal a,Plan p){
        if(!matches(h,a))return Preview.of(Status.DENIED);
        Instant now=clock.instant();Status state=observe(now);if(state!=Status.READY)return Preview.of(state);
        if(p==null||!p.planned()||p.actorId()!=a.staffId()||!AttendanceChangePolicy.allowed(a,AttendanceChangePolicy.permission(p.premises().command().operation())))return Preview.of(Status.DENIED);
        if(now.toEpochMilli()<p.operationMs()){close();return Preview.of(Status.CLOCK_INVALID);}
        if(entries.size()>=LIMIT)return Preview.of(Status.LIMIT_REACHED);
        byte[] bytes=new byte[32];String token;do{RANDOM.nextBytes(bytes);token=Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);}while(entries.containsKey(token));
        Entry e=new Entry(p,now);entries.put(token,e);var c=p.premises().command();
        var data=new PreviewData(c.userId(),c.date(),c.targetId(),c.expectedVersion(),c.operation().name(),p.before(),p.premises().values(),c.reason(),p.nextVersion());
        return new Preview(e.phase==Phase.WAITING?Status.CONFIRMATION_REQUIRED:Status.READY,token,p.warnings(),data);
    }
    synchronized Decision act(SessionService.Handle h,StaffPrincipal a,String token,Command c,boolean confirm){
        if(!matches(h,a))return Decision.of(Status.DENIED);
        Status state=observe(clock.instant());if(state!=Status.READY)return Decision.of(state);
        Entry e=token==null||token.length()!=43?null:entries.get(token);if(e==null)return Decision.of(Status.TOKEN_REJECTED);
        if(!e.plan.premises().command().equals(c))return Decision.of(Status.TOKEN_MISMATCH);
        if(e.phase==Phase.PROCESSING)return Decision.of(Status.IN_PROGRESS);
        if(e.phase==Phase.COMPLETED||e.phase==Phase.FAILED)return new Decision(e.outcome.status(),null,null,e.outcome);
        if(confirm){e.phase=Phase.READY;return Decision.of(Status.CONFIRMED);}
        if(e.phase==Phase.WAITING)return Decision.of(Status.CONFIRMATION_REQUIRED);
        e.phase=Phase.PROCESSING;e.claim=new Claim();return new Decision(Status.READY,e.claim,e.plan,null);
    }
    private Entry processing(Claim c){if(c!=null)for(Entry e:entries.values())if(e.phase==Phase.PROCESSING&&e.claim==c)return e;return null;}
    synchronized Status check(Claim c,Instant time){Status state=observe(time);if(state!=Status.READY)return state;Entry e=processing(c);return e==null||!time.isBefore(e.expires)?Status.TOKEN_REJECTED:Status.READY;}
    synchronized boolean finish(Claim c,Mutation result,boolean success){
        Entry e=processing(c);if(e==null)return false;
        if(success){Instant now=clock.instant();if(observe(now)!=Status.READY||!now.isBefore(e.expires))return false;}
        e.outcome=result;e.phase=success?Phase.COMPLETED:Phase.FAILED;e.claim=null;return true;
    }
    synchronized void uncertain(Claim c){close();}
}
