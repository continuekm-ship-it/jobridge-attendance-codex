package jp.jobridge.attendance.security;

import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PasswordHashServiceTests {
    static final String PASSWORD = "synthetic passphrase";
    private static final PasswordHashService HASHES = new PasswordHashService();
    private static final String HASH = HASHES.encode(PASSWORD);

    @Test void h01UsesFixedFormat() {
        assertTrue(HASH.startsWith("$argon2id$v=19$m=19456,t=2,p=1$"));
        assertTrue(HASHES.isSupportedHash(HASH));
    }
    @Test void h02MatchesCorrectPassword() { assertTrue(HASHES.matches(PASSWORD, HASH)); }
    @Test void h03RejectsWrongPassword() { assertFalse(HASHES.matches("different", HASH)); }
    @Test void h04UsesDifferentSalts() { assertNotEquals(HASH, HASHES.encode(PASSWORD)); }

    @Test void h05PreservesUnicodeAndWhitespace() {
        String exact = " 日本語😀 e\u0301 " + PASSWORD;
        String hash = HASHES.encode(exact);
        assertTrue(HASHES.matches(exact, hash));
        assertFalse(HASHES.matches(exact.strip(), hash));
        assertFalse(HASHES.matches(java.text.Normalizer.normalize(exact, java.text.Normalizer.Form.NFC), hash));
    }

    @Test void h06RequiresCanonicalUnpaddedComponents() {
        String[] fields = HASH.split("\\$");
        assertEquals(16, Base64.getDecoder().decode(fields[4]).length);
        assertEquals(32, Base64.getDecoder().decode(fields[5]).length);
        assertFalse(HASHES.isSupportedHash(HASH + "="));
        String prefix = "$argon2id$v=19$m=19456,t=2,p=1$";
        assertFalse(HASHES.isSupportedHash(prefix + "A".repeat(21) + "B$" + "A".repeat(43)));
    }

    @Test void h07RejectsBadHashesBeforeCallingEncoder() {
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        var hashes = new PasswordHashService(encoder);
        assertFalse(hashes.matches(PASSWORD, HASH.replace("19456", "99999")));
        assertFalse(hashes.matches(PASSWORD, "x".repeat(513)));
        assertFalse(hashes.matches("\uD800", HASH));
        verifyNoInteractions(encoder);
    }

    @Test void h08SanitizesCryptoFailure() {
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        when(encoder.matches(PASSWORD, HASH)).thenThrow(new IllegalStateException(PASSWORD));
        var failure = assertThrows(PasswordHashService.HashFailure.class,
                () -> new PasswordHashService(encoder).matches(PASSWORD, HASH));
        assertEquals("PASSWORD_HASH_FAILURE", failure.getMessage());
        assertNull(failure.getCause());
    }
}
