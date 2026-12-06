package jp.jobridge.attendance;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;

import jp.jobridge.attendance.config.DatabaseConfigTests;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
class JobridgeAttendanceApplicationTests {

	@Autowired
	private Environment environment;

	@Autowired
	private ConfigurableApplicationContext context;

	@Test
	void contextLoads() {
		assertArrayEquals(new String[0], environment.getActiveProfiles());
		DatabaseConfigTests.assertDatabaseInfrastructureAbsent(context);
	}

	@Test
	void applicationNameIsConfigured() {
		assertEquals("jobridge-attendance", environment.getProperty("spring.application.name"));
	}

}
