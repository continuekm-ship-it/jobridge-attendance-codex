package jp.jobridge.attendance.service.operations;

import static org.junit.jupiter.api.Assertions.*;
import static jp.jobridge.attendance.repository.operations.OperationsReadRepository.*;
import java.time.*;
import java.util.*;
import jp.jobridge.attendance.dto.StaffSummary;
import jp.jobridge.attendance.model.*;
import jp.jobridge.attendance.repository.StaffRepository;
import jp.jobridge.attendance.repository.operations.*;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.service.SessionService;
import jp.jobridge.attendance.service.operations.OperationAuditPolicy.*;
import jp.jobridge.attendance.service.operations.OperationsService.Status;
import org.junit.jupiter.api.Test;

class OperationsServiceTests {
    static final Instant NOW=Instant.parse("2026-12-16T01:00:00Z");
    static final LocalDate DAY=LocalDate.of(2026,12,16);
    static final String KEY="NOTIFICATION_SOUND";
    static final class Staff implements StaffRepository {
        StaffRole role=StaffRole.ADMIN; boolean active=true,forced=false;long version=1;
        StaffPrincipal actor(){return new StaffPrincipal(1,role,version,forced);}
        public Optional<StaffAccount> findById(long id){
            return id!=1?Optional.empty():Optional.of(new StaffAccount(1,"fictional","Fixture","fixture-hash",
                    role,active,forced,0,null,version,version,0,0));
        }
        public Optional<StaffAccount> findByLoginId(String id){return Optional.empty();}
        public List<StaffSummary> findAllSummaries(){return List.of();}
    }
    static final class Fake implements OperationsReadRepository,SettingsRepository {
        int reads,writes;Runnable afterRead=()->{};boolean fail;
        Read<Setting> setting=new Read<>(State.READY,new Setting(true,4,NOW));
        Read<AuditPage> audit=new Read<>(State.READY,new AuditPage(List.of(auditRow(2,NOW)),false));
        Read<BackupPage> backup=new Read<>(State.READY,new BackupPage(List.of(backupRow()),false,null,null,null,null,false));
        Outcome outcome=Outcome.COMMITTED;
        public Read<Setting> settings(StaffPrincipal a,Instant t){return get(setting);}
        public Read<AuditPage> audit(StaffPrincipal a,AuditQuery q,Instant t){return get(audit);}
        public Read<BackupPage> backups(StaffPrincipal a,Instant t){return get(backup);}
        private <T> Read<T> get(Read<T> value){reads++;if(fail)throw new IllegalStateException("synthetic secret");afterRead.run();return value;}
        public Outcome change(Update u){writes++;return outcome;}
    }
    static AuditRow auditRow(long id,Instant at){return new AuditRow(id,at,new Actor(Subject.SYSTEM,null),AuditKind.BACKUP,Result.FAILURE,null);}
    static BackupRow backupRow(){return new BackupRow(1,Mode.AUTO,null,NOW.minusSeconds(100),NOW.minusSeconds(90),HistoryResult.SUCCESS,false,false);}
    static AuditQuery query(){return new AuditQuery(DAY,DAY,null,null);}
    final Staff staff=new Staff();final Fake fake=new Fake();final Clock clock=Clock.fixed(NOW,ZoneOffset.UTC);
    final SessionService sessions=new SessionService(staff,clock);
    final OperationsService service=new OperationsService(fake,fake,sessions,clock);
    private SessionService.Handle handle(){return sessions.open(staff.actor());}

