package jp.jobridge.attendance.service;

import java.time.LocalDate;

import org.junit.jupiter.api.Test;

import static jp.jobridge.attendance.service.UserInputPolicy.Result.*;
import static org.junit.jupiter.api.Assertions.*;

class UserInputPolicyTests {
    private final UserInputPolicy policy = new UserInputPolicy();
    private static final LocalDate START = LocalDate.of(2026, 12, 10);

    @Test
    void usrT06RejectsMissingName() {
        assertEquals(REQUIRED, policy.validateName(null));
        assertEquals(REQUIRED, policy.validateName(""));
        assertThrows(IllegalArgumentException.class, () -> policy.normalizeName(null));
        assertThrows(IllegalArgumentException.class, () -> policy.normalizeName(""));
    }

    @Test
    void usrT07Accepts100CodePoints() {
        String name = "あ".repeat(100);
        assertEquals(VALID, policy.validateName(name));
        assertEquals(name, policy.normalizeName(" \u3000" + name + "\u3000 "));
    }

    @Test
    void usrT08Rejects101WithoutTruncation() {
        String name = "あ".repeat(101);
        assertEquals(TOO_LONG, policy.validateName(name));
        assertThrows(IllegalArgumentException.class, () -> policy.normalizeName(name));
    }

    @Test
    void usrT09AllowsNullEndDate() {
        assertEquals(VALID, policy.validatePeriod(START, null));
        // D07: 開始日は必須。未来日を日付の現在値で拒否しない。
        assertEquals(REQUIRED, policy.validatePeriod(null, null));
        assertEquals(VALID, policy.validatePeriod(START.plusDays(1), null));
    }

    @Test
    void usrT10AllowsSameStartAndEndDate() {
        assertEquals(VALID, policy.validatePeriod(START, START));
    }

    @Test
    void usrT11RejectsEndBeforeStart() {
        assertEquals(INVALID_PERIOD, policy.validatePeriod(START, START.minusDays(1)));
    }

    @Test
    void usrT31RejectsOnlyApprovedSpaces() {
        for (String input : new String[]{" ", "\u3000", " \u3000  "}) {
            assertEquals(REQUIRED, policy.validateName(input));
            assertThrows(IllegalArgumentException.class, () -> policy.normalizeName(input));
        }
        // 未決空白を正常値として扱わない暫定境界（正式仕様の追加ではない）。
        assertEquals(UNDECIDED_WHITESPACE, policy.validateName("\u00A0"));
        assertThrows(IllegalArgumentException.class, () -> policy.normalizeName("\u00A0"));
        // D05補助確認: 内部空白・異体字を保持。
        assertEquals("\uD842\uDFB7田 \u3000花子", policy.normalizeName(" \u3000\uD842\uDFB7田 \u3000花子\u3000 "));
    }

    @Test
    void usrT32NormalizesBlankKanaToNull() {
        for (String input : new String[]{null, "", " ", "\u3000", " \u3000 "}) {
            assertEquals(VALID, policy.validateKana(input));
            assertNull(policy.normalizeKana(input));
        }
        assertEquals(UNDECIDED_WHITESPACE, policy.validateKana("\u2003"));
        assertThrows(IllegalArgumentException.class, () -> policy.normalizeKana("\u2003"));
        // D05補助確認: 任意入力の長さと内部空白。
        assertEquals("ヤマダ \u3000ハナコ", policy.normalizeKana(" \u3000ヤマダ \u3000ハナコ "));
        assertEquals(VALID, policy.validateKana("ア".repeat(100)));
        assertEquals(TOO_LONG, policy.validateKana("ア".repeat(101)));
    }

    @Test
    void usrT59RejectsUnpairedSurrogates() {
        for (String input : new String[]{"\uD800", "\uDC00", "A\uD800B", "\uDC00A", "\uD800\uD800"}) {
            assertEquals(INVALID_FORMAT, policy.validateName(input));
            assertEquals(INVALID_FORMAT, policy.validateKana(input));
            assertEquals(INVALID_FORMAT, policy.validateSearch(input));
            assertThrows(IllegalArgumentException.class, () -> policy.normalizeName(input));
            assertThrows(IllegalArgumentException.class, () -> policy.normalizeKana(input));
        }
        // D05補助確認: 改行・制御文字は正規化前に拒否。
        for (String input : new String[]{"\nA", "A\r", "A\tB", "A" + (char) 0, "A\u0085", "A\u2028", "A\u2029"}) {
            assertEquals(INVALID_FORMAT, policy.validateName(input));
            assertEquals(INVALID_FORMAT, policy.validateKana(input));
        }
    }

    @Test
    void usrT60CountsSupplementaryCharactersAsOne() {
        String character = "\uD842\uDFB7"; // U+20BB7
        String name = character.repeat(100);
        assertEquals(200, name.length());
        assertEquals(100, name.codePointCount(0, name.length()));
        assertEquals(VALID, policy.validateName(name));
        assertEquals(name, policy.normalizeName(name));
        assertEquals(TOO_LONG, policy.validateName(character.repeat(101)));
        assertEquals(VALID, policy.validateKana(name));
        assertEquals(TOO_LONG, policy.validateKana(character.repeat(101)));
    }

    @Test
    void usrT80ChecksSearchLengthBoundary() {
        assertEquals(VALID, policy.validateSearch("あ".repeat(100)));
        assertEquals(TOO_LONG, policy.validateSearch("あ".repeat(101)));
        assertEquals(VALID, policy.validateSearch(" \u3000" + "あ".repeat(100) + " "));
        assertEquals(VALID, policy.validateSearch("\uD842\uDFB7".repeat(100)));
        assertEquals(TOO_LONG, policy.validateSearch("\uD842\uDFB7".repeat(101)));
        assertEquals(VALID, policy.validateSearch(null));
        assertEquals(VALID, policy.validateSearch(""));
        assertEquals(VALID, policy.validateSearch(" \u3000 "));
        assertEquals(UNDECIDED_WHITESPACE, policy.validateSearch("\u00A0"));
        assertEquals(INVALID_FORMAT, policy.validateSearch("A\nB"));
        // LIKEの記号を入力値として受理する。SQLの安全性はここでは証明しない。
        assertEquals(VALID, policy.validateSearch("!%_"));
    }
}
