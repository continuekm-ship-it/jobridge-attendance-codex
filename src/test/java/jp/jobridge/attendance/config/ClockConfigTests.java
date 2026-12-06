package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class ClockConfigTests {
    @Test
    void usesJstAndHandlesTheDateBoundary() {
        var zone = new ClockConfig().clock().getZone();
        assertEquals(ZoneId.of("Asia/Tokyo"), zone);
        var boundary = Instant.parse("2026-12-06T15:00:00Z");
        assertEquals(LocalDate.of(2026, 12, 6), LocalDate.now(Clock.fixed(boundary.minusSeconds(1), zone)));
        assertEquals(LocalDate.of(2026, 12, 7), LocalDate.now(Clock.fixed(boundary, zone)));
        assertEquals(LocalDate.of(2026, 12, 6), LocalDate.now(Clock.fixed(boundary, ZoneOffset.UTC)));
    }
}
