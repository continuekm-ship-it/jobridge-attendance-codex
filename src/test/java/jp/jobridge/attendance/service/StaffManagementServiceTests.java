package jp.jobridge.attendance.service;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import jp.jobridge.attendance.dto.StaffManagementResult.Listing;
import jp.jobridge.attendance.dto.StaffManagementResult.Status;
import jp.jobridge.attendance.dto.StaffSummary;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.repository.StaffManagementRepository;
import jp.jobridge.attendance.repository.StaffManagementRepository.Action;
import jp.jobridge.attendance.repository.StaffManagementRepository.Command;
import jp.jobridge.attendance.repository.StaffManagementRepository.ReactivationPreparation;
import jp.jobridge.attendance.security.AuthenticationAdmissionControl;
import jp.jobridge.attendance.security.PasswordHashService;
import jp.jobridge.attendance.security.StaffPrincipal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class StaffManagementServiceTests {
    private static final String PW="synthetic-new-password", HASH="synthetic-hash", OLD_HASH="synthetic-old-hash";
    private static final Clock CLOCK=Clock.fixed(Instant.EPOCH,ZoneOffset.UTC);
    private static final StaffPrincipal ADMIN=new StaffPrincipal(1,StaffRole.ADMIN,1,false), STAFF=new StaffPrincipal(2,StaffRole.STAFF,1,false), FORCED=new StaffPrincipal(1,StaffRole.ADMIN,1,true);
    private final StaffManagementRepository repo=mock(StaffManagementRepository.class);
    private final PasswordHashService hashes=mock(PasswordHashService.class);
    private StaffManagementService service;
    @BeforeEach void setup() {
        service=new StaffManagementService(repo,hashes,new AuthenticationAdmissionControl(),CLOCK);
        when(hashes.encode(PW)).thenReturn(HASH); when(hashes.isSupportedHash(HASH)).thenReturn(true);
        when(repo.change(eq(ADMIN),any(Command.class),eq(Instant.EPOCH),nullable(String.class))).thenReturn(Status.SUCCESS);
    }
    @Test void anonymousAndStaffDeniedBeforeRepository() {
        assertEquals(Status.DENIED,service.list(null).status());
        assertEquals(Status.DENIED,service.create(STAFF,"a","A",StaffRole.STAFF,PW,PW,null));
        assertEquals(Status.DENIED,service.rename(STAFF,2,1,"A",null)); verifyNoInteractions(repo,hashes);
    }
    @Test void forcedChangeAdminDenied() {
        assertEquals(Status.DENIED,service.list(FORCED).status()); assertEquals(Status.DENIED,service.reset(FORCED,2,1,PW,PW,null)); verifyNoInteractions(repo,hashes);
    }
    @Test void absentRepositoryFailsClosed() {
        var absent=new StaffManagementService(null,hashes,new AuthenticationAdmissionControl(),CLOCK);
        assertFalse(absent.available()); assertEquals(Status.UNAVAILABLE,absent.list(ADMIN).status());
        assertEquals(Status.UNAVAILABLE,absent.create(ADMIN,"a","A",StaffRole.STAFF,PW,PW,null)); verifyNoInteractions(hashes);
    }
    @Test void listKeepsInactiveAndNoCredentialProjection() {
        var row=new StaffSummary(2,"a","A",StaffRole.STAFF,false,1);
        when(repo.list(ADMIN,Instant.EPOCH)).thenReturn(new Listing(Status.SUCCESS,List.of(row)));
        assertEquals(List.of(row),service.list(ADMIN).staff());
        assertThrows(IllegalArgumentException.class,()->new Listing(Status.DENIED,List.of(row)));
    }
    @Test void invalidLoginNotNormalized() {
        assertEquals(Status.INVALID_INPUT,service.create(ADMIN," A ","A",StaffRole.STAFF,PW,PW,null)); verifyNoInteractions(repo,hashes);
    }
    @Test void invalidNameAndRoleRejected() {
        assertEquals(Status.INVALID_INPUT,service.create(ADMIN,"a"," ",StaffRole.STAFF,PW,PW,null));
        assertEquals(Status.INVALID_INPUT,service.create(ADMIN,"a","A",null,PW,PW,null));
        assertEquals(Status.INVALID_INPUT,service.rename(ADMIN,2,1,"x".repeat(101),null)); verifyNoInteractions(repo,hashes);
    }
    @Test void passwordAndConfirmationValidatedBeforeHash() {
        assertEquals(Status.INVALID_INPUT,service.create(ADMIN,"a","A",StaffRole.STAFF,"short","short",null));
        assertEquals(Status.INVALID_INPUT,service.reset(ADMIN,2,1,PW,PW+"x",null));
        assertEquals(Status.INVALID_INPUT,service.reactivate(ADMIN,2,1,null,null,null)); verifyNoInteractions(repo,hashes);
    }
    @Test void creationHashesBeforeRepositoryAndRedactsCommand() {
        assertEquals(Status.SUCCESS,service.create(ADMIN,"a","A",StaffRole.ADMIN,PW,PW,"192.0.2.1"));
        var cmd=new Command(Action.CREATE,0,0,"a","A",StaffRole.ADMIN,HASH);
        var order=inOrder(hashes,repo); order.verify(hashes).encode(PW); order.verify(hashes).isSupportedHash(HASH);
        order.verify(repo).change(ADMIN,cmd,Instant.EPOCH,"192.0.2.1"); assertFalse(cmd.toString().contains(HASH));
    }
    @Test void selfNameAllowedWithoutHash() {
        assertEquals(Status.SUCCESS,service.rename(ADMIN,1,2,"new",null));
        verify(repo).change(ADMIN,new Command(Action.RENAME,1,2,null,"new",null,null),Instant.EPOCH,null); verifyNoInteractions(hashes);
    }
    @Test void selfDemotionAndDeactivationRejected() {
        assertEquals(Status.DENIED,service.changeRole(ADMIN,1,2,StaffRole.STAFF,null));
        assertEquals(Status.DENIED,service.deactivate(ADMIN,1,2,null)); verifyNoInteractions(repo,hashes);
    }
    @Test void selfResetRejected() { assertEquals(Status.DENIED,service.reset(ADMIN,1,2,PW,PW,null)); verifyNoInteractions(repo,hashes); }
    @Test void invalidVersionAndIdRejected() { assertEquals(Status.INVALID_INPUT,service.rename(ADMIN,2,0,"A",null)); assertEquals(Status.INVALID_INPUT,service.deactivate(ADMIN,0,1,null)); verifyNoInteractions(repo); }
    @Test void resetPassesOnlyHashAndTargetVersion() {
        assertEquals(Status.SUCCESS,service.reset(ADMIN,2,4,PW,PW,null));
        verify(repo).change(ADMIN,new Command(Action.RESET_PASSWORD,2,4,null,null,null,HASH),Instant.EPOCH,null);
    }
    @Test void reactivationRequiresDifferentCredentialAndRechecksVersion() {
        when(repo.prepareReactivation(ADMIN,2,4,Instant.EPOCH)).thenReturn(new ReactivationPreparation(Status.SUCCESS,OLD_HASH));
        when(hashes.isSupportedHash(OLD_HASH)).thenReturn(true); when(hashes.matches(PW,OLD_HASH)).thenReturn(true);
        assertEquals(Status.INVALID_INPUT,service.reactivate(ADMIN,2,4,PW,PW,null)); verify(hashes,never()).encode(anyString()); verify(repo,never()).change(any(),any(),any(),any());
        when(hashes.matches(PW,OLD_HASH)).thenReturn(false);
        assertEquals(Status.SUCCESS,service.reactivate(ADMIN,2,4,PW,PW,null));
        verify(repo).change(ADMIN,new Command(Action.REACTIVATE,2,4,null,null,null,HASH),Instant.EPOCH,null);
    }
    @Test void reactivationPreflightConflictOrMalformedHashNeverWrites() {
        when(repo.prepareReactivation(ADMIN,2,4,Instant.EPOCH)).thenReturn(new ReactivationPreparation(Status.CONFLICT,null),new ReactivationPreparation(Status.SUCCESS,OLD_HASH));
        assertEquals(Status.CONFLICT,service.reactivate(ADMIN,2,4,PW,PW,null));
        assertEquals(Status.INTERNAL_ERROR,service.reactivate(ADMIN,2,4,PW,PW,null));
        verify(repo,never()).change(any(),any(),any(),any()); verify(hashes,never()).encode(anyString());
    }
    @Test void writeExceptionIsUnknownAndNeverRetried() {
        when(repo.change(eq(ADMIN),any(Command.class),eq(Instant.EPOCH),isNull())).thenThrow(new IllegalStateException("secret"));
        assertEquals(Status.COMMIT_UNKNOWN,service.deactivate(ADMIN,2,4,null)); verify(repo,times(1)).change(eq(ADMIN),any(),eq(Instant.EPOCH),isNull());
    }
    @Test void hashFailureIsPrewriteAndNeverWrites() {
        when(hashes.encode(PW)).thenThrow(new IllegalStateException("secret"));
        assertEquals(Status.INTERNAL_ERROR,service.reset(ADMIN,2,4,PW,PW,null)); verifyNoInteractions(repo);
    }
    @Test void typedOutcomesPreservedWithoutRetry() {
        when(repo.change(eq(ADMIN),any(Command.class),eq(Instant.EPOCH),isNull())).thenReturn(Status.ROLLED_BACK,Status.COMMITTED_UNSAFE,Status.NOT_STARTED);
        assertEquals(Status.ROLLED_BACK,service.rename(ADMIN,2,4,"A",null));
        assertEquals(Status.COMMITTED_UNSAFE,service.rename(ADMIN,2,4,"A",null));
        assertEquals(Status.NOT_STARTED,service.rename(ADMIN,2,4,"A",null));
        verify(repo,times(3)).change(eq(ADMIN),any(),eq(Instant.EPOCH),isNull());
    }
}
