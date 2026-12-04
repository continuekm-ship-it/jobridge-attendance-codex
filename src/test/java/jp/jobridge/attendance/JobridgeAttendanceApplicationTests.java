
package jp.jobridge.attendance;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(
    properties = {
        "spring.autoconfigure.exclude="
        + "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration"
    }
)
@ActiveProfiles("unit")
class JobridgeAttendanceApplicationTests {

    @Test
    void contextLoads() {
    }

}
