package jp.jobridge.attendance.service;

import java.util.Base64;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static jp.jobridge.attendance.service.QrRequestIdService.Purpose.*;
import static jp.jobridge.attendance.service.QrRequestIdService.Validation.*;

class QrRequestIdServiceTests {
    // 独立計算したテストベクトル。実運用鍵・要求ではない。
    static final String VECTOR = "AQAAAAcAAAAAAAAACwAAAAAAAAACAAAAAAABhqAAAQIDBAUGBwgJCgsMDQ4P3ycJMmM62GAgcCtGuyJXyeTCeXPEjOe8qLxXm961drU";
    static final long T = 100_000L;
    static byte[] fixture() { byte[] b=new byte[32]; for(int i=0;i<b.length;i++) b[i]=(byte)i; return b; }
    static QrRequestIdService.KeyMaterial key(boolean current) { return new QrRequestIdService.KeyMaterial(7,fixture(),current); }
    private final QrRequestIdService s=new QrRequestIdService();
    private QrRequestIdService.Validation verify(long now, QrRequestIdService.Purpose p) { return s.verify(VECTOR,11,2,now,p,key(true)); }
    static String flip(String value,int pos) { byte[] b=Base64.getUrlDecoder().decode(value); b[pos]^=1; return Base64.getUrlEncoder().withoutPadding().encodeToString(b); }
    @Test void preT01KnownSignatureAndLayout() { assertEquals(103,VECTOR.length()); assertEquals(77,Base64.getUrlDecoder().decode(VECTOR).length); assertEquals(VALID_FORMAT_SIGNATURE_AND_AGE,verify(T,NEW_REQUEST)); }
    @Test void qrT25GeneratedIdVerifies() { String id=s.issue(11,2,T,key(true)); assertTrue(s.validateFormat(id)); assertEquals(VALID_FORMAT_SIGNATURE_AND_AGE,s.verify(id,11,2,T,NEW_REQUEST,key(true))); }
    @Test void qrT26SignatureAndNonceTamper() { for(int i:new int[]{29,44,45,76}) assertEquals(INVALID,s.verify(flip(VECTOR,i),11,2,T,NEW_REQUEST,key(true))); }
    @Test void unknownVersionRejects() { assertEquals(INVALID,s.verify(flip(VECTOR,0),11,2,T,NEW_REQUEST,key(true))); }
    @Test void canonicalEncodingRejectsAlias() { String alias=VECTOR.substring(0,102)+"V"; assertArrayEquals(Base64.getUrlDecoder().decode(VECTOR),Base64.getUrlDecoder().decode(alias)); assertFalse(s.validateFormat(alias)); assertEquals(INVALID,s.verify(alias,11,2,T,NEW_REQUEST,key(true))); }
    @Test void invalidFormsReject() { for(String v:new String[]{null,"",VECTOR+"=",VECTOR.substring(1),VECTOR.substring(0,102)+"+"}) assertEquals(INVALID,s.verify(v,11,2,T,NEW_REQUEST,key(true))); }
    @Test void qrT27DifferentTerminal() { assertEquals(INVALID,s.verify(VECTOR,12,2,T,NEW_REQUEST,key(true))); }
    @Test void preT02SameMillisecondNewGeneration() { assertEquals(INVALID,s.verify(VECTOR,11,3,T,NEW_REQUEST,key(true))); }
    @Test void qrT28FutureIssue() { assertEquals(FUTURE,verify(T-1,NEW_REQUEST)); assertEquals(FUTURE,verify(T-1,FINAL_RESULT_LOOKUP)); }
    @Test void qrT29NewExpiryBoundary() { assertEquals(VALID_FORMAT_SIGNATURE_AND_AGE,verify(T+29_999,NEW_REQUEST)); assertEquals(EXPIRED,verify(T+30_000,NEW_REQUEST)); }
    @Test void qrT30LookupExpiryBoundary() { assertEquals(VALID_FORMAT_SIGNATURE_AND_AGE,verify(T+86_339_999,FINAL_RESULT_LOOKUP)); assertEquals(EXPIRED,verify(T+86_340_000,FINAL_RESULT_LOOKUP)); }
    @Test void preT03OldKeyLookupOnly() { assertEquals(OLD_KEY_NEW_REQUEST,s.verify(VECTOR,11,2,T,NEW_REQUEST,key(false))); assertEquals(VALID_FORMAT_SIGNATURE_AND_AGE,s.verify(VECTOR,11,2,T,FINAL_RESULT_LOOKUP,key(false))); assertEquals(EXPIRED,s.verify(VECTOR,11,2,T+86_340_000,FINAL_RESULT_LOOKUP,key(false))); assertThrows(IllegalArgumentException.class,()->s.issue(11,2,T,key(false))); }
    @Test void missingOrUnknownKeyRejects() { assertEquals(KEY_UNAVAILABLE,s.verify(VECTOR,11,2,T,NEW_REQUEST,null)); assertEquals(KEY_UNAVAILABLE,s.verify(VECTOR,11,2,T,NEW_REQUEST,new QrRequestIdService.KeyMaterial(8,fixture(),true))); }
    @Test void wrongKeyBytesReject() { byte[] b=fixture(); b[0]=99; assertEquals(INVALID,s.verify(VECTOR,11,2,T,NEW_REQUEST,new QrRequestIdService.KeyMaterial(7,b,true))); }
    @Test void invalidContextRejects() { assertEquals(INVALID,s.verify(VECTOR,0,2,T,NEW_REQUEST,key(true))); assertEquals(INVALID,s.verify(VECTOR,11,0,T,NEW_REQUEST,key(true))); assertEquals(INVALID,s.verify(VECTOR,11,2,-1,NEW_REQUEST,key(true))); assertEquals(INVALID,s.verify(VECTOR,11,2,T,null,key(true))); }
    @Test void extremeAgeDoesNotOverflow() { assertEquals(EXPIRED,verify(Long.MAX_VALUE,FINAL_RESULT_LOOKUP)); var id=s.issue(11,Long.MAX_VALUE,Long.MAX_VALUE,key(true)); assertEquals(VALID_FORMAT_SIGNATURE_AND_AGE,s.verify(id,11,Long.MAX_VALUE,Long.MAX_VALUE,NEW_REQUEST,key(true))); }
    @Test void refusesInvalidIssueAndShortKey() { assertThrows(IllegalArgumentException.class,()->s.issue(0,2,T,key(true))); assertThrows(IllegalArgumentException.class,()->s.issue(11,0,T,key(true))); assertThrows(IllegalArgumentException.class,()->s.issue(11,2,-1,key(true))); assertThrows(IllegalArgumentException.class,()->s.issue(11,2,T,null)); assertThrows(IllegalArgumentException.class,()->new QrRequestIdService.KeyMaterial(0,fixture(),true)); assertThrows(IllegalArgumentException.class,()->new QrRequestIdService.KeyMaterial(7,new byte[31],true)); }
    @Test void unsigned32KeyIdBoundary() { var k=new QrRequestIdService.KeyMaterial(0xFFFF_FFFFL,fixture(),true); var id=s.issue(11,2,T,k); assertEquals(VALID_FORMAT_SIGNATURE_AND_AGE,s.verify(id,11,2,T,NEW_REQUEST,k)); assertThrows(IllegalArgumentException.class,()->new QrRequestIdService.KeyMaterial(0x1_0000_0000L,fixture(),true)); assertThrows(IllegalArgumentException.class,()->new QrRequestIdService.KeyMaterial(-1,fixture(),true)); assertThrows(IllegalArgumentException.class,()->new QrRequestIdService.KeyMaterial(7,new byte[33],true)); }
    @Test void keyDefensiveCopyAndRedaction() { byte[] b=fixture(); var k=new QrRequestIdService.KeyMaterial(7,b,true); b[0]=99; assertEquals(VALID_FORMAT_SIGNATURE_AND_AGE,s.verify(VECTOR,11,2,T,NEW_REQUEST,k)); assertEquals("QrKeyMaterial[REDACTED]",k.toString()); }
}
