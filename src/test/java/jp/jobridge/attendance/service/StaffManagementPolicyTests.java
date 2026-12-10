package jp.jobridge.attendance.service;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import jp.jobridge.attendance.model.*;
class StaffManagementPolicyTests {
private final StaffManagementPolicy p = new StaffManagementPolicy();
    private StaffAccount account(StaffRole role,boolean active) { return new StaffAccount(1,"fake","Synthetic","synthetic-hash",role,active,false,0,null,1,1,0,0); }
    @Test void ut29LastAdminDemotion() { assertEquals(StaffManagementPolicy.Result.LAST_ADMIN_PROTECTED,p.canChangeRole(account(StaffRole.ADMIN,true),StaffRole.STAFF,1)); }
    @Test void ut30LastAdminDeactivation() { assertEquals(StaffManagementPolicy.Result.LAST_ADMIN_PROTECTED,p.canDeactivate(account(StaffRole.ADMIN,true),1)); }
    @Test void ut31MultipleAdminsAndStateChanges() {
        assertEquals(StaffManagementPolicy.Result.ALLOWED,p.canChangeRole(account(StaffRole.ADMIN,true),StaffRole.STAFF,2));
        assertEquals(StaffManagementPolicy.Result.ALLOWED,p.canDeactivate(account(StaffRole.ADMIN,true),2));
        assertEquals(StaffManagementPolicy.Result.ALLOWED,p.canReactivate(account(StaffRole.STAFF,false)));
        assertEquals(StaffManagementPolicy.Result.NO_CHANGE,p.canReactivate(account(StaffRole.STAFF,true)));
        assertEquals(StaffManagementPolicy.Result.NO_CHANGE,p.canDeactivate(account(StaffRole.STAFF,false),1));
        assertEquals(StaffManagementPolicy.Result.NO_CHANGE,p.canChangeRole(account(StaffRole.ADMIN,true),StaffRole.ADMIN,1));
    }
    @Test void ut32VersionConflict() { assertEquals(StaffManagementPolicy.Result.ALLOWED,p.checkVersion(1,1)); assertEquals(StaffManagementPolicy.Result.VERSION_CONFLICT,p.checkVersion(1,2)); assertEquals(StaffManagementPolicy.Result.INVALID_STATE,p.checkVersion(0,1)); }
}
