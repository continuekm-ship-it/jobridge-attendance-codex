package jp.jobridge.attendance.service;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import jp.jobridge.attendance.dto.PocMvcResultDto;

class PocMvcServiceTest {

    private final PocMvcService service =
            new PocMvcService();

    @Test
    void getSampleUserReturnsExpectedData() {

        PocMvcResultDto result = service.getSampleUser();

        assertAll(
                () -> assertEquals("U001", result.userCode()),
                () -> assertEquals("テスト利用者A", result.userName())
        );
    }

    @Test
    void processUserReturnsInputData() {

        PocMvcResultDto result =
                service.processUser("U025", "テスト利用者B");

        assertAll(
                () -> assertEquals("U025", result.userCode()),
                () -> assertEquals("テスト利用者B", result.userName())
        );
    }

    @Test
    void processUserDoesNotSharePreviousResult() {

        PocMvcResultDto first =
                service.processUser("U001", "利用者A");

        PocMvcResultDto second =
                service.processUser("U002", "利用者B");

        assertAll(
                () -> assertNotSame(first, second),
                () -> assertEquals("U001", first.userCode()),
                () -> assertEquals("利用者A", first.userName()),
                () -> assertEquals("U002", second.userCode()),
                () -> assertEquals("利用者B", second.userName())
        );
    }
}
