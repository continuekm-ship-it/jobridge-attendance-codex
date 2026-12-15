package jp.jobridge.attendance.service;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import jp.jobridge.attendance.dto.StaffSummary;
import jp.jobridge.attendance.dto.UserManagementResult.*;
import jp.jobridge.attendance.model.*;
import jp.jobridge.attendance.repository.StaffRepository;
import jp.jobridge.attendance.repository.UserRepository;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.security.UserRegistrationTokenStore.Binding;
import jp.jobridge.attendance.service.UserChangePolicy.Input;
import static jp.jobridge.attendance.service.UserService.Step.*;
import static jp.jobridge.attendance.dto.UserManagementResult.Status.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class UserServiceTests {
    private static final Instant NOW = Instant.parse("2026-12-15T01:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final LocalDate DAY = LocalDate.of(2026,12,15);
    private static final Input INPUT = new Input("架空利用者", null, DAY,null,UserStatus.ACTIVE);
    private static final StaffPrincipal ACTOR = new StaffPrincipal(1,StaffRole.STAFF,2,false);
    private static final User USER = new User(9,"架空利用者",null,DAY,null,UserStatus.ACTIVE,3,NOW.toEpochMilli(),NOW.toEpochMilli());
    private static final UserStatusHistory HISTORY = new UserStatusHistory(4,9,DAY,UserStatus.ACTIVE,DAY,null,1,NOW.toEpochMilli());
    private static final class Accounts implements StaffRepository {
        volatile boolean active = true;
        volatile long version = 2;
        @Override public Optional<StaffAccount> findById(long id) {
            return id == 1 ? Optional.of(new StaffAccount(1,"synthetic","架空職員","synthetic-hash",StaffRole.STAFF,
                    active,false,0,null,version,1,0,0)) : Optional.empty();
        }
        @Override public Optional<StaffAccount> findByLoginId(String id) { return Optional.empty(); }
        @Override public List<StaffSummary> findAllSummaries() { return List.of(); }
    }
    private static class Fake implements UserRepository {
        final AtomicInteger previews = new AtomicInteger(), writes = new AtomicInteger(), reads = new AtomicInteger();
        volatile Preview preview = new Preview(READY,null,null,0,null,false);
        volatile WriteResult result = new WriteResult(CREATED,9L);
        volatile Listing listing = new Listing(SUCCESS,List.of(),0,1);
        volatile Detail detail = new Detail(SUCCESS,USER,List.of(HISTORY));
        volatile boolean failure, previewFailure;
        volatile Binding binding;
        volatile SearchCriteria criteria;
        Runnable beforeWrite = () -> {};
        @Override public Listing search(StaffPrincipal actor,SearchCriteria criteria,Instant requested) {
            reads.incrementAndGet(); this.criteria=criteria; return listing;
        }
        @Override public Detail detail(StaffPrincipal actor,long userId,Instant requested) { reads.incrementAndGet(); return detail; }
        @Override public Preview preview(StaffPrincipal actor,Binding command,Instant requested) {
            previews.incrementAndGet(); if(previewFailure) throw new IllegalStateException("secret"); return preview;
        }
        @Override public WriteResult change(StaffPrincipal actor,Binding confirmed,Instant requested,String address) {
            writes.incrementAndGet(); binding=confirmed; beforeWrite.run();
            if(failure) throw new IllegalStateException("secret"); return result;
        }
    }
    private final Accounts accounts = new Accounts();
    private final SessionService sessions = new SessionService(accounts,CLOCK);
    private final SessionService.Handle handle = sessions.open(ACTOR);
    private final Fake repo = new Fake();
    private final UserService service = new UserService(repo,sessions,CLOCK);
    private String issue() { var r=service.issue(handle,ACTOR); assertEquals(ISSUED,r.status()); return r.token(); }
    private Mutation create(String token, Input value, UserService.Step step) { return service.createUser(handle,ACTOR,token,value,step,null); }
    private Mutation update(String token,long version,Input value,UserService.Step step) {
        return service.updateUser(handle,ACTOR,token,9,version,value,null,step,null);
    }
    private void editPreview() { repo.preview=new UserRepository.Preview(READY,USER,HISTORY,0,null,false); }
    @Test void usrT04T05CreatePassesNormalizedCommandOnlyOnce() {
        var result=create(issue(),new Input("　架空利用者 ","　",DAY,null,UserStatus.ACTIVE),SUBMIT);
        assertEquals(CREATED,result.status()); assertEquals(9L,result.userId().longValue());
        assertEquals(INPUT,repo.binding.input()); assertEquals(Set.of(),repo.binding.reasons()); assertEquals(1,repo.writes.get());
    }
    @Test void usrT13T35DuplicateNeedsDisplayedConfirmationBeforeWrite() {
        repo.preview=new UserRepository.Preview(READY,null,null,0,null,true); String token=issue();
        assertEquals(TOKEN_REJECTED,create(token,INPUT,CONFIRM).status());
        assertEquals(CONFIRMATION_REQUIRED,create(token,INPUT,SUBMIT).status()); assertEquals(0,repo.writes.get());
        assertEquals(CONFIRMED,create(token,INPUT,CONFIRM).status()); assertEquals(0,repo.writes.get());
        assertEquals(CREATED,create(token,INPUT,SUBMIT).status()); assertEquals(Set.of(UserChangePolicy.Confirmation.DUPLICATE_NAME),repo.binding.reasons());
    }
    @Test void usrT43ReplayUsesStoredResultBeforeDuplicateRecalculation() {
        String t=issue(); assertEquals(CREATED,create(t,INPUT,SUBMIT).status()); int n=repo.previews.get();
        repo.previewFailure=true;
        var again=create(t,INPUT,SUBMIT); assertEquals(ALREADY_COMPLETED,again.status()); assertEquals(9L,again.userId().longValue());
        assertEquals(n,repo.previews.get()); assertEquals(1,repo.writes.get());
    }
    @Test void usrT44ConcurrentRequestsOnlyOneRepositoryWrite() throws Exception {
        String t=issue(); var entered=new CountDownLatch(1); var release=new CountDownLatch(1);
        repo.beforeWrite=()->{entered.countDown(); try { if(!release.await(3,TimeUnit.SECONDS)) throw new IllegalStateException(); }
            catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException();}};
        try(var pool=Executors.newSingleThreadExecutor()) {
            var first=pool.submit(()->create(t,INPUT,SUBMIT));
            try { assertTrue(entered.await(2,TimeUnit.SECONDS)); assertEquals(PROCESSING,create(t,INPUT,SUBMIT).status()); }
            finally { release.countDown(); }
            assertEquals(CREATED,first.get(3,TimeUnit.SECONDS).status());
        }
        assertEquals(1,repo.writes.get());
    }
    @Test void usrT45T64ChangedInputCannotReuseConfirmedToken() {
        String t=issue(); repo.preview=new UserRepository.Preview(READY,null,null,0,null,true);
        assertEquals(CONFIRMATION_REQUIRED,create(t,INPUT,INSPECT).status());
        assertEquals(CONFIRMED,create(t,INPUT,CONFIRM).status());
        assertEquals(TOKEN_REJECTED,create(t,new Input("別名",null,DAY,null,UserStatus.ACTIVE),SUBMIT).status()); assertEquals(0,repo.writes.get());
    }
    @Test void usrT64ChangedServerReasonRequiresNewConfirmation() {
        String t=issue(); assertEquals(READY,create(t,INPUT,INSPECT).status());
        repo.preview=new UserRepository.Preview(READY,null,null,0,null,true);
        assertEquals(RECONFIRM_REQUIRED,create(t,INPUT,SUBMIT).status()); assertEquals(0,repo.writes.get());
    }
    @Test void usrT14T40NameChangeUsesUpdateAndReplayIgnoresNewVersion() {
        editPreview(); repo.result=new UserRepository.WriteResult(UPDATED,9L);
        String t=issue(); var v=new Input("新氏名",null,DAY,null,UserStatus.ACTIVE);
        assertEquals(UPDATED,update(t,3,v,SUBMIT).status()); repo.previewFailure=true;
        assertEquals(ALREADY_COMPLETED,update(t,3,v,SUBMIT).status()); assertEquals(3,repo.binding.expectedVersion()); assertEquals(1,repo.writes.get());
    }
    @Test void usrT15T42T88OldVersionRejectedEvenUnchanged() {
        editPreview(); assertEquals(CONFLICT,update(issue(),2,INPUT,SUBMIT).status()); assertEquals(0,repo.writes.get());
    }
    @Test void usrT17T50StatusChangeRequiresConfirmationAndPassesReason() {
        editPreview(); repo.result=new UserRepository.WriteResult(UPDATED,9L);
        var v=new Input(INPUT.name(),null,DAY,null,UserStatus.ENDED); String t=issue();
        assertEquals(CONFIRMATION_REQUIRED,update(t,3,v,SUBMIT).status());
        assertEquals(CONFIRMED,update(t,3,v,CONFIRM).status()); assertEquals(UPDATED,update(t,3,v,SUBMIT).status());
        assertEquals(Set.of(UserChangePolicy.Confirmation.STATUS_CHANGE),repo.binding.reasons());
    }
    @Test void usrT41T74UnchangedRequiresRepositoryAuditCommit() {
        editPreview(); repo.result=new UserRepository.WriteResult(UNCHANGED,9L);
        assertEquals(UNCHANGED,update(issue(),3,INPUT,SUBMIT).status()); assertEquals(1,repo.writes.get());
    }
    @Test void usrT69T90T93InconsistentPreviewStopsBeforeWrite() {
        repo.preview=new UserRepository.Preview(READY,USER,null,0,null,false);
        assertEquals(INCONSISTENT_STATE,update(issue(),3,INPUT,SUBMIT).status());
        repo.preview=new UserRepository.Preview(READY,USER,HISTORY,2,null,false);
        assertEquals(INCONSISTENT_STATE,update(issue(),3,INPUT,SUBMIT).status()); assertEquals(0,repo.writes.get());
    }
    @Test void usrT47T92UnknownWriteInvalidatesSessionNoRetry() {
        String t=issue(); repo.failure=true; var r=create(t,INPUT,SUBMIT);
        assertEquals(COMMIT_UNKNOWN,r.status()); assertNull(r.userId()); assertFalse(r.toString().contains("secret"));
        assertEquals(DENIED,create(t,INPUT,SUBMIT).status()); assertEquals(DENIED,service.issue(handle,ACTOR).status());
        assertEquals(1,repo.writes.get()); assertNull(sessions.validate(handle,ACTOR,false));
    }
    @Test void usrT68T91ConfirmedRollbackNoSuccessAndNoReuse() {
        editPreview(); repo.result=new UserRepository.WriteResult(ROLLED_BACK,null); String t=issue();
        assertEquals(ROLLED_BACK,update(t,3,INPUT,SUBMIT).status()); assertEquals(ROLLED_BACK,update(t,3,INPUT,SUBMIT).status());
        assertEquals(1,repo.writes.get()); assertNotNull(sessions.validate(handle,ACTOR,false)); assertNotEquals(t,issue());
    }
    @Test void supplementalUnsafeCommitAndMismatchedResultFailClosed() {
        editPreview(); repo.result=new UserRepository.WriteResult(UPDATED,10L);
        assertEquals(COMMITTED_UNSAFE,update(issue(),3,INPUT,SUBMIT).status()); assertNull(sessions.validate(handle,ACTOR,false));
    }
    @Test void usrT96SessionLostDuringWriteNoSuccessNotification() {
        repo.beforeWrite=()->sessions.invalidate(handle);
        assertEquals(COMMITTED_UNSAFE,create(issue(),INPUT,SUBMIT).status()); assertEquals(1,repo.writes.get());
    }
    @Test void usrT22T75DeniedOrUnavailableDoesNotUseUserRepository() {
        assertEquals(DENIED,service.issue(handle,null).status());
        var forced=new StaffPrincipal(1,StaffRole.STAFF,2,true);
        assertEquals(DENIED,service.issue(sessions.open(forced),forced).status());
        assertEquals(UNAVAILABLE,new UserService(null,sessions,CLOCK).issue(handle,ACTOR).status());
        accounts.version=3; assertEquals(DENIED,service.initialList(handle,ACTOR).status());
        assertEquals(0,repo.previews.get()+repo.writes.get()+repo.reads.get());
    }
    @Test void supplementalStoreUniquePerHandleIncludingConcurrentAccess() throws Exception {
        var held=sessions.userTokens(handle,ACTOR);
        try(var pool=Executors.newFixedThreadPool(2)) {
            var a=pool.submit(()->sessions.userTokens(handle,ACTOR)); var b=pool.submit(()->sessions.userTokens(handle,ACTOR));
            var first=a.get(3,TimeUnit.SECONDS); assertNotNull(first); assertSame(first,b.get(3,TimeUnit.SECONDS));
            assertNotSame(first,sessions.userTokens(sessions.open(ACTOR),ACTOR));
        }
        sessions.invalidate(handle); assertNull(sessions.userTokens(handle,ACTOR));
        assertEquals(jp.jobridge.attendance.security.UserRegistrationTokenStore.Status.CLOSED, held.issue(handle,ACTOR).status());
    }
    @Test void usrT02T33T79SearchEscapesAndDefaultsActive() {
        assertEquals(SUCCESS,service.initialList(handle,ACTOR).status()); assertEquals(UserStatus.ACTIVE,repo.criteria.status());
        assertNull(repo.criteria.likePattern()); assertEquals(1,repo.criteria.requestedPage());
        assertEquals(SUCCESS,service.search(handle,ACTOR,"　a!%_　",null,1).status());
        assertEquals("%a!!!%!_%",repo.criteria.likePattern()); assertNull(repo.criteria.status());
    }
    @Test void usrT61T80InvalidPageAndSearchRejectedBeforeRepository() {
        assertEquals(INVALID_INPUT,service.search(handle,ACTOR,"x".repeat(101),null,1).status());
        assertEquals(INVALID_INPUT,service.search(handle,ACTOR,null,null,0).status());
        assertEquals(INVALID_INPUT,service.search(handle,ACTOR,null,null,Long.MAX_VALUE).status()); assertEquals(0,repo.reads.get());
    }
    @Test void usrT03T34T81PageBoundsAndMalformedReadResults() {
        assertEquals(1,service.search(handle,ACTOR,null,null,9).page());
        repo.listing=new Listing(SUCCESS,List.of(USER),21,2);
        assertEquals(2,service.search(handle,ACTOR,null,null,9).page());
        repo.listing=new Listing(SUCCESS,List.of(USER),21,1);
        assertEquals(INTERNAL_ERROR,service.search(handle,ACTOR,null,null,1).status());
    }
    @Test void usrT16DetailValidatesTargetAndHistoryOwnership() {
        assertEquals(USER,service.getDetail(handle,ACTOR,9).user());
        assertEquals(INTERNAL_ERROR,service.getDetail(handle,ACTOR,10).status());
        repo.detail=Detail.failure(NOT_FOUND); assertEquals(NOT_FOUND,service.getDetail(handle,ACTOR,9).status());
    }
    @Test void supplementalPreviewFailureDoesNotClaimOrWrite() {
        String t=issue(); repo.previewFailure=true; assertEquals(INTERNAL_ERROR,create(t,INPUT,SUBMIT).status()); assertEquals(0,repo.writes.get());
        repo.previewFailure=false; assertEquals(CREATED,create(t,INPUT,SUBMIT).status());
    }
}
