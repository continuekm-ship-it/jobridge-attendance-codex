package jp.jobridge.attendance.config;

import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods = false)
public class DatabaseConfig {

    @Bean
    static BeanFactoryPostProcessor databaseSafetyCheck(Environment environment) {
        // 通常のBean生成や遅延初期化の適用にかかわらず、コンテキスト更新時に検証する。
        return beanFactory -> {
            new DatabaseConnectionValidator().validate(environment);
            // C-02Aでは許可リストとは独立した固定拒否も維持する。
            DatabaseConnectionFactory.requireDatabaseFree(environment);
        };
    }
}
