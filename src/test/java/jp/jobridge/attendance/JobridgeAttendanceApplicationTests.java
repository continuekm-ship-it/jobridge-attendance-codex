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
		String requested = System.getProperty("spring.profiles.active");
		String[] expected = switch (requested) {
			case null -> new String[0];
			case "unit" -> new String[]{"unit"};
			default -> throw new AssertionError("Unexpected JVM profile input");
		};
		String[] active = environment.getActiveProfiles();
		assertArrayEquals(expected, active, "Unexpected active Spring profiles");
		DatabaseConfigTests.assertDatabaseInfrastructureAbsent(context);
		System.out.println(requested == null
				? "CT_PROFILE JVM=absent SPRING=empty"
				: "CT_PROFILE JVM=unit SPRING=unit");
	}

	@Test
	void applicationNameIsConfigured() {
		assertEquals("jobridge-attendance", environment.getProperty("spring.application.name"));
	}

}
