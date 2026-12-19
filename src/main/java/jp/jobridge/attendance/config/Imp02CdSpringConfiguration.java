package jp.jobridge.attendance.config;

import java.sql.SQLException;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;

/** Explicit registration only. The importing context owns the business bean and its close lifecycle. */
final class Imp02CdSpringConfiguration {

    @Bean
    @Lazy(false)
    StaffJdbcRepository imp02CdStaffRepository(DatabaseConnectionFactory.Imp02CdBusiness business) throws SQLException {
        return business.checkedRepository();
    }
}
