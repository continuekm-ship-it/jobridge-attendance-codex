package jp.jobridge.attendance.service;

import java.security.SecureRandom;
import java.time.*;
import java.util.*;
import jp.jobridge.attendance.dto.ScheduleManagementResult.Status;
import jp.jobridge.attendance.dto.ScheduleManagementResult.Mutation;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.service.ScheduleChangePolicy.*;

/** Same lifecycle principles as UserRegistrationTokenStore, but schedule-specific binding.
 * Package private: only server Service/Handle can obtain this store and its claim. */
final class ScheduleConfirmationStore {
    private static final ZoneId JST=ZoneId.of("Asia/Tokyo");
    static final Duration TTL=Duration.ofMinutes(10);
    static final int LIMIT=10;
    private static final SecureRandom RANDOM=new SecureRandom();
    private final SessionService sessions;
    private final SessionService.Handle handle;
    private final StaffPrincipal owner;
    private final Clock clock;
    private final Map<String,Entry> entries=new HashMap<>();
    private boolean closed;
    private Instant last;
    private enum Phase { WAITING, READY, PROCESSING, COMPLETED, FAILED }
    static final class Claim { private Claim() {} @Override public String toString(){return "ScheduleClaim[REDACTED]";} }
    private static final class Entry {
        final Instant expires; final Plan plan; Phase phase; Claim claim; Mutation outcome;
        Entry(Instant expires,Plan p){this.expires=expires;plan=p;phase=p.premises().warnings().isEmpty()?Phase.READY:Phase.WAITING;}
    }
    record Issued(Status status,String token){@Override public String toString(){return "ScheduleIssued["+status+"]";}}
    record Decision(Status status,Claim claim,Plan plan,Mutation outcome){@Override public String toString(){return "ScheduleDecision["+status+"]";}}
    ScheduleConfirmationStore(SessionService s,SessionService.Handle h,StaffPrincipal a,Clock c){sessions=s;handle=h;owner=a;clock=c;}
    private Instant now(){
        if(closed)return null;
        Instant n;
        try{n=clock.instant();}catch(RuntimeException e){close();return null;}
        if(n==null || (last!=null&&n.isBefore(last)) || !sessions.liveScheduleHandle(handle,owner,n)){close();return null;}
        last=n;return n;
    }
    private void close(){closed=true;sessions.invalidate(handle);}
    private boolean matches(SessionService.Handle h,StaffPrincipal a){return h==handle&&owner.equals(a);}
    private void expire(Instant n){entries.values().removeIf(e->e.phase!=Phase.PROCESSING&&!n.isBefore(e.expires));}
    synchronized Issued issue(SessionService.Handle h,StaffPrincipal a,Plan plan){
        if(!matches(h,a))return new Issued(Status.DENIED,null);
        Instant n=now();if(n==null)return new Issued(Status.DENIED,null);
        if(plan==null||!plan.planned()||!owner.equals(plan.premises().actor())||n.isBefore(plan.operationTime()))return new Issued(Status.TOKEN_REJECTED,null);
        expire(n);if(entries.size()>=LIMIT)return new Issued(Status.CAPACITY,null);
        byte[] bytes=new byte[32];RANDOM.nextBytes(bytes);String token=Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        if(entries.containsKey(token))return new Issued(Status.INTERNAL_ERROR,null);
        // Expiration starts at the preview's operation time, not after slow reads or confirmations.
        Instant expires=plan.operationTime().plus(TTL);if(!n.isBefore(expires))return new Issued(Status.TOKEN_REJECTED,null);
        Entry e=new Entry(expires,plan);entries.put(token,e);
        return new Issued(e.phase==Phase.WAITING?Status.CONFIRMATION_REQUIRED:Status.READY,token);
    }
    private static Decision decision(Status s){return new Decision(s,null,null,null);}
    synchronized Decision access(SessionService.Handle h,StaffPrincipal a,String token,Command command,boolean confirm){
        if(!matches(h,a))return decision(Status.DENIED);
        Instant n=now();if(n==null)return decision(Status.DENIED);
        expire(n);Entry e=token==null||token.length()!=43?null:entries.get(token);
        if(e==null||!n.isBefore(e.expires)||!e.plan.premises().command().equals(command))return decision(Status.TOKEN_REJECTED);
        return switch(e.phase){
            case WAITING -> {if(confirm){e.phase=Phase.READY;yield decision(Status.CONFIRMED);}yield decision(Status.CONFIRMATION_REQUIRED);}
            case READY -> {if(confirm)yield decision(Status.CONFIRMED);e.claim=new Claim();e.phase=Phase.PROCESSING;yield new Decision(Status.READY,e.claim,e.plan,null);}
            case PROCESSING -> decision(Status.PROCESSING);
            case COMPLETED -> new Decision(Status.ALREADY_COMPLETED,null,null,e.outcome);
            case FAILED -> new Decision(e.outcome.status(),null,null,e.outcome);
        };
    }
    private Entry processing(Claim claim){if(claim!=null)for(Entry e:entries.values())if(e.phase==Phase.PROCESSING&&e.claim==claim)return e;throw new IllegalStateException("INVALID_SCHEDULE_CLAIM");}
    /** Before business writes, check current time and the locked transaction's single operation time.
     * No StaffRepository/DB call here. Processing entries cannot be evicted. */
    synchronized Status check(Claim claim,Instant operationTime){
        Entry e=processing(claim);Instant n=now();if(n==null)return Status.DENIED;
        if(operationTime==null||operationTime.isBefore(e.plan.operationTime())||n.isBefore(operationTime)){close();return Status.CLOCK_REGRESSION;}
        if(!n.isBefore(e.expires)||!operationTime.isBefore(e.expires))return Status.TOKEN_REJECTED;
        // Do not approve a plan if even the in-lock calculation crossed JST midnight.
        LocalDate day=n.atZone(JST).toLocalDate();
        if(!day.equals(operationTime.atZone(JST).toLocalDate()))
            return e.plan.premises().command().date().isBefore(day)?Status.PAST_DATE:Status.RECONFIRM_REQUIRED;
        return Status.READY;
    }
    synchronized void finish(Claim claim,Mutation result,boolean success){Entry e=processing(claim);e.claim=null;e.outcome=result;e.phase=success?Phase.COMPLETED:Phase.FAILED;}
    /** A committed operation may settle past token expiry, but not notify success after invalidation. */
    synchronized boolean finishSuccess(Claim claim,Mutation result){
        Entry e=processing(claim);if(now()==null)return false;
        e.claim=null;e.outcome=result;e.phase=Phase.COMPLETED;return true;
    }
    synchronized void uncertain(Claim claim,Mutation result){Entry e=processing(claim);e.claim=null;e.outcome=result;e.phase=Phase.FAILED;close();}
}
