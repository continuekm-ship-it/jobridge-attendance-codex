package jp.jobridge.attendance.service;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Set;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.model.User;
import jp.jobridge.attendance.model.UserStatus;
import jp.jobridge.attendance.model.UserStatusHistory;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.service.UserChangePolicy.Confirmation;
import jp.jobridge.attendance.service.UserChangePolicy.Input;
import jp.jobridge.attendance.service.UserChangePolicy.Result;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** 既存USR-IDの単体・計画部分。保存・監査・WEB・実ITの合格を意味しない。 */
class UserChangePolicyTests {
    private static final LocalDate START = LocalDate.of(2026,12,1), TODAY = LocalDate.of(2026,12,15);
    private static final Instant CREATED = Instant.parse("2026-12-01T00:00:00Z"), NOW = Instant.parse("2026-12-15T01:00:00Z");
    private static final StaffPrincipal STAFF = new StaffPrincipal(2, StaffRole.STAFF, 1, false);
    private static final StaffPrincipal ADMIN = new StaffPrincipal(1, StaffRole.ADMIN, 1, false);
    private final UserChangePolicy policy = new UserChangePolicy();
    private static Input input(String name, UserStatus status) { return new Input(name, "　", START, null, status); }
    private static User row(UserStatus status) { return new User(101,"架空A",null,START,null,status,2,CREATED.toEpochMilli(),CREATED.toEpochMilli()); }
    private static UserStatusHistory history(UserStatus status) { return new UserStatusHistory(201,101,START,status,START,null,2,CREATED.toEpochMilli()); }
    private UserChangePolicy.Plan update(UserStatus before, UserStatus after, String name, Long qr, long version, boolean duplicate) {
        return policy.planUpdate(STAFF,row(before),history(before),qr,version,input(name,after),null,NOW,duplicate);
    }
    @Test void usrT04T05T36_createPlanNormalizesAndUsesOperationDate() {
        var p=policy.planCreate(STAFF,input("　架空A ",UserStatus.ACTIVE),NOW,false);
        assertEquals(Result.CREATE_PLAN,p.result()); assertEquals("架空A",p.normalized().name());
        assertNull(p.normalized().kana()); assertEquals(START,p.normalized().start()); assertNull(p.normalized().end());
        assertEquals(1,p.nextVersion()); assertEquals(TODAY,p.historyDate()); assertTrue(p.auditRequired());
        assertFalse(p.revokeQr()); assertTrue(p.confirmations().isEmpty());
        assertEquals(Result.CREATE_PLAN,policy.planCreate(ADMIN,input("架空A",UserStatus.ACTIVE),NOW,false).result());
    }
    @Test void usrT13T35_duplicateRequiresConfirmationInPlan() {
        var p=policy.planCreate(STAFF,input("架空A",UserStatus.ACTIVE),NOW,true);
        assertEquals(Set.of(Confirmation.DUPLICATE_NAME),p.confirmations());
        assertEquals(Result.CREATE_PLAN,p.result()); // 計画だけ。登録済みとは扱わない。
    }
    @Test void usrT14T40_nameChangeNoHistoryButAudit() {
        var p=update(UserStatus.ACTIVE,UserStatus.ACTIVE,"架空B",null,2,false);
        assertEquals(Result.UPDATE_PLAN,p.result()); assertEquals(3,p.nextVersion());
        assertNull(p.historyDate()); assertTrue(p.auditRequired()); assertFalse(p.revokeQr());
    }
    @Test void usrT15T42T88_versionCheckedBeforeNoChangeOrConfirmation() {
        var p=update(UserStatus.ACTIVE,UserStatus.ACTIVE,"架空A",null,1,false);
        assertEquals(Result.VERSION_CONFLICT,p.result()); assertFalse(p.auditRequired());
        assertEquals(Result.VERSION_CONFLICT,update(UserStatus.ACTIVE,UserStatus.ENDED,"架空B",null,1,true).result());
    }
    @Test void usrT16_missingUserDoesNotProducePlan() {
        assertEquals(Result.NOT_FOUND,policy.planUpdate(STAFF,null,null,null,2,input("架空A",UserStatus.ACTIVE),null,NOW,false).result());
    }
    @Test void usrT17_stateChangeRequiresConfirmationAndHistory() {
        var p=update(UserStatus.ACTIVE,UserStatus.SUSPENDED,"架空A",CREATED.toEpochMilli(),2,false);
        assertEquals(Result.UPDATE_PLAN,p.result()); assertEquals(TODAY,p.historyDate());
        assertEquals(Set.of(Confirmation.STATUS_CHANGE),p.confirmations()); assertFalse(p.revokeQr());
    }
    @Test void usrT39_pastAndFutureEffectiveDateRejected() {
        for (LocalDate d: new LocalDate[]{TODAY.minusDays(1),TODAY.plusDays(1)})
            assertEquals(Result.INVALID_INPUT,policy.planUpdate(STAFF,row(UserStatus.ACTIVE),history(UserStatus.ACTIVE),null,2,input("架空A",UserStatus.ENDED),d,NOW,false).result());
    }
    @Test void usrT41T74_unchangedPlanRetainsVersionAndRequiresAudit() {
        var p=update(UserStatus.ACTIVE,UserStatus.ACTIVE,"　架空A ",null,2,true);
        assertEquals(Result.UNCHANGED_PLAN,p.result()); assertEquals(2,p.nextVersion());
        assertNull(p.historyDate()); assertFalse(p.revokeQr()); assertTrue(p.auditRequired()); assertTrue(p.confirmations().isEmpty());
    }
    @Test void usrT49T50T71_terminalRevocationPlanAndNoReactivation() {
        for (UserStatus terminal: new UserStatus[]{UserStatus.GRADUATED,UserStatus.ENDED}) {
            var p=update(UserStatus.ACTIVE,terminal,"架空A",CREATED.toEpochMilli(),2,false);
            assertTrue(p.revokeQr()); assertEquals(TODAY,p.historyDate());
            assertFalse(update(UserStatus.ACTIVE,terminal,"架空A",null,2,false).revokeQr());
            var back=update(terminal,UserStatus.ACTIVE,"架空A",null,2,false);
            assertEquals(Result.UPDATE_PLAN,back.result()); assertFalse(back.revokeQr());
            assertEquals(Set.of(Confirmation.STATUS_CHANGE),back.confirmations());
        }
    }
    @Test void usrT56_periodChangePlansNewHistoryWithoutChangingOldValue() {
        var current=row(UserStatus.ACTIVE); var latest=history(UserStatus.ACTIVE);
        var p=policy.planUpdate(STAFF,current,latest,null,2,new Input("架空A",null,START,START.plusDays(1),UserStatus.ACTIVE),null,NOW,false);
        assertEquals(Result.UPDATE_PLAN,p.result()); assertEquals(TODAY,p.historyDate());
        assertFalse(p.revokeQr()); assertNull(current.enrollmentEndDate()); assertNull(latest.enrollmentEndDate());
    }
    @Test void usrT69T90T93_inconsistentCurrentHistoryOrQrStopsEvenOnNoChange() {
        assertEquals(Result.INCONSISTENT_STATE,policy.planUpdate(STAFF,row(UserStatus.ACTIVE),history(UserStatus.SUSPENDED),null,2,input("架空A",UserStatus.ACTIVE),null,NOW,false).result());
        assertEquals(Result.INCONSISTENT_STATE,policy.planUpdate(STAFF,row(UserStatus.ACTIVE),null,null,2,input("架空A",UserStatus.ACTIVE),null,NOW,false).result());
        assertEquals(Result.INCONSISTENT_STATE,update(UserStatus.ENDED,UserStatus.ENDED,"架空A",CREATED.toEpochMilli(),2,false).result());
    }
    @Test void usrT70_clockRegressionAndFutureHistoryOrQrRejected() {
        assertEquals(Result.CLOCK_REGRESSION,policy.planUpdate(STAFF,row(UserStatus.ACTIVE),history(UserStatus.ACTIVE),null,2,input("架空A",UserStatus.ENDED),null,CREATED.minusMillis(1),false).result());
        var future=new UserStatusHistory(202,101,TODAY.plusDays(1),UserStatus.ACTIVE,START,null,2,CREATED.toEpochMilli());
        assertEquals(Result.CLOCK_REGRESSION,policy.planUpdate(STAFF,row(UserStatus.ACTIVE),future,null,2,input("架空A",UserStatus.ENDED),null,NOW,false).result());
        assertEquals(Result.CLOCK_REGRESSION,update(UserStatus.ACTIVE,UserStatus.ENDED,"架空A",NOW.plusMillis(1).toEpochMilli(),2,false).result());
    }
    @Test void usrT86_jstMidnightDoesNotChangeInputStart() {
        var before=Instant.parse("2026-12-14T14:59:59.999Z"); var after=before.plusMillis(1);
        var in=input("架空A",UserStatus.ACTIVE);
        var p=policy.planCreate(STAFF,in,before,false); var q=policy.planCreate(STAFF,in,after,false);
        assertEquals(TODAY.minusDays(1),p.historyDate()); assertEquals(TODAY,q.historyDate());
        assertEquals(START,p.normalized().start()); assertEquals(START,q.normalized().start());
    }
    @Test void usrT83_onlyNameChangeUsesOtherUserDuplicateFlag() {
        assertTrue(update(UserStatus.ACTIVE,UserStatus.ACTIVE,"架空A",null,2,true).confirmations().isEmpty());
        assertEquals(Set.of(Confirmation.DUPLICATE_NAME),update(UserStatus.ACTIVE,UserStatus.ACTIVE,"架空B",null,2,true).confirmations());
    }
    @Test void usrT19T20T22T75_actorAndInputValidationAtPolicyBoundary() {
        assertEquals(Result.DENIED,policy.planCreate(null,input("架空A",UserStatus.ACTIVE),NOW,false).result());
        assertEquals(Result.DENIED,policy.planCreate(new StaffPrincipal(1,StaffRole.ADMIN,1,true),input("架空A",UserStatus.ACTIVE),NOW,false).result());
        assertEquals(Result.DENIED,policy.planCreate(new StaffPrincipal(1,StaffRole.STAFF,0,false),input("架空A",UserStatus.ACTIVE),NOW,false).result());
        assertEquals(Result.INVALID_INPUT,policy.planCreate(STAFF,input("　",UserStatus.ACTIVE),NOW,false).result());
        assertEquals(Result.INVALID_INPUT,policy.planCreate(STAFF,input("架空A",null),NOW,false).result());
    }
    @Test void supplementalVersionOverflowAndDiagnostics() {
        var current=new User(101,"架空A",null,START,null,UserStatus.ACTIVE,Long.MAX_VALUE,CREATED.toEpochMilli(),CREATED.toEpochMilli());
        assertEquals(Result.VERSION_OVERFLOW,policy.planUpdate(STAFF,current,history(UserStatus.ACTIVE),null,Long.MAX_VALUE,input("架空B",UserStatus.ACTIVE),null,NOW,false).result());
        assertFalse(current.toString().contains("架空A")); assertFalse(input("架空A",UserStatus.ACTIVE).toString().contains("架空A"));
    }
}
