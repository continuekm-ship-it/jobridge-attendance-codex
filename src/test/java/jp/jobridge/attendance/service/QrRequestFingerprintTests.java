package jp.jobridge.attendance.service;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static jp.jobridge.attendance.service.QrRequestIdServiceTests.VECTOR;
import static jp.jobridge.attendance.service.QrTokenGeneratorTests.ZERO;

class QrRequestFingerprintTests {
    private final QrRequestFingerprint f=new QrRequestFingerprint();
    @Test void knownFingerprint() { assertEquals("2cacc22b656261475676e5d4fa8bb397a1db0222f3d5145c85d7f67c65b7eebb",f.compute(11,VECTOR,ZERO)); }
    @Test void sameContentStable() { assertEquals(f.compute(11,VECTOR,ZERO),f.compute(11,VECTOR,ZERO)); }
    @Test void terminalChangesFingerprint() { assertNotEquals(f.compute(11,VECTOR,ZERO),f.compute(12,VECTOR,ZERO)); }
    @Test void requestChangesFingerprint() { assertNotEquals(f.compute(11,VECTOR,ZERO),f.compute(11,QrRequestIdServiceTests.flip(VECTOR,45),ZERO)); }
    @Test void tokenChangesFingerprint() { assertNotEquals(f.compute(11,VECTOR,ZERO),f.compute(11,VECTOR,"B"+ZERO.substring(1))); }
    @Test void invalidAndNonCanonicalValuesRejected() { assertThrows(IllegalArgumentException.class,()->f.compute(0,VECTOR,ZERO)); assertThrows(IllegalArgumentException.class,()->f.compute(11,null,ZERO)); assertThrows(IllegalArgumentException.class,()->f.compute(11,VECTOR,null)); assertThrows(IllegalArgumentException.class,()->f.compute(11,VECTOR+"=",ZERO)); assertThrows(IllegalArgumentException.class,()->f.compute(11,VECTOR,"A".repeat(42)+"B")); }
}
