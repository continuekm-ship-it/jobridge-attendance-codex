package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.Driver;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import jp.jobridge.attendance.JobridgeAttendanceApplication;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.repository.AttendanceQueryRepository;
import jp.jobridge.attendance.repository.AttendanceRepository;
import jp.jobridge.attendance.repository.AuthenticationStateRepository;
import jp.jobridge.attendance.repository.AuthenticationStateRepository.Outcome;
import jp.jobridge.attendance.repository.QrCredentialRepository;
import jp.jobridge.attendance.repository.QrPunchRepository;
import jp.jobridge.attendance.repository.ScheduleRepository;
import jp.jobridge.attendance.repository.StaffManagementRepository;
import jp.jobridge.attendance.repository.StaffRepository;
import jp.jobridge.attendance.repository.TerminalRepository;
import jp.jobridge.attendance.repository.UserRepository;
import jp.jobridge.attendance.security.SessionValidationFilter;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.service.SessionService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.context.TypeExcludeFilter;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.core.type.classreading.MetadataReaderFactory;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.context.support.TestPropertySourceUtils;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.GenericWebApplicationContext;

class Imp02CdSpringConfigurationTests {
    private static final Instant NOW = Instant.parse("2026-12-15T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final String FAKE_PASSWORD = "fixture-only";

    @Test
    void explicitRegistrationWithoutOwnerFails() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.register(Imp02CdSpringConfiguration.class);
            var failure = assertThrows(org.springframework.beans.factory.UnsatisfiedDependencyException.class,
                    context::refresh);
            assertInstanceOf(org.springframework.beans.factory.NoSuchBeanDefinitionException.class,
                    failure.getMostSpecificCause());
        }
    }

    @Test
    void invalidSettingsAndUnapprovedFactoryDoNotCallDriver() {
        var driver = mock(Driver.class);
        assertEquals("MISSING_CONNECTION_SETTING", assertThrows(DatabaseConnectionValidator.Rejected.class,
                () -> DatabaseConnectionFactory.prepareImp02CdBusiness(" ", driver, CLOCK)).getMessage());
        assertEquals("URL_NOT_ALLOWED", assertThrows(DatabaseConnectionValidator.Rejected.class,
                () -> DatabaseConnectionValidator.validateCdConnection("jdbc:fixture:wrong",
                        DatabaseConnectionValidator.CD_APP, FAKE_PASSWORD, false)).getMessage());
        assertEquals("USERNAME_NOT_ALLOWED", assertThrows(DatabaseConnectionValidator.Rejected.class,
                () -> DatabaseConnectionValidator.validateCdConnection(DatabaseConnectionValidator.CD_URL,
                        DatabaseConnectionValidator.CD_VERIFY, FAKE_PASSWORD, false)).getMessage());
        var creatorCalls = new AtomicInteger();
        assertEquals("POLICY_UNAPPROVED", assertThrows(DatabaseConnectionValidator.Rejected.class,
                () -> DatabaseConnectionFactory.openApprovedConnection(() -> {
                    creatorCalls.incrementAndGet();
                    return mock(Connection.class);
                })).getMessage());
        assertEquals(0, creatorCalls.get());
        verifyNoInteractions(driver);
    }

    @Test
    void publishesOneRepositoryAfterInitialLoanAndClosesOnShutdown() throws Exception {
        var fake = new FakeDatabase();
        StaffRepository staff;
        try (var context = context(fake)) {
            verifyNoInteractions(fake.driver);
            context.refresh();
            assertSameRepository(context);
            fake.verifyInitialLoan();
            staff = context.getBean(StaffRepository.class);
            verify(fake.jdbc.connection, never()).prepareStatement(anyString());
        }
        assertTrue(fake.closed.get());
        assertThrows(IllegalStateException.class, () -> staff.findById(1));
        verify(fake.jdbc.connection, never()).prepareStatement(anyString());
        verify(fake.driver).connect(eq(DatabaseConnectionValidator.CD_URL), any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void invalidConnectionIdentityPreventsRepositoryPublication(boolean failAtFirstLoan) throws Exception {
        var fake = new FakeDatabase();
        String account = DatabaseConnectionFactory.IMP02_CD_EXPECTED.account();
        if (failAtFirstLoan) {
            when(fake.jdbc.rows.getString(4)).thenReturn(account, account, "wrong@localhost");
        } else {
            when(fake.jdbc.rows.getString(4)).thenReturn("wrong@localhost");
        }
        try (var context = context(fake)) {
            var failure = assertThrows(org.springframework.beans.factory.BeanCreationException.class, context::refresh);
            assertEquals("imp02CdStaffRepository", failure.getBeanName());
            assertFalse(context.isActive());
            assertFalse(context.getBeanFactory().containsSingleton("imp02CdStaffRepository"));
        }
        assertTrue(fake.closed.get());
        verify(fake.driver).connect(eq(DatabaseConnectionValidator.CD_URL), any());
        verify(fake.jdbc.statement, times(failAtFirstLoan ? 3 : 1)).executeQuery(anyString());
        verify(fake.jdbc.connection, never()).prepareStatement(anyString());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void failedBeanCreationOrRefreshClosesTheAlreadyValidatedPool(boolean failDuringBeanCreation) throws Exception {
        var fake = new FakeDatabase();
        var failure = new IllegalStateException("test context failure");
        try (var context = context(fake)) {
            if (failDuringBeanCreation) {
                context.getBeanFactory().addBeanPostProcessor(new BeanPostProcessor() {
                    @Override public Object postProcessBeforeInitialization(Object bean, String name) {
                        if (bean instanceof StaffJdbcRepository) throw failure;
                        return bean;
                    }
                });
            } else {
                context.registerBean(SmartInitializingSingleton.class, () -> () -> { throw failure; });
            }
            var thrown = assertThrows(RuntimeException.class, context::refresh);
            assertSame(failure, thrown instanceof org.springframework.beans.BeansException beans
                    ? beans.getMostSpecificCause() : thrown);
            assertFalse(context.isActive());
        }
        fake.verifyInitialLoan();
        assertTrue(fake.closed.get());
        verify(fake.jdbc.connection, never()).prepareStatement(anyString());
    }

    @Test
    void failedCleanupRejectsFurtherLoansAndWork() throws Exception {
        var fake = new FakeDatabase();
        doThrow(new SQLException("fixture close failure")).when(fake.jdbc.connection).close();
        try (var context = context(fake)) {
            context.refresh();
            var owner = context.getBean(DatabaseConnectionFactory.Imp02CdBusiness.class);
            var staff = context.getBean(StaffRepository.class);
            assertThrows(DatabaseConnectionFactory.Imp02CdCleanupFailure.class, owner::close);
            assertFalse(fake.closed.get());
            assertThrows(SQLException.class, owner::checkConnection);
            assertThrows(IllegalStateException.class, () -> staff.findById(1));
            verify(fake.jdbc.connection, atLeastOnce()).close();
            verify(fake.jdbc.connection, never()).prepareStatement(anyString());
            verify(fake.driver).connect(eq(DatabaseConnectionValidator.CD_URL), any());
        }
    }

    @Test
    void businessCatalogRetainsThirtyShapesAndRejectsOutOfScopeSqlBeforeJdbc() throws Exception {
        var business = StaffManagementSql.imp02CdBusinessCatalog();
        var raw = mock(Connection.class);
        var loan = mock(ValidatingDataSource.Loan.class);
        var excluded = List.of(StaffManagementSql.BOOTSTRAP_AUDIT,
                DatabaseConnectionFactory.CD_VERIFY_STAFF, DatabaseConnectionFactory.CD_VERIFY_STAFF_COUNT,
                DatabaseConnectionFactory.CD_VERIFY_ADMIN_COUNT, DatabaseConnectionFactory.CD_VERIFY_AUDIT_COUNT,
                DatabaseConnectionFactory.CD_VERIFY_WATERMARK, DatabaseConnectionFactory.CD_VERIFY_AUDIT,
                DatabaseSessionValidator.INITIALIZE_SQL, "SELECT 1", "SELECT * FROM flyway_schema_history",
                "SELECT * FROM users", "SELECT * FROM schedules", "SELECT * FROM attendance",
                "SELECT * FROM qr_credentials");
        for (String sql : excluded) {
            assertThrows(SQLFeatureNotSupportedException.class, () -> business.prepare(raw, sql, loan));
        }
        var shapes = StaffManagementSql.combinedTemplates().keySet().stream()
                .filter(sql -> !StaffManagementSql.BOOTSTRAP_AUDIT.equals(sql)).toList();
        for (String sql : shapes) {
            assertThrows(SQLFeatureNotSupportedException.class,
                    () -> ApprovedJdbcOperations.APPLICATION.prepare(raw, sql, loan));
        }
        verifyNoInteractions(raw, loan);

        var statement = mock(PreparedStatement.class);
        when(raw.prepareStatement(anyString())).thenReturn(statement);
        assertEquals(30, shapes.size());
        assertEquals(6, shapes.stream().filter(sql -> sql.startsWith("SELECT ")).count());
        assertEquals(10, shapes.stream().filter(sql -> sql.startsWith("UPDATE staff ")
                || sql.startsWith("INSERT INTO staff ")).count());
        assertEquals(14, shapes.stream().filter(sql -> sql.startsWith("INSERT INTO operation_logs ")).count());
        for (String sql : shapes) assertNotNull(business.prepare(raw, sql, loan));
        try (var lookup = business.prepare(raw, StaffJdbcSql.BY_ID, loan)) {
            assertThrows(SQLFeatureNotSupportedException.class, () -> lookup.setLong(1, 0));
            assertThrows(SQLFeatureNotSupportedException.class, lookup::executeQuery);
        }
        verify(raw, times(31)).prepareStatement(anyString());
        verify(statement, never()).setLong(anyInt(), anyLong());
        verify(statement, never()).executeQuery();
        verify(statement, never()).executeUpdate();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void auditTransactionUsesApprovedSqlOnceEvenIfCommitIsUncertain(boolean commitFails) throws Exception {
        var fake = new FakeDatabase();
        var audit = mock(PreparedStatement.class);
        when(fake.jdbc.connection.prepareStatement(StaffJdbcSql.AUDIT_UNKNOWN)).thenReturn(audit);
        when(audit.executeUpdate()).thenReturn(1);
        if (commitFails) doThrow(new SQLException("fixture commit failure")).when(fake.jdbc.connection).commit();
        try (var context = context(fake)) {
            context.refresh();
            var state = context.getBean(AuthenticationStateRepository.class);
            assertEquals(commitFails ? Outcome.COMMIT_UNKNOWN : Outcome.DENIED,
                    state.recordDeniedAttempt(AuthenticationStateRepository.Reason.UNKNOWN_LOGIN, null, NOW));
            var ordered = inOrder(fake.jdbc.connection, audit);
            ordered.verify(fake.jdbc.connection).setAutoCommit(false);
            ordered.verify(fake.jdbc.connection).prepareStatement(StaffJdbcSql.AUDIT_UNKNOWN);
            ordered.verify(audit).setLong(1, NOW.toEpochMilli());
            ordered.verify(audit).executeUpdate();
            ordered.verify(fake.jdbc.connection).commit();
            verify(fake.jdbc.connection).prepareStatement(anyString());
            verify(fake.jdbc.connection).commit();
            verify(audit).executeUpdate();
            verify(fake.driver).connect(eq(DatabaseConnectionValidator.CD_URL), any());
        }
        assertTrue(fake.closed.get());
    }

    @Test
    void webKeepsOtherFeaturesAndBootstrapClosedWithJdbcStaffSessionLookup() throws Exception {
        var fake = new FakeDatabase();
        var lookup = fake.staffSessionLookup();
        try (var context = new GenericWebApplicationContext(new MockServletContext())) {
            context.getBeanFactory().registerSingleton("excludeOtherTestConfigurations", new TypeExcludeFilter() {
                @Override
                public boolean match(MetadataReader reader, MetadataReaderFactory factory) {
                    return reader.getAnnotationMetadata().hasAnnotation(TestConfiguration.class.getName());
                }
            });
            new AnnotatedBeanDefinitionReader(context).register(JobridgeAttendanceApplication.class,
                    Imp02CdSpringConfiguration.class);
            registerOwner(context, fake);
            TestPropertySourceUtils.addInlinedPropertiesToEnvironment(context,
                    "spring.flyway.enabled=false", "spring.sql.init.mode=never");
            context.refresh();
            assertSameRepository(context);
            DatabaseConfigTests.assertDatabaseInfrastructureAbsent(context);
            for (Class<?> type : List.of(UserRepository.class, ScheduleRepository.class, AttendanceRepository.class,
                    AttendanceQueryRepository.class, QrCredentialRepository.class, QrPunchRepository.class,
                    TerminalRepository.class)) {
                assertEquals(0, context.getBeanNamesForType(type).length, type.getName());
            }

            var principal = new StaffPrincipal(1, StaffRole.ADMIN, 1, false);
            var authentication = UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of());
            var session = new MockHttpSession(context.getServletContext());
            session.setAttribute(SessionService.ATTRIBUTE, context.getBean(SessionService.class).open(principal));
            session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,
                    new SecurityContextImpl(authentication));
            var mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
            for (String path : List.of("/users", "/schedules", "/attendance/new", "/dashboard/data", "/qr")) {
                var request = mvc.perform(get(path).session(session)).andExpect(status().isForbidden())
                        .andReturn().getRequest();
                assertNotNull(request.getAttribute(SessionValidationFilter.STATUS), path);
            }
            var bootstrap = mvc.perform(post("/admin/staff/bootstrap").session(session).with(csrf()))
                    .andExpect(status().isForbidden()).andReturn().getRequest();
            assertNotNull(bootstrap.getAttribute(SessionValidationFilter.STATUS));
            verify(fake.jdbc.connection, times(6)).prepareStatement(StaffJdbcSql.BY_ID);
            verify(fake.jdbc.connection, times(6)).prepareStatement(anyString());
            verify(lookup, times(6)).executeQuery();
            verify(lookup, never()).executeUpdate();
        }
        assertTrue(fake.closed.get());
    }

    private static AnnotationConfigApplicationContext context(FakeDatabase fake) {
        var context = new AnnotationConfigApplicationContext();
        context.register(DatabaseConfig.class, Imp02CdSpringConfiguration.class);
        registerOwner(context, fake);
        return context;
    }

    private static void registerOwner(org.springframework.context.support.GenericApplicationContext context,
            FakeDatabase fake) {
        context.registerBean(DatabaseConnectionFactory.Imp02CdBusiness.class,
                () -> DatabaseConnectionFactory.prepareImp02CdBusiness(FAKE_PASSWORD, fake.driver, CLOCK),
                definition -> definition.setDestroyMethodName("close"));
    }

    private static void assertSameRepository(org.springframework.context.ApplicationContext context) {
        var staff = context.getBean(StaffRepository.class);
        assertInstanceOf(StaffJdbcRepository.class, staff);
        for (Class<?> type : List.of(StaffRepository.class, AuthenticationStateRepository.class,
                StaffManagementRepository.class)) {
            assertArrayEquals(new String[]{"imp02CdStaffRepository"}, context.getBeanNamesForType(type));
            assertSame(staff, context.getBean(type));
        }
    }

    private static final class FakeDatabase {
        final Driver driver = mock(Driver.class);
        final DatabaseSessionValidatorTests.Fixture jdbc = new DatabaseSessionValidatorTests.Fixture();
        final AtomicBoolean closed = new AtomicBoolean();

        FakeDatabase() throws SQLException {
            var expected = DatabaseConnectionFactory.IMP02_CD_EXPECTED;
            var autoCommit = new AtomicBoolean(true);
            var next = new AtomicInteger();
            when(jdbc.rows.next()).thenAnswer(call -> next.getAndIncrement() % 2 == 0);
            when(jdbc.rows.getString(1)).thenReturn(expected.version());
            when(jdbc.rows.getString(3)).thenReturn(expected.schema());
            when(jdbc.rows.getString(4)).thenReturn(expected.account());
            when(jdbc.rows.getString(5)).thenReturn(expected.dataDirectory());
            when(jdbc.rows.getString(15)).thenAnswer(call -> autoCommit.get() ? "1" : "0");
            when(jdbc.connection.isClosed()).thenAnswer(call -> closed.get());
            when(jdbc.connection.getAutoCommit()).thenAnswer(call -> autoCommit.get());
            doAnswer(call -> { autoCommit.set(call.getArgument(0)); return null; })
                    .when(jdbc.connection).setAutoCommit(anyBoolean());
            doAnswer(call -> { closed.set(true); return null; }).when(jdbc.connection).close();
            when(driver.connect(eq(DatabaseConnectionValidator.CD_URL), any())).thenAnswer(call -> {
                java.util.Properties properties = call.getArgument(1);
                assertEquals(DatabaseConnectionValidator.CD_APP, properties.getProperty("user"));
                return jdbc.connection;
            });
        }

        void verifyInitialLoan() throws SQLException {
            verify(driver).connect(eq(DatabaseConnectionValidator.CD_URL), any());
            verify(jdbc.statement).executeUpdate(DatabaseSessionValidator.INITIALIZE_SQL);
            verify(jdbc.statement, times(5)).executeQuery(startsWith("SELECT VERSION()"));
        }

        PreparedStatement staffSessionLookup() throws SQLException {
            var lookup = mock(PreparedStatement.class);
            var account = mock(ResultSet.class);
            var next = new AtomicInteger();
            when(account.next()).thenAnswer(call -> next.getAndIncrement() % 2 == 0);
            when(account.getLong("id")).thenReturn(1L);
            when(account.getLong("auth_version")).thenReturn(1L);
            when(account.getLong("version")).thenReturn(1L);
            when(account.getString("login_id")).thenReturn("fake-admin");
            when(account.getString("name")).thenReturn("Fixture Admin");
            when(account.getString("password_hash")).thenReturn("unused-fixture-hash");
            when(account.getString("role")).thenReturn("ADMIN");
            when(account.getInt("is_active")).thenReturn(1);
            var lastColumn = new java.util.concurrent.atomic.AtomicReference<String>();
            when(account.getLong("locked_until_epoch_ms")).thenAnswer(call -> {
                lastColumn.set("lock");
                return 0L;
            });
            when(account.wasNull()).thenAnswer(call -> lastColumn.getAndSet(null) != null);
            when(lookup.executeQuery()).thenReturn(account);
            when(jdbc.connection.prepareStatement(StaffJdbcSql.BY_ID)).thenReturn(lookup);
            return lookup;
        }
    }
}
