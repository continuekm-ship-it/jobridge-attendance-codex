package jp.jobridge.attendance.model;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import java.lang.reflect.Modifier;
import java.time.Instant;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import jp.jobridge.attendance.dto.StaffSummary;
import jp.jobridge.attendance.security.LoginAttemptPolicy;
import jp.jobridge.attendance.security.SessionPolicy;
import jp.jobridge.attendance.service.StaffManagementPolicy;
class StaffAccountTests {
private StaffAccount account(long id,long auth,long version,int failures) { return new StaffAccount(id,"fake","Synthetic","synthetic-hash-marker",StaffRole.STAFF,true,false,failures,null,auth,version,0,0); }
    @Test void ut34SecretExcludedFromDiagnosticsAndDto() {
        var a=account(1,1,1,0);
        assertFalse(a.toString().contains("synthetic-hash-marker"));
        assertFalse(a.toString().contains("fake"));
        var dto=new StaffSummary(a.id(),a.loginId(),a.name(),a.role(),a.active(),a.version());
        assertFalse(dto.toString().contains("synthetic-hash-marker"));
        assertEquals(Set.of("id","loginId","name","role","active","version"),Arrays.stream(StaffSummary.class.getRecordComponents()).map(c->c.getName()).collect(Collectors.toSet()));
        assertTrue(Modifier.isFinal(StaffAccount.class.getModifiers()));
        assertTrue(Arrays.stream(StaffAccount.class.getDeclaredFields()).allMatch(f->Modifier.isPrivate(f.getModifiers())&&Modifier.isFinal(f.getModifiers())));
    }
    @Test void ut38InvalidInternalState() {
        assertThrows(IllegalArgumentException.class,()->account(0,1,1,0));
        assertThrows(IllegalArgumentException.class,()->account(1,0,1,0));
        assertThrows(IllegalArgumentException.class,()->account(1,1,0,0));
        assertThrows(IllegalArgumentException.class,()->account(1,1,1,-1));
        assertThrows(IllegalArgumentException.class,()->account(1,1,1,5));
        assertThrows(IllegalArgumentException.class,()->account(1,1,1,6));
        for (int count=0; count<5; count++) {
            final int failures=count;
            assertThrows(IllegalArgumentException.class,()->new StaffAccount(1,"fake","Synthetic","synthetic-hash-marker",StaffRole.STAFF,true,false,failures,1000L,1,1,0,0));
            assertEquals(failures,account(1,1,1,failures).failedLoginCount());
        }
        assertEquals(5,new StaffAccount(1,"fake","Synthetic","synthetic-hash-marker",StaffRole.STAFF,true,false,5,1000L,1,1,0,0).failedLoginCount());
        for (String name : new String[]{"\u00A0","\u202F","\u2007"," \u00A0\u202F"}) {
            assertThrows(IllegalArgumentException.class,()->new StaffAccount(1,"fake",name,"synthetic-hash-marker",StaffRole.STAFF,true,false,0,null,1,1,0,0));
            assertThrows(IllegalArgumentException.class,()->new StaffSummary(1,"fake",name,StaffRole.STAFF,true,1));
        }
        assertEquals("A\u00A0B",new StaffAccount(1,"fake","A\u00A0B","synthetic-hash-marker",StaffRole.STAFF,true,false,0,null,1,1,0,0).name());
        assertEquals("A\u00A0B",new StaffSummary(1,"fake","A\u00A0B",StaffRole.STAFF,true,1).name());
        assertThrows(IllegalArgumentException.class,()->new LoginAttemptState(-1,null));
        assertThrows(IllegalArgumentException.class,()->new LoginAttemptState(6,null));
        assertThrows(IllegalArgumentException.class,()->new LoginAttemptState(5,null));
        assertThrows(IllegalArgumentException.class,()->new LoginAttemptState(4,Instant.EPOCH));
        assertThrows(IllegalArgumentException.class,()->new SessionState(0,StaffRole.STAFF,1,Instant.EPOCH,Instant.EPOCH,false));
        assertThrows(IllegalArgumentException.class,()->new SessionState(1,null,1,Instant.EPOCH,Instant.EPOCH,false));
        var lp=new LoginAttemptPolicy();
        assertThrows(IllegalArgumentException.class,()->lp.isLocked(null,Instant.EPOCH));
        assertThrows(IllegalArgumentException.class,()->lp.onFailure(new LoginAttemptState(0,null),null));
        var sp=new SessionPolicy();
        assertEquals(SessionPolicy.Result.INVALID_STATE,sp.evaluate(null,Instant.EPOCH));
        assertEquals(SessionPolicy.Result.INVALID_STATE,sp.evaluateAccount(null,account(1,1,1,0)));
        var mp=new StaffManagementPolicy();
        assertEquals(StaffManagementPolicy.Result.INVALID_STATE,mp.canDeactivate(null,1));
        assertEquals(StaffManagementPolicy.Result.INVALID_STATE,mp.canDeactivate(account(1,1,1,0),-1));
    }
}
