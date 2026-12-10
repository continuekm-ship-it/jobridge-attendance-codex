package jp.jobridge.attendance.model;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StaffRoleTests {
@Test void ut39ExactRoleConversion() {
        assertEquals(StaffRole.ADMIN,StaffRole.fromDatabaseValue("ADMIN"));
        assertEquals(StaffRole.STAFF,StaffRole.fromDatabaseValue("STAFF"));
        assertEquals("ROLE_ADMIN",StaffRole.ADMIN.authorityName());
        assertEquals("ROLE_STAFF",StaffRole.STAFF.authorityName());
        for(String s:new String[]{null,"","admin"," STAFF","STAFF ","UNKNOWN"}) assertThrows(IllegalArgumentException.class,()->StaffRole.fromDatabaseValue(s));
    }
}