    @Test void imp08T01SettingsReadOnlyTypedCurrentValue(){
        var r=service.getSettings(handle(),staff.actor());
        assertEquals(Status.READY,r.status());assertTrue(r.data().soundEnabled());assertEquals(4L,r.data().version());
        assertTrue(r.data().changeAvailable());assertEquals(1,fake.reads);assertEquals(0,fake.writes);
    }
    @Test void imp08T03StaffCannotReadOrChangeOrViewAudit(){
        staff.role=StaffRole.STAFF;var h=handle();var a=staff.actor();
        assertEquals(Status.DENIED,service.getSettings(h,a).status());
        assertEquals(Status.DENIED,service.changeSetting(h,a,KEY,"false",4));
        assertEquals(Status.DENIED,service.audit(h,a,query()).status());
        assertEquals(0,fake.reads);assertEquals(0,fake.writes);
    }
    @Test void imp08T08WithoutRepositoryNoFabricatedData(){
        var svc=new OperationsService(null,null,sessions,clock);var h=handle();var a=staff.actor();
        assertEquals(Status.UNAVAILABLE,svc.getSettings(h,a).status());
        assertNull(svc.getSettings(h,a).data());
        assertEquals(Status.UNAVAILABLE,svc.audit(h,a,query()).status());
        assertEquals(Status.UNAVAILABLE,svc.backups(h,a).status());
        assertEquals(Status.UNAVAILABLE,svc.changeSetting(h,a,KEY,"false",4));
    }
    @Test void imp08T02UpdateOnlyAfterTrustedSnapshotAndMatchingVersion(){
        assertEquals(Status.READY,service.changeSetting(handle(),staff.actor(),KEY,"false",4));
        assertEquals(1,fake.reads);assertEquals(1,fake.writes);
    }
    @Test void imp08T04InvalidAndFixedInputNeverReachesAdapter(){
        var h=handle();var a=staff.actor();
        for(String key:List.of("SESSION_TIMEOUT","DB_URL","BACKUP_PATH",KEY.toLowerCase(Locale.ROOT)))
            assertEquals(Status.INVALID,service.changeSetting(h,a,key,"false",4));
        assertEquals(Status.INVALID,service.changeSetting(h,a,KEY,"TRUE",4));
        assertEquals(0,fake.reads);assertEquals(0,fake.writes);
    }
    @Test void imp08T06SnapshotVersionConflictNoWrite(){
        assertEquals(Status.CONFLICT,service.changeSetting(handle(),staff.actor(),KEY,"false",3));
        assertEquals(1,fake.reads);assertEquals(0,fake.writes);
    }
    @Test void imp08T07UnknownWriteNoRetry(){
        fake.outcome=SettingsRepository.Outcome.UNKNOWN;
        assertEquals(Status.UNKNOWN,service.changeSetting(handle(),staff.actor(),KEY,"false",4));
        assertEquals(1,fake.reads);assertEquals(1,fake.writes);
    }
    @Test void missingTrustedTimeOrWriteAdapterMakesReadOnly(){
        fake.setting=new Read<>(State.READY,new Setting(false,4,null));
        assertFalse(service.getSettings(handle(),staff.actor()).data().changeAvailable());
        assertEquals(Status.UNAVAILABLE,service.changeSetting(handle(),staff.actor(),KEY,"false",4));
        var readOnly=new OperationsService(fake,null,sessions,clock);
        assertFalse(readOnly.getSettings(handle(),staff.actor()).data().changeAvailable());
        assertEquals(Status.UNAVAILABLE,readOnly.changeSetting(handle(),staff.actor(),KEY,"false",4));
        assertEquals(0,fake.writes);
    }
    @Test void revokedDuringReadNoModelOrWrite(){
        fake.afterRead=()->staff.version++;
        var h=handle();var a=staff.actor();
        assertEquals(Status.DENIED,service.getSettings(h,a).status());
        assertEquals(0,fake.writes);
    }
    @Test void imp08T12LogSearchRejectsRowsOutsideFilterAndFutureQuery(){
        var h=handle();var a=staff.actor();
        assertEquals(Status.INVALID,service.audit(h,a,new AuditQuery(DAY,DAY.plusDays(1),null,null)).status());
        assertEquals(0,fake.reads);
        assertEquals(Status.UNAVAILABLE,service.audit(h,a,new AuditQuery(DAY,DAY,AuditKind.SETTINGS,null)).status());
        assertEquals(Status.READY,service.audit(h,a,new AuditQuery(DAY,DAY,AuditKind.BACKUP,Result.FAILURE)).status());
    }
    @Test void invalidAuditOrderingOrDuplicateNeverReturned(){
        fake.audit=new Read<>(State.READY,new AuditPage(List.of(auditRow(1,NOW),auditRow(2,NOW)),false));
        assertEquals(Status.UNAVAILABLE,service.audit(handle(),staff.actor(),query()).status());
        fake.audit=new Read<>(State.READY,new AuditPage(List.of(auditRow(2,NOW),auditRow(2,NOW)),false));
        assertNull(service.audit(handle(),staff.actor(),query()).data());
    }
    @Test void imp08T15AdapterFailureNeverEmptySuccessOrExceptionText(){
        fake.fail=true;
        var r=service.audit(handle(),staff.actor(),query());assertEquals(Status.UNAVAILABLE,r.status());assertNull(r.data());
        assertFalse(r.toString().contains("synthetic secret"));
    }
    @Test void imp08T18ManualUnavailableEvenWithReadAndSettingsWriter(){
        staff.role=StaffRole.STAFF;var h=handle();var a=staff.actor();
        assertEquals(Status.READY,service.backups(h,a).status());
        assertEquals(Status.UNAVAILABLE,service.manualBackup(h,a));
        assertEquals(1,fake.reads);assertEquals(0,fake.writes);
    }
    @Test void imp08T37SuccessHistoryDoesNotMeanStorageOrRestore(){
        var v=service.backups(handle(),staff.actor()).data();
        assertEquals(HistoryResult.SUCCESS,v.rows().get(0).result());
        assertFalse(v.rows().get(0).storageVerified());assertFalse(v.rows().get(0).restoreVerified());
        assertFalse(v.normalCandidate());assertEquals(RecoverySafetyPolicy.Assessment.UNKNOWN,v.currentRecoveryAge());
    }
    @Test void impossibleHistoryAndUntrustedStateRejected(){
        fake.backup=new Read<>(State.READY,new BackupPage(List.of(new BackupRow(1,Mode.AUTO,null,NOW.minusSeconds(1),NOW,
                HistoryResult.SUCCESS,false,true)),false,null,null,null,null,false));
        assertEquals(Status.UNAVAILABLE,service.backups(handle(),staff.actor()).status());
        fake.backup=new Read<>(State.READY,new BackupPage(List.of(backupRow()),false,null,NOW,NOW,NOW,true));
        var v=service.backups(handle(),staff.actor()).data();
        assertEquals(RecoverySafetyPolicy.Assessment.UNKNOWN,v.currentRecoveryAge());
        assertEquals(RecoverySafetyPolicy.Assessment.UNKNOWN,v.rto());
    }
    @Test void imp08T75T76TrustedMetricsRemainCandidate(){
        var external=new RecoverySafetyPolicy.StartupEvidence(RecoverySafetyPolicy.State.NORMAL,true,true,true,true,true,true,true,true);
        fake.backup=new Read<>(State.READY,new BackupPage(List.of(backupRow()),false,external,NOW.minus(Duration.ofHours(25)),
                NOW.minus(Duration.ofHours(5)),NOW,true));
        var v=service.backups(handle(),staff.actor()).data();
        assertTrue(v.normalCandidate());assertEquals(RecoverySafetyPolicy.Assessment.EXCEEDED,v.currentRecoveryAge());
        assertEquals(RecoverySafetyPolicy.Assessment.EXCEEDED,v.rto());
    }
}
