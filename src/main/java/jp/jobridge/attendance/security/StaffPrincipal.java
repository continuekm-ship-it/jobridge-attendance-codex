package jp.jobridge.attendance.security;

import java.security.Principal;
import jp.jobridge.attendance.model.StaffRole;

public record StaffPrincipal(long staffId, StaffRole role, long authVersion,
        boolean mustChangePassword) implements Principal {
    @Override public String getName() { return Long.toString(staffId); }
}
