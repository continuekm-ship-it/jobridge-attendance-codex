package jp.jobridge.attendance.security;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PasswordPolicyTests {
    @Test void i01RejectsIsolatedHighSurrogate() {
        assertEquals(PasswordPolicy.Result.INVALID_FORMAT, p.validateLoginInput("\uD800x"));
    }

    @Test void i02RejectsIsolatedLowSurrogate() {
        assertEquals(PasswordPolicy.Result.INVALID_FORMAT, p.validateLoginInput("x\uDC00"));
    }

    @Test void i03AcceptsValidPair() {
        assertEquals(PasswordPolicy.Result.VALID, p.validateLoginInput("\uD83D\uDE00"));
    }

    @Test void i04ValidatesConfirmationBeforeComparison() {
        assertEquals(PasswordPolicy.Result.INVALID_FORMAT, p.validateConfirmation("a".repeat(15), "\uD800"));
        assertEquals(PasswordPolicy.Result.TOO_LONG, p.validateConfirmation("a".repeat(15), "a".repeat(129)));
    }

    @Test void i05CountsSupplementaryCodePointsAtBoundaries() {
        String emoji = "\uD83D\uDE00";
        assertEquals(PasswordPolicy.Result.TOO_SHORT, p.validateNewPassword(emoji.repeat(14)));
        assertEquals(PasswordPolicy.Result.VALID, p.validateNewPassword(emoji.repeat(15)));
        assertEquals(PasswordPolicy.Result.VALID, p.validateNewPassword(emoji.repeat(128)));
        assertEquals(PasswordPolicy.Result.TOO_LONG, p.validateNewPassword(emoji.repeat(129)));
    }
private final PasswordPolicy p = new PasswordPolicy();
    @Test void ut01BelowMinimum() { assertEquals(PasswordPolicy.Result.TOO_SHORT, p.validateNewPassword("a".repeat(14))); }
    @Test void ut02Minimum() { assertEquals(PasswordPolicy.Result.VALID, p.validateNewPassword("a".repeat(15))); }
    @Test void ut03Maximum() { assertEquals(PasswordPolicy.Result.VALID, p.validateNewPassword("a".repeat(128))); }
    @Test void ut04AboveMaximum() {
        assertEquals(PasswordPolicy.Result.TOO_LONG, p.validateNewPassword("a".repeat(129)));
        assertEquals(PasswordPolicy.Result.TOO_LONG, p.validateLoginInput("a".repeat(129)));
    }
    @Test void ut05RequiredAndLoginMinimum() {
        for (String s : new String[]{null,""}) {
            assertEquals(PasswordPolicy.Result.REQUIRED, p.validateNewPassword(s));
            assertEquals(PasswordPolicy.Result.REQUIRED, p.validateLoginInput(s));
        }
        assertEquals(PasswordPolicy.Result.VALID, p.validateLoginInput("a"));
    }
    @Test void ut06UnicodeAndSpaces() {
        String emoji = "\uD83D\uDE00";
        assertEquals(PasswordPolicy.Result.VALID, p.validateNewPassword(emoji.repeat(128)));
        assertEquals(PasswordPolicy.Result.TOO_SHORT, p.validateNewPassword(emoji.repeat(14)));
        assertEquals(PasswordPolicy.Result.VALID, p.validateNewPassword("\u3042".repeat(14)+" "));
        assertEquals(PasswordPolicy.Result.VALID, p.validateNewPassword(" ".repeat(15)));
    }
    @Test void ut07ExactConfirmation() {
        String s = "a".repeat(15);
        assertEquals(PasswordPolicy.Result.VALID, p.validateConfirmation(s,s));
        assertEquals(PasswordPolicy.Result.CONFIRMATION_MISMATCH, p.validateConfirmation(s,s+" "));
        assertEquals(PasswordPolicy.Result.REQUIRED, p.validateConfirmation(s,null));
        assertEquals(PasswordPolicy.Result.REQUIRED, p.validateConfirmation(s,""));
        assertEquals(PasswordPolicy.Result.CONFIRMATION_MISMATCH, p.validateConfirmation(s+"\u00e9",s+"e\u0301"));
    }
}
