package jp.jobridge.attendance.security;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import java.util.EnumSet;
import java.util.Set;
import jp.jobridge.attendance.model.StaffRole;
class AuthorizationPolicyTests {
private final AuthorizationPolicy p = new AuthorizationPolicy();
    private static final Set<Permission> COMMON = EnumSet.of(Permission.LOGOUT,Permission.CHANGE_OWN_PASSWORD,Permission.SESSION_STATUS,Permission.SESSION_CONTINUE,Permission.VIEW_ATTENDANCE,Permission.REGISTER_ATTENDANCE,Permission.EDIT_ATTENDANCE,Permission.DELETE_ATTENDANCE,Permission.MANAGE_USERS,Permission.MANAGE_USER_QR,Permission.MANAGE_SCHEDULES,Permission.VIEW_REPORTS,Permission.EXPORT_EXCEL,Permission.VIEW_ATTENDANCE_HISTORY,Permission.VIEW_BACKUPS,Permission.MANUAL_BACKUP,Permission.UPDATE_MANAGED_EXCEL);
    private static final Set<Permission> ADMIN = EnumSet.of(Permission.RESTORE_ATTENDANCE,Permission.LIST_STAFF,Permission.CREATE_STAFF,Permission.EDIT_STAFF,Permission.DEACTIVATE_STAFF,Permission.REACTIVATE_STAFF,Permission.RESET_STAFF_PASSWORD,Permission.MANAGE_SETTINGS,Permission.MANAGE_TERMINALS,Permission.VIEW_OPERATION_LOGS);
    @Test void ut27AllPermissionCombinations() {
        assertEquals(29,Permission.values().length);
        for(var permission:Permission.values()) {
            assertEquals(COMMON.contains(permission)||ADMIN.contains(permission),p.isAllowed(ActorType.STAFF,StaffRole.ADMIN,false,permission),permission.name());
            assertEquals(COMMON.contains(permission),p.isAllowed(ActorType.STAFF,StaffRole.STAFF,false,permission),permission.name());
            assertEquals(permission==Permission.QR_PUNCH,p.isAllowed(ActorType.TERMINAL,null,false,permission),permission.name());
            assertEquals(permission==Permission.LOGIN,p.isAllowed(ActorType.ANONYMOUS,null,false,permission),permission.name());
        }
    }
    @Test void ut28ForcedChange() {
        var allowed=EnumSet.of(Permission.LOGOUT,Permission.CHANGE_OWN_PASSWORD,Permission.SESSION_STATUS,Permission.SESSION_CONTINUE);
        for(var role:StaffRole.values()) for(var permission:Permission.values()) assertEquals(allowed.contains(permission),p.isAllowed(ActorType.STAFF,role,true,permission));
    }
    @Test void ut33InvalidActorCombinations() {
        for(var permission:Permission.values()) {
            assertFalse(p.isAllowed(null,StaffRole.ADMIN,false,permission));
            assertFalse(p.isAllowed(ActorType.STAFF,null,false,permission));
            for(var actor:new ActorType[]{ActorType.TERMINAL,ActorType.ANONYMOUS}) {
                assertFalse(p.isAllowed(actor,null,true,permission));
                for(var role:StaffRole.values()) assertFalse(p.isAllowed(actor,role,false,permission));
            }
        }
        for(var actor:ActorType.values()) assertFalse(p.isAllowed(actor,StaffRole.ADMIN,false,null));
    }
}
