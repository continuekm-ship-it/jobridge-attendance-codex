package jp.jobridge.attendance.service;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StaffInputPolicyTests {
private final StaffInputPolicy p = new StaffInputPolicy();
    @Test void ut09LoginIdBoundaries() {
        for (String s : new String[]{"a","a".repeat(64),"a0._-"}) assertEquals(StaffInputPolicy.Result.VALID,p.validateLoginId(s));
    }
    @Test void ut10LoginIdLength() {
        assertEquals(StaffInputPolicy.Result.REQUIRED,p.validateLoginId(null));
        assertEquals(StaffInputPolicy.Result.REQUIRED,p.validateLoginId(""));
        assertEquals(StaffInputPolicy.Result.TOO_LONG,p.validateLoginId("a".repeat(65)));
    }
    @Test void ut11LoginIdFormat() {
        for (String s : new String[]{"A"," a","a ","a b","\u3042","a/","a\n"}) assertEquals(StaffInputPolicy.Result.INVALID_FORMAT,p.validateLoginId(s));
    }
    @Test void ut12NameBoundaries() {
        for (String s : new String[]{"a","\u3042".repeat(100),"\uD83D\uDE00".repeat(100)}) assertEquals(StaffInputPolicy.Result.VALID,p.validateName(s));
    }
    @Test void ut13InvalidName() {
        for (String s : new String[]{null,""," ","\t\n","\u3000","\u00A0","\u202F","\u2007"," \u00A0\u202F"}) assertEquals(StaffInputPolicy.Result.REQUIRED,p.validateName(s));
        assertEquals(StaffInputPolicy.Result.TOO_LONG,p.validateName("a".repeat(101)));
        assertEquals(StaffInputPolicy.Result.VALID,p.validateName("A\u00A0B"));
    }
}
