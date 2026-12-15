package jp.jobridge.attendance.service;

import java.time.LocalDate;
import jp.jobridge.attendance.model.*;
import jp.jobridge.attendance.service.AttendanceQueryCondition.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AttendanceQueryConditionTests {
    static final LocalDate DAY=LocalDate.of(2026,12,15);
    private static AttendanceQueryCondition condition(AttendanceSearchCriteria c,Long id,AttendanceState state,MetricFilter late,long page){
        return AttendanceQueryCondition.normal(c,id,null,state,late,MetricFilter.ANY,page);
    }
    private static AttendanceSearchCriteria criteria(String name,String kana){return new AttendanceSearchCriteria(DAY,DAY,name,kana);}
    @Test void imp06T22ThirtyOneInclusive(){assertTrue(AttendanceQueryCondition.day(DAY,1).singleDay());assertFalse(condition(new AttendanceSearchCriteria(DAY.minusDays(30),DAY,null,null),null,null,MetricFilter.ANY,1).singleDay());assertThrows(IllegalArgumentException.class,()->new AttendanceSearchCriteria(DAY.minusDays(31),DAY,null,null));}
    @Test void imp06T23ReverseAndMalformedDate(){assertThrows(IllegalArgumentException.class,()->new AttendanceSearchCriteria(DAY,DAY.minusDays(1),null,null));assertThrows(IllegalArgumentException.class,()->AttendanceSearchCriteria.parse("2026-02-30","2026-03-01",null,null));}
    @Test void imp06T23FutureAndDateDomain(){assertThrows(IllegalArgumentException.class,()->AttendanceQueryCondition.day(DAY.plusDays(1),1).validateReference(DAY));assertThrows(IllegalArgumentException.class,()->AttendanceQueryCondition.day(LocalDate.of(999,1,1),1));assertThrows(IllegalArgumentException.class,()->AttendanceQueryCondition.day(LocalDate.of(10000,1,1),1));}
    @Test void imp06T25LiteralLikeParameters(){var q=condition(criteria("  a!%_　","　%_!  "),null,null,MetricFilter.ANY,1);assertEquals("%a!!!%!_%",q.nameLikePattern());assertEquals("%!%!_!!%",q.kanaLikePattern());}
    @Test void imp06T26UnicodeBoundaries(){assertEquals("界".repeat(100),criteria("界".repeat(100),null).name());assertEquals("😀".repeat(100),criteria(null,"😀".repeat(100)).kana());assertThrows(IllegalArgumentException.class,()->criteria("界".repeat(101),null));assertThrows(IllegalArgumentException.class,()->criteria(null,"😀".repeat(101)));}
    @Test void imp06T26BlankAndControl(){var q=condition(criteria("　 "," "),null,null,MetricFilter.ANY,1);assertNull(q.nameLikePattern());assertNull(q.kanaLikePattern());assertThrows(IllegalArgumentException.class,()->criteria("a\nb",null));assertThrows(IllegalArgumentException.class,()->criteria(null,"\uD800"));}
    @Test void rejectsDeletedAndInvalidLate(){assertThrows(IllegalArgumentException.class,()->condition(criteria(null,null),null,AttendanceState.DELETED,MetricFilter.ANY,1));assertThrows(IllegalArgumentException.class,()->condition(criteria(null,null),null,null,MetricFilter.UNCONFIRMED,1));}
    @Test void pageAndIdBoundaries(){assertThrows(IllegalArgumentException.class,()->AttendanceQueryCondition.day(DAY,0));assertThrows(IllegalArgumentException.class,()->AttendanceQueryCondition.day(DAY,Long.MAX_VALUE));assertThrows(IllegalArgumentException.class,()->condition(criteria(null,null),0L,null,MetricFilter.ANY,1));assertEquals(2,AttendanceQueryCondition.day(DAY,1).withPage(2).page());}
    @Test void incompleteDoesNotUseThirtyOneDayWindow(){var q=AttendanceQueryCondition.incomplete(null,1);assertTrue(q.dateInScope(DAY.minusYears(4),DAY));assertFalse(q.dateInScope(DAY,DAY));assertFalse(q.singleDay());assertNull(q.criteria());}
    @Test void noFilterIsNotZero(){var m=AttendanceMetrics.Metric.missing(true,false);assertTrue(MetricFilter.ANY.matches(null));assertFalse(MetricFilter.NO.matches(m));assertFalse(MetricFilter.NO.matches(null));assertTrue(MetricFilter.NO.matches(AttendanceMetrics.Metric.determined(0)));assertTrue(MetricFilter.YES.matches(AttendanceMetrics.Metric.determined(1)));assertTrue(MetricFilter.UNDETERMINABLE.matches(m));assertTrue(MetricFilter.UNCONFIRMED.matches(AttendanceMetrics.Metric.missing(false,true)));assertFalse(MetricFilter.NO.matches(AttendanceMetrics.Metric.notApplicable()));}
}
