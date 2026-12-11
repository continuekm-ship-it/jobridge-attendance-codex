package jp.jobridge.attendance.service;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import jp.jobridge.attendance.model.BaseSchedule;
import jp.jobridge.attendance.model.DailySchedule;
import jp.jobridge.attendance.model.ResolvedSchedule;
import jp.jobridge.attendance.model.ScheduleSource;
import static org.junit.jupiter.api.Assertions.*;

class ScheduleResolverTests {
    private final ScheduleResolver resolver = new ScheduleResolver();
    private static final long U101 = 101L;
    private static final long U102 = 102L;
    private static final long EPOCH = 1796886000000L;
    private static LocalDate day(int d) { return LocalDate.of(2026, 12, d); }
    private static LocalTime time(String t) { return t == null ? null : LocalTime.parse(t); }
    private static BaseSchedule base(long id, long user, int d, String s, String e) {
        return new BaseSchedule(id, user, day(d), time(s), time(e), 1, 1, EPOCH, EPOCH);
    }
    private static DailySchedule daily(long id, long user, int d, String s, String e) {
        return new DailySchedule(id, user, day(d), time(s), time(e), 1, 1, EPOCH, EPOCH);
    }
    private final BaseSchedule b301 = base(301, U101, 1, "09:00", "15:00");
    private final BaseSchedule b302 = base(302, U101, 10, "10:00", "16:00");
    private final BaseSchedule b303 = base(303, U101, 15, "09:30", "15:30");
    private final List<BaseSchedule> bases = List.of(b303, b301, b302);
    private final List<DailySchedule> days = List.of(
            daily(401, U101, 5, "09:30", "14:30"), daily(402, U101, 6, null, "14:00"),
            daily(403, U101, 7, "10:00", null), daily(404, U101, 8, null, null));

    private void expect(ResolvedSchedule actual, long user, int date, ScheduleSource source,
                        String start, String end, Long id, Long version) {
        assertEquals(new ResolvedSchedule(user, day(date), time(start), time(end), source, id, version), actual);
    }
    @Test void schT09CopiesPreviousBase() {
        BaseSchedule previous = resolver.findPreviousBase(U101, day(10), List.of(b303, b301)).orElseThrow();
        assertEquals(b301, previous);
        assertEquals(time("09:00"), previous.startTime());
        assertEquals(time("15:00"), previous.endTime());
        assertEquals(b301, resolver.findPreviousBase(U101, day(10), bases).orElseThrow());
        assertTrue(resolver.findPreviousBase(U101, day(1), bases).isEmpty());
    }
    @Test void schT18PrefersDailyRow() {
        expect(resolver.resolve(U101, day(5), bases, days), U101, 5, ScheduleSource.DAILY, "09:30", "14:30", 401L, 1L);
    }
    @Test void schT19PreservesNullDailyStart() {
        expect(resolver.resolve(U101, day(6), bases, days), U101, 6, ScheduleSource.DAILY, null, "14:00", 402L, 1L);
    }
    @Test void schT20PreservesNullDailyEnd() {
        expect(resolver.resolve(U101, day(7), bases, days), U101, 7, ScheduleSource.DAILY, "10:00", null, 403L, 1L);
    }
    @Test void schT21PreservesBothNullDaily() {
        expect(resolver.resolve(U101, day(8), bases, days), U101, 8, ScheduleSource.DAILY, null, null, 404L, 1L);
    }
    @Test void schT22FallsBackToBase() {
        expect(resolver.resolve(U101, day(9), bases, days), U101, 9, ScheduleSource.BASE, "09:00", "15:00", 301L, 1L);
        expect(resolver.resolve(U101, day(9), List.of(base(304, U101, 1, null, null)), days), U101, 9,
                ScheduleSource.BASE, null, null, 304L, 1L);
    }
    @Test void schT23AppliesNewBaseOnEffectiveDate() {
        expect(resolver.resolve(U101, day(10), bases, days), U101, 10, ScheduleSource.BASE, "10:00", "16:00", 302L, 1L);
    }
    @Test void schT24ExcludesFutureBase() {
        expect(resolver.resolve(U101, day(14), bases, days), U101, 14, ScheduleSource.BASE, "10:00", "16:00", 302L, 1L);
        expect(resolver.resolve(U101, day(1), List.of(b302, b303), days), U101, 1, ScheduleSource.UNSET, null, null, null, null);
    }
    @Test void schT25DistinguishesUnsetFromInvalid() {
        // U102 is a known existing fixture user. The caller checks existence before invoking resolver.
        expect(resolver.resolve(U102, day(10), bases, days), U102, 10, ScheduleSource.UNSET, null, null, null, null);
        assertThrows(IllegalArgumentException.class, () -> resolver.resolve(0, day(10), bases, days));
        assertThrows(IllegalArgumentException.class, () -> resolver.resolve(U101, day(10), null, days));
        assertThrows(IllegalArgumentException.class, () -> resolver.resolve(U101, day(10), bases, null));
        assertThrows(IllegalArgumentException.class, () -> resolver.resolve(U101, day(10), Arrays.asList(b301, null), days));
        assertThrows(IllegalArgumentException.class, () -> resolver.resolve(U101, day(5), List.of(b301, base(305, U101, 1, null, null)), days));
        assertThrows(IllegalArgumentException.class, () -> resolver.resolve(U101, day(5), bases, List.of(days.get(0), daily(405, U101, 5, null, null))));
        assertThrows(IllegalArgumentException.class, () -> base(306, U101, 1, "15:00", "09:00"));
        assertThrows(IllegalArgumentException.class, () -> new ResolvedSchedule(U101, day(10), null, null, ScheduleSource.UNSET, 301L, 1L));
    }
}
