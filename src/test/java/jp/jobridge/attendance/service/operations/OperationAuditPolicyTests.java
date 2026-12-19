package jp.jobridge.attendance.service.operations;

import static org.junit.jupiter.api.Assertions.*;
import static jp.jobridge.attendance.service.operations.OperationAuditPolicy.*;
import java.time.*;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.security.StaffPrincipal;
import org.junit.jupiter.api.Test;

class OperationAuditPolicyTests {
    private static final Instant NOW=Instant.parse("2026-12-15T15:00:00Z");
    @Test void imp08T09StaffActorRequiresRealId() {
        assertEquals(7L,new Actor(Subject.STAFF,7L).id().longValue());
        assertThrows(IllegalArgumentException.class,()->new Actor(Subject.STAFF,null));
        assertThrows(IllegalArgumentException.class,()->new Actor(Subject.STAFF,0L));
    }
    @Test void imp08T10TerminalHasOwnSubject() {
        var event=new Event(new Actor(Subject.TERMINAL,4L),Operation.QR_STOP,Result.FAILURE,Reason.SAFETY_STOP,NOW);
        assertEquals(Subject.TERMINAL,event.actor().subject());
        assertThrows(IllegalArgumentException.class,()->new Actor(Subject.TERMINAL,null));
    }
    @Test void imp08T11SystemActorNeverInventsStaff() {
        var event=new Event(new Actor(Subject.SYSTEM,null),Operation.BACKUP_AUTO,Result.FAILURE,Reason.UNAVAILABLE,NOW);
        assertNull(event.actor().id());
        assertThrows(IllegalArgumentException.class,()->new Actor(Subject.SYSTEM,99L));
        assertThrows(IllegalArgumentException.class,()->new Event(new Actor(Subject.STAFF,1L),
                Operation.BACKUP_AUTO,Result.SUCCESS,Reason.NONE,NOW));
    }
    @Test void imp08T14TypedEventAndRedactedDiagnostics() {
        var event=new Event(new Actor(Subject.STAFF,713L),Operation.SETTINGS_CHANGE,Result.SUCCESS,Reason.NONE,NOW);
        assertEquals("OperationAuditEvent[REDACTED]",event.toString());
        assertEquals("AuditActor[REDACTED]",event.actor().toString());
        assertThrows(IllegalArgumentException.class,()->new Event(event.actor(),event.operation(),Result.SUCCESS,Reason.CONFLICT,NOW));
        assertThrows(IllegalArgumentException.class,()->new Event(event.actor(),event.operation(),Result.FAILURE,Reason.NONE,NOW));
    }
    @Test void imp08T13OnlyAdminMayView() {
        assertTrue(canView(new StaffPrincipal(1,StaffRole.ADMIN,1,false)));
        assertFalse(canView(new StaffPrincipal(1,StaffRole.STAFF,1,false)));
        assertFalse(canView(new StaffPrincipal(1,StaffRole.ADMIN,1,true)));
        assertFalse(canView(null));
    }
    @Test void imp08T12SearchUsesJstDateOperationAndResult() {
        var e=new Event(new Actor(Subject.SYSTEM,null),Operation.BACKUP_AUTO,Result.FAILURE,Reason.UNAVAILABLE,NOW);
        LocalDate d=LocalDate.of(2026,12,16);
        assertTrue(new Search(d,d,Operation.BACKUP_AUTO,Result.FAILURE).includes(e));
        assertFalse(new Search(d.minusDays(1),d.minusDays(1),null,null).includes(e));
        assertFalse(new Search(d,d,Operation.BACKUP_MANUAL,null).includes(e));
        assertFalse(new Search(d,d,null,Result.SUCCESS).includes(e));
        assertThrows(IllegalArgumentException.class,()->new Search(d,d.minusDays(1),null,null));
    }
    @Test void imp08T15UnconfirmedPersistenceNeverReportedAsRecorded() {
        assertTrue(recorded(Confirmation.CONFIRMED));
        assertFalse(recorded(Confirmation.UNKNOWN));
        assertFalse(recorded(Confirmation.NOT_RECORDED));
        assertFalse(recorded(null));
    }
    @Test void imp08T16AgeBoundariesDoNotAuthorizeQrRemoval() {
        Instant day90=NOW.plus(Duration.ofDays(90)), year=NOW.atZone(ZoneId.of("Asia/Tokyo")).plusYears(1).toInstant();
        assertFalse(minimumAgeElapsed(LogCategory.SYSTEM,NOW,day90.minusMillis(1)));
        assertTrue(minimumAgeElapsed(LogCategory.SYSTEM,NOW,day90));
        assertFalse(minimumAgeElapsed(LogCategory.OPERATION_AUTHENTICATION,NOW,year.minusMillis(1)));
        assertTrue(minimumAgeElapsed(LogCategory.OPERATION_AUTHENTICATION,NOW,year));
        assertFalse(minimumAgeElapsed(LogCategory.QR_RESULT,NOW,year));
        assertFalse(minimumAgeElapsed(LogCategory.SYSTEM,NOW,NOW.minusMillis(1)));
    }
}
