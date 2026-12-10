package jp.jobridge.attendance.security;

import java.util.function.Supplier;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;

public final class PermissionAuthorizationManager implements AuthorizationManager<RequestAuthorizationContext> {
    private final AuthorizationPolicy policy = new AuthorizationPolicy();
    private final Permission permission;

    public PermissionAuthorizationManager(Permission permission) {
        this.permission = permission;
    }

    @Override
    public AuthorizationDecision authorize(Supplier<? extends Authentication> supplier,
            RequestAuthorizationContext context) {
        Authentication auth = supplier.get();
        if (auth != null && auth.isAuthenticated() && auth.getPrincipal() instanceof StaffPrincipal staff) {
            return new AuthorizationDecision(policy.isAllowed(ActorType.STAFF, staff.role(),
                    staff.mustChangePassword(), permission));
        }
        boolean anonymous = auth == null
                || auth instanceof org.springframework.security.authentication.AnonymousAuthenticationToken;
        return new AuthorizationDecision(anonymous && policy.isAllowed(ActorType.ANONYMOUS,
                null, false, permission));
    }
}
