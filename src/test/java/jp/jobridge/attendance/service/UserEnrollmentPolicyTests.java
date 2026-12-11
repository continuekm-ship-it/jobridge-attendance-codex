package jp.jobridge.attendance.service;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import jp.jobridge.attendance.model.UserStatus;
import static org.junit.jupiter.api.Assertions.*;

class UserEnrollmentPolicyTests {
    private final UserEnrollmentPolicy policy = new UserEnrollmentPolicy();
    private static final LocalDate START = LocalDate.of(2026, 12, 10);
    private static final LocalDate END = LocalDate.of(2026, 12, 12);

    @Test
    void usrT26RejectsBeforeStart() {
        assertFalse(policy.isWithinEnrollmentPeriod(START, END, START.minusDays(1)));
        assertFalse(policy.isEligibleForQr(UserStatus.ACTIVE, START, END, START.minusDays(1)));
    }

    @Test
    void usrT27AcceptsStartDate() {
        assertTrue(policy.isWithinEnrollmentPeriod(START, END, START));
        assertTrue(policy.isEligibleForQr(UserStatus.ACTIVE, START, END, START));
        assertTrue(policy.isWithinEnrollmentPeriod(START, null, START.plusYears(1)));
    }

    @Test
    void usrT28AcceptsEndDate() {
        assertTrue(policy.isWithinEnrollmentPeriod(START, END, END));
        assertTrue(policy.isEligibleForQr(UserStatus.ACTIVE, START, END, END));
        assertTrue(policy.isWithinEnrollmentPeriod(START, START, START));
    }

    @Test
    void usrT29RejectsAfterEnd() {
        assertFalse(policy.isWithinEnrollmentPeriod(START, END, END.plusDays(1)));
        assertFalse(policy.isEligibleForQr(UserStatus.ACTIVE, START, END, END.plusDays(1)));
        assertFalse(policy.isWithinEnrollmentPeriod(null, END, START));
        assertFalse(policy.isWithinEnrollmentPeriod(END, START, START));
        assertFalse(policy.isWithinEnrollmentPeriod(START, END, null));
    }

    @Test
    void usrT48RejectsSuspendedQrAttendance() {
        LocalDate enrollment = LocalDate.of(2026, 12, 1);
        assertTrue(policy.isWithinEnrollmentPeriod(enrollment, null, START));
        assertFalse(policy.isEligibleForQr(UserStatus.SUSPENDED, enrollment, null, START));
        assertFalse(policy.isEligibleForQr(UserStatus.GRADUATED, enrollment, null, START));
        assertFalse(policy.isEligibleForQr(UserStatus.ENDED, enrollment, null, START));
        assertFalse(policy.isEligibleForQr(null, enrollment, null, START));
        // QR資格の保存・維持はITで確認する。ここでは保存を行わない。
    }

    @Test
    void usrT55AllowsFutureEnrollmentButRejectsEarlyQr() {
        LocalDate futureStart = START.plusDays(1);
        assertEquals(UserInputPolicy.Result.VALID, new UserInputPolicy().validatePeriod(futureStart, null));
        assertFalse(policy.isEligibleForQr(UserStatus.ACTIVE, futureStart, null, START));
        assertTrue(policy.isEligibleForQr(UserStatus.ACTIVE, futureStart, null, futureStart));
    }
}
