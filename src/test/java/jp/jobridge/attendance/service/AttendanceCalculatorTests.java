package jp.jobridge.attendance.service;

import java.time.*;
import org.junit.jupiter.api.Test;
import jp.jobridge.attendance.model.AttendanceMetrics;
import jp.jobridge.attendance.model.AttendanceMetrics.Metric;
import jp.jobridge.attendance.model.AttendanceType;
import static jp.jobridge.attendance.model.AttendanceType.*;
import static jp.jobridge.attendance.model.AttendanceMetrics.Status.*;
import static org.junit.jupiter.api.Assertions.*;

class AttendanceCalculatorTests {
    private final AttendanceCalculator calculator = new AttendanceCalculator();
    private static final LocalDate DAY = LocalDate.of(2026,12,10);
    private static final ZoneId JST = ZoneId.of("Asia/Tokyo");
    private static LocalTime t(String v) { return v == null ? null : LocalTime.parse(v); }
    private static Long e(String v) { return v == null ? null : DAY.atTime(t(v)).atZone(JST).toEpochSecond(); }
    private AttendanceMetrics calc(AttendanceType type, String ps, String pe, String s, String end) {
        return calculator.calculate(type, DAY, t(ps), t(pe), e(s), e(end));
    }
    @Test void atdT43LateMinuteBoundary() {
        String[] starts = {"09:00:00","09:00:59","09:01:00","08:59:59"};
        long[] expected = {0,0,1,0};
        for (AttendanceType type : new AttendanceType[]{ONSITE,REMOTE})
            for (int i=0;i<starts.length;i++) assertEquals(Metric.determined(expected[i]),calc(type,"09:00","15:00",starts[i],"15:00").lateMinutes());
    }
    @Test void atdT44EarlyMinuteBoundary() {
        String[] ends = {"14:59:59","14:58:59","15:00:01"}; long[] expected={1,2,0};
        for (AttendanceType type : new AttendanceType[]{ONSITE,REMOTE})
            for (int i=0;i<ends.length;i++) assertEquals(Metric.determined(expected[i]),calc(type,"09:00","15:00","09:00",ends[i]).earlyMinutes());
    }
    @Test void atdT45MissingSchedule() {
        var a=calc(ONSITE,null,"15:00","09:05","14:55");
        assertEquals(new Metric(UNDETERMINABLE,null,true,false),a.lateMinutes());
        assertEquals(Metric.determined(5),a.earlyMinutes()); assertEquals(Metric.determined(21000),a.usageSeconds());
        var b=calc(ONSITE,"09:00",null,"09:05","14:55");
        assertEquals(Metric.determined(5),b.lateMinutes()); assertEquals(Metric.missing(true,false),b.earlyMinutes());
        var c=calc(REMOTE,null,null,"09:05","14:55");
        assertEquals(Metric.missing(true,false),c.lateMinutes()); assertEquals(Metric.missing(true,false),c.earlyMinutes());
        assertEquals(Metric.determined(21000),c.usageSeconds());
    }
    @Test void atdT46MissingEnd() {
        var a=calc(ONSITE,"09:00","15:00","09:05",null);
        assertEquals(Metric.determined(5),a.lateMinutes()); assertEquals(Metric.missing(false,true),a.earlyMinutes());
        assertEquals(Metric.missing(false,true),a.usageSeconds());
        var b=calc(REMOTE,"09:00",null,"09:05",null);
        assertEquals(new Metric(UNDETERMINABLE,null,true,true),b.earlyMinutes());
        assertEquals(UNCONFIRMED,b.usageSeconds().status());
    }
    @Test void atdT47AbsentNotApplicable() {
        var a=calc(ABSENT,"09:00","15:00",null,null);
        assertEquals(new AttendanceMetrics(Metric.notApplicable(),Metric.notApplicable(),Metric.notApplicable()),a);
        assertThrows(IllegalArgumentException.class,()->calc(ABSENT,null,null,"09:00",null));
    }
    @Test void atdT48ExactSecondsAndInvalidActual() {
        var a=calc(ONSITE,"09:00","15:00","09:00:59","15:00:01");
        assertEquals(Metric.determined(21542),a.usageSeconds()); assertEquals(Metric.determined(0),a.lateMinutes());
        assertEquals(Metric.determined(0),a.earlyMinutes());
        assertEquals(Metric.determined(0),calc(REMOTE,null,null,"10:00","10:00").usageSeconds()); // T16 calculation only
        assertThrows(IllegalArgumentException.class,()->calc(ONSITE,null,null,"15:00","09:00"));
        assertThrows(IllegalArgumentException.class,()->calculator.calculate(ONSITE,DAY,null,null,e("23:59"),e("23:59")+60));
        assertThrows(IllegalArgumentException.class,()->calc(ONSITE,"09:00:01",null,"09:00",null));
    }
    @Test void atdT50NoBreakDeduction() {
        for (AttendanceType type : new AttendanceType[]{ONSITE,REMOTE})
            assertEquals(Metric.determined(21600),calc(type,"09:00","15:00","09:00","15:00").usageSeconds());
    }
}
