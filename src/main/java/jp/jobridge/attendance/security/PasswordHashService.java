package jp.jobridge.attendance.security;

import java.util.Base64;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

public final class PasswordHashService {
    private static final String PREFIX = "$argon2id$v=19$m=19456,t=2,p=1$";
    private final PasswordPolicy policy = new PasswordPolicy();
    private final PasswordEncoder encoder;

    public PasswordHashService() {
        this(new Argon2PasswordEncoder(16, 32, 1, 19456, 2));
    }

    PasswordHashService(PasswordEncoder encoder) {
        this.encoder = encoder;
    }

    public String encode(String password) {
        if (policy.validateNewPassword(password) != PasswordPolicy.Result.VALID) {
            throw new IllegalArgumentException("INVALID_PASSWORD");
        }
        try {
            String hash = encoder.encode(password);
            if (isSupportedHash(hash)) return hash;
        } catch (RuntimeException failure) {
            throw new HashFailure();
        }
        throw new HashFailure();
    }

    public boolean matches(String password, String hash) {
        if (policy.validateLoginInput(password) != PasswordPolicy.Result.VALID
                || !isSupportedHash(hash)) return false;
        try {
            return encoder.matches(password, hash);
        } catch (RuntimeException failure) {
            throw new HashFailure();
        }
    }

    public boolean isSupportedHash(String hash) {
        if (hash == null || hash.length() != PREFIX.length() + 66
                || !hash.startsWith(PREFIX)) return false;
        int separator = PREFIX.length() + 22;
        return hash.charAt(separator) == '$'
                && canonical(hash.substring(PREFIX.length(), separator), 16)
                && canonical(hash.substring(separator + 1), 32);
    }

    private boolean canonical(String value, int size) {
        try {
            byte[] bytes = Base64.getDecoder().decode(value);
            return bytes.length == size
                    && Base64.getEncoder().withoutPadding().encodeToString(bytes).equals(value);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    public static final class HashFailure extends RuntimeException {
        private HashFailure() { super("PASSWORD_HASH_FAILURE"); }
    }
}
