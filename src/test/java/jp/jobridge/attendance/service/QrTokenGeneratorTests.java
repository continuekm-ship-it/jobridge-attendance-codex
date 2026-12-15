package jp.jobridge.attendance.service;

import java.util.Base64;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class QrTokenGeneratorTests {
    static final String ZERO = "A".repeat(43); // 架空の固定入力、実資格ではない
    private final QrTokenGenerator g = new QrTokenGenerator();
    @Test void qrT01GeneratedShape() { var token=g.generate(); assertEquals(43,token.length()); assertEquals(32,Base64.getUrlDecoder().decode(token).length); assertTrue(g.validateFormat(token)); }
    @Test void qrT02KnownHash() { assertEquals("0f007385b6f9d4b7eeb2748605afe1a984a0a3bfa3f014d09e2a784ce9e5cd1a",g.hash(ZERO)); }
    @Test void rejectsNonCanonicalPaddingBits() { assertFalse(g.validateFormat("A".repeat(42)+"B")); }
    @Test void rejectsInvalidLengthCharactersAndNull() { for(String s:new String[]{null,"",ZERO+"=",ZERO+"\n","+"+ZERO.substring(1),"A".repeat(42),"全"+ZERO.substring(1)}) assertFalse(g.validateFormat(s)); }
    @Test void hashRefusesInvalidInput() { assertThrows(IllegalArgumentException.class,()->g.hash(null)); assertThrows(IllegalArgumentException.class,()->g.hash(ZERO+"=")); }
    @Test void differentCanonicalValuesHashDifferently() { assertNotEquals(g.hash(ZERO),g.hash("B"+ZERO.substring(1))); }
}
