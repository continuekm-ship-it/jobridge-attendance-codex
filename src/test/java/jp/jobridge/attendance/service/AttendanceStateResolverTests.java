package jp.jobridge.attendance.service;

import java.time.*;
import org.junit.jupiter.api.Test;
import jp.jobridge.attendance.model.AttendanceType;
import static jp.jobridge.attendance.model.AttendanceType.*;
import static jp.jobridge.attendance.model.AttendanceState.*;
import static org.junit.jupiter.api.Assertions.*;

class AttendanceStateResolverTests {
    private final AttendanceStateResolver resolver=new AttendanceStateResolver();
    private static final LocalDate DAY=LocalDate.of(2026,12,10);
    private static final LocalDate YESTERDAY=DAY.minusDays(1);
    private static Long e(LocalDate d,String t){return d.atTime(LocalTime.parse(t)).atZone(ZoneId.of("Asia/Tokyo")).toEpochSecond();}
    @Test void atdT51StateDerivation(){
        assertEquals(UNCONFIRMED,resolver.resolve(DAY,DAY,true,null,null,null,false));
        assertEquals(jp.jobridge.attendance.model.AttendanceState.ABSENT,resolver.resolve(DAY,DAY,true,AttendanceType.ABSENT,null,null,false));
        assertEquals(ONSITE_IN_PROGRESS,resolver.resolve(DAY,DAY,true,ONSITE,e(DAY,"09:00"),null,false));
        assertEquals(REMOTE_IN_PROGRESS,resolver.resolve(DAY,DAY,true,REMOTE,e(DAY,"09:00"),null,false));
        for(LocalDate date:new LocalDate[]{DAY,YESTERDAY}){
            assertEquals(ONSITE_FINISHED,resolver.resolve(date,DAY,true,ONSITE,e(date,"09:00"),e(date,"15:00"),false));
            assertEquals(REMOTE_FINISHED,resolver.resolve(date,DAY,true,REMOTE,e(date,"09:00"),e(date,"15:00"),false));
            assertEquals(DELETED,resolver.resolve(date,DAY,true,ONSITE,e(date,"09:00"),null,true));
        }
        for(AttendanceType type:new AttendanceType[]{ONSITE,REMOTE}) assertEquals(END_MISSING,resolver.resolve(YESTERDAY,DAY,true,type,e(YESTERDAY,"09:00"),null,false));
        assertEquals(DELETED,resolver.resolve(DAY,DAY,true,AttendanceType.ABSENT,null,null,true));
        assertThrows(IllegalArgumentException.class,()->resolver.resolve(DAY,DAY,false,null,null,null,false));
        assertThrows(IllegalArgumentException.class,()->resolver.resolve(DAY,DAY,true,null,null,null,true));
        assertThrows(IllegalArgumentException.class,()->resolver.resolve(DAY.plusDays(1),DAY,true,null,null,null,false));
        assertThrows(IllegalArgumentException.class,()->resolver.resolve(DAY,DAY,true,ONSITE,null,e(DAY,"15:00"),false));
        assertThrows(IllegalArgumentException.class,()->resolver.resolve(DAY,DAY,true,REMOTE,e(YESTERDAY,"09:00"),null,false));
        assertThrows(IllegalArgumentException.class,()->resolver.resolve(DAY,DAY,true,AttendanceType.ABSENT,e(DAY,"09:00"),null,false));
    }
}
