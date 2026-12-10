package jp.jobridge.attendance.security;

import java.util.List;
import jp.jobridge.attendance.dto.AuthenticationResult.Status;
import jp.jobridge.attendance.service.AuthenticationService;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

public final class StaffAuthenticationProvider implements AuthenticationProvider {
    private final AuthenticationService service;

    public StaffAuthenticationProvider(AuthenticationService service) {
        this.service = service;
    }

    @Override
    public Authentication authenticate(Authentication authentication) {
        try {
            var result = service.authenticate(authentication.getPrincipal() instanceof String login ? login : null,
                    authentication.getCredentials() instanceof String password ? password : null);
            if (result.status() != Status.SUCCESS) throw new Failed(result.status());
            StaffPrincipal staff = result.principal();
            return UsernamePasswordAuthenticationToken.authenticated(staff, null,
                    List.of(new SimpleGrantedAuthority("ROLE_" + staff.role().name())));
        } finally {
            if (authentication instanceof UsernamePasswordAuthenticationToken token) token.eraseCredentials();
        }
    }

    @Override
    public boolean supports(Class<?> type) {
        return UsernamePasswordAuthenticationToken.class.equals(type);
    }

    public static final class Failed extends AuthenticationException {
        private final Status status;

        private Failed(Status status) {
            super(status.name());
            this.status = status;
        }

        public Status status() { return status; }
    }
}
