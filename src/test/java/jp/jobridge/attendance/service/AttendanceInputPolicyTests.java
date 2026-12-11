package jp.jobridge.attendance.service;

import java.time.*;
import org.junit.jupiter.api.Test;
import jp.jobridge.attendance.model.AttendanceType;
import static jp.jobridge.attendance.model.AttendanceType.*;
import static jp.jobridge.attendance.model.RegistrationMethod.*;
import static jp.jobridge.attendance.service.AttendanceInputPolicy.*;
import static jp.jobridge.attendance.service.AttendanceInputPolicy.Result.*;
import static org.junit.jupiter.api.Assertions.*;

class AttendanceInputPolicyTests {
    private final AttendanceInputPolicy policy=new AttendanceInputPolicy();
    private static final LocalDate DAY=LocalDate.of(2026,12,10);
    private static final ZoneId JST=ZoneId.of("Asia/Tokyo");
    private static final long NOW=e(DAY,"16:00:00");
    private static long e(LocalDate d,String t){return d.atTime(LocalTime.parse(t)).atZone(JST).toEpochSecond();}
    private static Actual a(String t){return t==null?new Actual(null,null):new Actual(e(DAY,t),MANUAL);}
    private static ActualPair pair(String s,String e){return new ActualPair(a(s),a(e));}
    private static ActualPair qr(){return new ActualPair(new Actual(e(DAY,"09:00:37"),QR),new Actual(e(DAY,"15:00:42"),QR));}
    private static TimeEdit keep(){return new TimeEdit(EditMode.KEEP,null);}
    private Result validate(LocalDate d,AttendanceType type,ActualPair actual){return policy.validate(d,type,actual,null,null,null,NOW,false);}
    private void rejects(LocalDate d,AttendanceType type,ActualPair actual){assertThrows(IllegalArgumentException.class,()->validate(d,type,actual));}
    @Test void atdT06RequiredStart(){rejects(DAY,ONSITE,pair(null,null));rejects(DAY,REMOTE,pair(null,null));assertEquals(VALID,validate(DAY,REMOTE,pair("09:00",null)));}
    @Test void atdT07EndOnly(){rejects(DAY,ONSITE,pair(null,"15:00"));rejects(DAY,REMOTE,pair(null,"15:00"));assertThrows(IllegalArgumentException.class,()->new Actual(null,MANUAL));assertThrows(IllegalArgumentException.class,()->new Actual(e(DAY,"09:00"),null));}
    @Test void atdT08AbsentActual(){rejects(DAY,ABSENT,pair("09:00",null));rejects(DAY,ABSENT,pair(null,"15:00"));assertEquals(VALID,validate(DAY,ABSENT,pair(null,null)));}
    @Test void atdT09RemoteMethod(){rejects(DAY,REMOTE,qr());rejects(DAY,REMOTE,new ActualPair(a("09:00"),qr().end()));rejects(DAY,REMOTE,new ActualPair(qr().start(),a(null)));assertEquals(VALID,validate(DAY,REMOTE,pair("09:00","15:00")));}
    @Test void atdT11FutureActual(){rejects(DAY,ONSITE,pair("16:00:01",null));rejects(DAY,ONSITE,pair("09:00","16:00:01"));assertEquals(VALID,validate(DAY,ONSITE,pair("16:00:00",null)));}
    @Test void atdT12FutureDate(){rejects(DAY.plusDays(1),ABSENT,pair(null,null));assertEquals(VALID,validate(DAY.minusDays(1),ABSENT,pair(null,null)));assertEquals(VALID,validate(DAY,ABSENT,pair(null,null)));}
    @Test void atdT13CrossDay(){var p=new ActualPair(new Actual(e(DAY.minusDays(1),"23:50"),MANUAL),new Actual(e(DAY,"00:10"),MANUAL));rejects(DAY.minusDays(1),ONSITE,p);rejects(DAY,ONSITE,p);}
    @Test void atdT14Reversed(){rejects(DAY,ONSITE,pair("15:00","09:00"));assertEquals(VALID,validate(DAY,ONSITE,pair("09:00","15:00")));}
    @Test void atdT16SameTimeConfirmation(){var p=pair("10:00","10:00");assertEquals(WARNING_SAME_TIME,validate(DAY,ONSITE,p));assertEquals(VALID,policy.validate(DAY,ONSITE,p,null,null,null,NOW,true));var m=new AttendanceCalculator().calculate(ONSITE,DAY,null,null,p.start().epochSecond(),p.end().epochSecond());assertEquals(Long.valueOf(0),m.usageSeconds().value());}
    @Test void atdT17JstBoundary(){long before=Instant.parse("2026-12-09T14:59:59Z").getEpochSecond(),after=Instant.parse("2026-12-09T15:00:00Z").getEpochSecond();assertEquals(VALID,validate(DAY.minusDays(1),ONSITE,new ActualPair(new Actual(before,MANUAL),a(null))));assertEquals(VALID,validate(DAY,ONSITE,new ActualPair(new Actual(after,MANUAL),a(null))));rejects(DAY,ONSITE,new ActualPair(new Actual(before,MANUAL),a(null)));rejects(DAY.minusDays(1),ONSITE,new ActualPair(new Actual(after,MANUAL),a(null)));}
    @Test void atdT24Contact(){for(String c:new String[]{"CONTACTED","NOT_CONTACTED",null}) assertEquals(VALID,policy.validate(DAY,ABSENT,pair(null,null),c,null,null,NOW,false));for(String c:new String[]{"UNKNOWN","","contacted"}) assertThrows(IllegalArgumentException.class,()->policy.validateContact(ABSENT,c));assertThrows(IllegalArgumentException.class,()->policy.validateContact(ONSITE,"CONTACTED"));assertThrows(IllegalArgumentException.class,()->policy.validateContact(REMOTE,"NOT_CONTACTED"));policy.validateContact(REMOTE,null);}
    @Test void atdT25TextBoundary(){for(String unit:new String[]{"\u3042","\uD842\uDFB7"}){String ok=unit.repeat(500),bad=unit.repeat(501);assertEquals(VALID,policy.validate(DAY,ABSENT,pair(null,null),null,ok,ok,NOW,false));assertThrows(IllegalArgumentException.class,()->policy.validate(DAY,ABSENT,pair(null,null),null,bad,null,NOW,false));assertThrows(IllegalArgumentException.class,()->policy.validate(DAY,ABSENT,pair(null,null),null,null,bad,NOW,false));}for(String invalid:new String[]{"\uD800","\uDC00"}) assertThrows(IllegalArgumentException.class,()->policy.validateText(invalid));policy.validateText(null);}
    @Test void atdT34KeepSecondsAndMethod(){assertEquals(qr(),policy.deriveCorrection(DAY,ONSITE,qr(),ONSITE,keep(),keep()));assertEquals(qr(),policy.deriveCorrection(DAY,ONSITE,qr(),ONSITE,new TimeEdit(EditMode.MINUTE,"09:00"),new TimeEdit(EditMode.MINUTE,"15:00")));}
    @Test void atdT35MinuteEdit(){var p=policy.deriveCorrection(DAY,ONSITE,qr(),ONSITE,new TimeEdit(EditMode.MINUTE,"09:05"),keep());assertEquals(new Actual(e(DAY,"09:05:00"),MANUAL),p.start());assertEquals(qr().end(),p.end());assertEquals(a(null),policy.deriveCorrection(DAY,ONSITE,qr(),ONSITE,keep(),new TimeEdit(EditMode.REMOVE,null)).end());for(String bad:new String[]{"24:00","9:00","09:00:00","12:60",""}) assertThrows(IllegalArgumentException.class,()->policy.deriveCorrection(DAY,ONSITE,qr(),ONSITE,new TimeEdit(EditMode.MINUTE,bad),keep()));}
    @Test void atdT36SecondEditAndShape(){var p=policy.deriveCorrection(DAY,ONSITE,qr(),ONSITE,new TimeEdit(EditMode.SECOND,"09:00:15"),keep());assertEquals(new Actual(e(DAY,"09:00:15"),MANUAL),p.start());assertEquals(qr().end(),p.end());assertEquals(qr(),policy.deriveCorrection(DAY,ONSITE,qr(),ONSITE,new TimeEdit(EditMode.SECOND,"09:00:37"),keep()));var remote=policy.deriveCorrection(DAY,ONSITE,qr(),REMOTE,keep(),keep());assertEquals(new Actual(qr().start().epochSecond(),MANUAL),remote.start());assertEquals(new Actual(qr().end().epochSecond(),MANUAL),remote.end());assertEquals(pair(null,null),policy.deriveCorrection(DAY,ONSITE,qr(),ABSENT,keep(),keep()));assertThrows(IllegalArgumentException.class,()->policy.deriveCorrection(DAY,ONSITE,qr(),ABSENT,new TimeEdit(EditMode.SECOND,"09:00:15"),keep()));assertThrows(IllegalArgumentException.class,()->policy.manualActual(DAY,"09:00:60",true));assertEquals(new Actual(e(DAY,"00:00:00"),MANUAL),policy.manualActual(DAY,"00:00",false));assertEquals(new Actual(e(DAY,"23:59:59"),MANUAL),policy.manualActual(DAY,"23:59:59",true));}
}
