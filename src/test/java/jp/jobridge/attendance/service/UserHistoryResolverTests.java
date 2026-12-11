package jp.jobridge.attendance.service;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import jp.jobridge.attendance.model.UserStatus;
import jp.jobridge.attendance.model.UserStatusHistory;
import static org.junit.jupiter.api.Assertions.*;

class UserHistoryResolverTests {
    private static final LocalDate DEC1 = LocalDate.of(2026, 12, 1);
    private static final LocalDate DEC8 = LocalDate.of(2026, 12, 8);
    private static final LocalDate DEC10 = LocalDate.of(2026, 12, 10);
    private static final ZoneId JST = ZoneId.of("Asia/Tokyo");
    private final UserHistoryResolver resolver = new UserHistoryResolver();

    private static UserStatusHistory history(long id, LocalDate day, int hour, UserStatus status) {
        return new UserStatusHistory(id, 101L, day, status, DEC1, null, 1L,
                day.atTime(hour, 0).atZone(JST).toInstant().toEpochMilli());
    }

    @Test
    void usrT37SelectsLatestHistoryForDate() {
        var h201 = history(201, DEC1, 9, UserStatus.ACTIVE);
        var h202 = history(202, DEC8, 10, UserStatus.SUSPENDED);
        var h203 = history(203, DEC8, 14, UserStatus.ACTIVE);
        var h205 = history(205, DEC10, 10, UserStatus.ACTIVE);
        assertEquals(h203, resolver.resolveForDate(101, DEC8, List.of(h202, h201, h203)).orElseThrow());
        assertEquals(h203, resolver.resolveForDate(101, DEC8, List.of(h205, h203, h202, h201)).orElseThrow());
        assertEquals(h201, resolver.resolveForDate(101, DEC1, List.of(h205, h201)).orElseThrow());
        assertTrue(resolver.resolveForDate(101, DEC1.minusDays(1), List.of(h201)).isEmpty());
        assertTrue(resolver.resolveForDate(101, DEC8, List.of()).isEmpty());
        assertTrue(resolver.resolveForDate(109, DEC8, List.of(h201, h203)).isEmpty());
        var h209 = new UserStatusHistory(209, 109L, DEC10, UserStatus.ACTIVE, DEC1, null, 1L,
                DEC10.atTime(10, 0).atZone(JST).toInstant().toEpochMilli());
        assertTrue(resolver.resolveForDate(109, DEC8, List.of(h209, h203)).isEmpty());
        assertEquals(h209, resolver.resolveForDate(109, DEC10, List.of(h209, h203)).orElseThrow());
    }

    @Test
    void usrT38BreaksTimestampTieById() {
        var h201 = history(201, DEC1, 9, UserStatus.ACTIVE);
        var h202 = history(202, DEC8, 10, UserStatus.SUSPENDED);
        var h203 = history(203, DEC8, 14, UserStatus.ACTIVE);
        var h204 = history(204, DEC8, 14, UserStatus.SUSPENDED);
        assertEquals(h203.recordedAtEpochMs(), h204.recordedAtEpochMs());
        assertEquals(h204, resolver.resolveForDate(101, DEC8, List.of(h204, h201, h203, h202)).orElseThrow());
        assertEquals(h204, resolver.resolveForDate(101, DEC8, List.of(h201, h202, h203, h204)).orElseThrow());
        assertThrows(IllegalArgumentException.class, () -> resolver.resolveForDate(101, DEC8, List.of(h203, h203)));
        assertThrows(IllegalArgumentException.class, () -> resolver.resolveForDate(101, DEC8, Arrays.asList(h203, null)));
        assertThrows(IllegalArgumentException.class, () -> resolver.resolveForDate(101, null, List.of(h203)));
        assertThrows(IllegalArgumentException.class, () -> new UserStatusHistory(201, 101, DEC1,
                UserStatus.ACTIVE, DEC8, DEC1, 1, 0));
    }
}
