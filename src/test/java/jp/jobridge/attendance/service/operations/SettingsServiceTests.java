package jp.jobridge.attendance.service.operations;

import static org.junit.jupiter.api.Assertions.*;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.repository.operations.SettingsRepository;
import jp.jobridge.attendance.repository.operations.SettingsRepository.Outcome;
import jp.jobridge.attendance.security.StaffPrincipal;
import org.junit.jupiter.api.Test;

class SettingsServiceTests {
    private static final StaffPrincipal ADMIN = new StaffPrincipal(7,StaffRole.ADMIN,2,false);
    private static final Instant NOW = Instant.parse("2026-12-16T00:00:00Z");
    private static final String KEY = "NOTIFICATION_SOUND";
    @Test void imp08T05OnlyExactBooleanAndKeyAccepted() {
        for (String key : new String[]{null,"notification_sound","QR_COOLDOWN","BACKUP_PATH","PASSWORD"})
            assertEquals(SettingsPolicy.Input.REJECTED,SettingsPolicy.validate(key,"true",1));
        for (String value : new String[]{null,"TRUE","1"," true","false\n",""})
            assertEquals(SettingsPolicy.Input.REJECTED,SettingsPolicy.validate(KEY,value,1));
        assertEquals(SettingsPolicy.Input.VALID,SettingsPolicy.validate(KEY,"true",1));
        assertEquals(SettingsPolicy.Input.VALID,SettingsPolicy.validate(KEY,"false",1));
    }
    @Test void imp08T05VersionBoundsAndTimeFailClosed() {
        AtomicInteger calls=new AtomicInteger();
        var service=new SettingsService(u->{calls.incrementAndGet();return Outcome.COMMITTED;});
        for(long v:new long[]{-1,0,Long.MAX_VALUE})
            assertEquals(SettingsService.Result.INVALID,service.change(ADMIN,KEY,"true",v,NOW));
        assertEquals(SettingsService.Result.INVALID,service.change(ADMIN,KEY,"true",1,null));
        assertEquals(SettingsService.Result.INVALID,service.change(ADMIN,KEY,"true",1,Instant.EPOCH.minusMillis(1)));
        assertEquals(0,calls.get());
    }
    @Test void imp08T03ServiceAuthorizationOnlyAdminNotForcedPassword() {
        var service=new SettingsService(u->{fail("denied must not call repository");return null;});
        for(var actor:new StaffPrincipal[]{null,new StaffPrincipal(8,StaffRole.STAFF,1,false),
                new StaffPrincipal(8,StaffRole.ADMIN,1,true),new StaffPrincipal(0,StaffRole.ADMIN,1,false),
                new StaffPrincipal(8,StaffRole.ADMIN,0,false)})
            assertEquals(SettingsService.Result.DENIED,service.change(actor,KEY,"true",1,NOW));
    }
    @Test void imp08T04FixedAndSecretKeysNeverReachRepository() {
        var service=new SettingsService(u->{fail("forbidden key");return null;});
        for(String key:new String[]{"QR_COOLDOWN","SESSION_TIMEOUT","BACKUP_RETENTION","DB_URL","KEY"})
            assertEquals(SettingsService.Result.INVALID,service.change(ADMIN,key,"true",1,NOW));
    }
    @Test void imp08T02ConfirmedContractForwardsOnlyTypedInput() {
        AtomicInteger calls=new AtomicInteger();
        SettingsRepository repo=u->{calls.incrementAndGet();assertEquals(SettingsPolicy.Key.NOTIFICATION_SOUND,u.key());
            assertFalse(u.enabled());assertEquals(4L,u.expectedVersion());assertEquals(ADMIN,u.actor());
            assertEquals(NOW,u.requestedAt());assertEquals("SettingsUpdate[REDACTED]",u.toString());return Outcome.COMMITTED;};
        assertEquals(SettingsService.Result.CONFIRMED,new SettingsService(repo).change(ADMIN,KEY,"false",4,NOW));
        assertEquals(1,calls.get());
    }
    @Test void imp08T06ConflictIsNotRetried() {
        AtomicInteger calls=new AtomicInteger();
        assertEquals(SettingsService.Result.CONFLICT,new SettingsService(u->{calls.incrementAndGet();return Outcome.CONFLICT;})
                .change(ADMIN,KEY,"true",1,NOW));
        assertEquals(1,calls.get());
    }
    @Test void imp08T07RollbackDoesNotBecomeSuccess() {
        assertEquals(SettingsService.Result.ROLLED_BACK,new SettingsService(u->Outcome.ROLLED_BACK)
                .change(ADMIN,KEY,"true",1,NOW));
    }
    @Test void imp08T07UnknownOrExceptionNotRetriedAndNoSuccess() {
        AtomicInteger calls=new AtomicInteger();
        var service=new SettingsService(u->{calls.incrementAndGet();throw new IllegalStateException("synthetic sensitive text");});
        assertEquals(SettingsService.Result.UNKNOWN,service.change(ADMIN,KEY,"true",1,NOW));
        assertEquals(1,calls.get());
        assertEquals(SettingsService.Result.UNKNOWN,new SettingsService(u->null).change(ADMIN,KEY,"true",1,NOW));
        assertEquals(SettingsService.Result.UNKNOWN,new SettingsService(u->Outcome.UNKNOWN).change(ADMIN,KEY,"true",1,NOW));
    }
    @Test void unavailableOrNotStartedIsNotSuccess() {
        assertEquals(SettingsService.Result.UNAVAILABLE,new SettingsService(null).change(ADMIN,KEY,"true",1,NOW));
        assertEquals(SettingsService.Result.UNAVAILABLE,new SettingsService(u->Outcome.NOT_STARTED).change(ADMIN,KEY,"true",1,NOW));
        assertEquals(SettingsService.Result.DENIED,new SettingsService(u->Outcome.DENIED).change(ADMIN,KEY,"true",1,NOW));
    }
}
