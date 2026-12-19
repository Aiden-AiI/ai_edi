package com.yt.ai.config;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.ClassPathResource;
import static org.junit.jupiter.api.Assertions.*;

/** Verify real profile properties bind to the actual Boot-created pool, without contacting the remote database. */
class DataSourcePoolBindingTest {
    @ParameterizedTest
    @ValueSource(strings={"application-dev.yml","application-prod.yml"})
    void profilePoolSettingsReachDataSource(String profile) throws Exception {
        var sources=new YamlPropertySourceLoader().load(profile,new ClassPathResource(profile));
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class))
                .withInitializer(context->sources.forEach(source->context.getEnvironment().getPropertySources().addLast(source)))
                .withPropertyValues("spring.datasource.url=jdbc:h2:mem:binding", "spring.datasource.username=sa",
                        "spring.datasource.password=", "spring.datasource.driver-class-name=org.h2.Driver")
                .run(context->{
                    assertNull(context.getStartupFailure());
                    var pool=context.getBean(HikariDataSource.class);
                    boolean isProd = "application-prod.yml".equals(profile);
                    assertEquals("AiEdi_HikariCP",pool.getPoolName());
                    assertEquals(isProd ? 4 : 2,pool.getMinimumIdle());
                    assertEquals(isProd ? 32 : 10,pool.getMaximumPoolSize());
                    assertEquals(60000,pool.getKeepaliveTime());
                    assertEquals(300000,pool.getMaxLifetime());
                    assertEquals(60000,pool.getIdleTimeout());
                    assertEquals(10000,pool.getConnectionTimeout());
                    assertEquals(3000,pool.getValidationTimeout());
                    assertNull(pool.getConnectionTestQuery());
                    assertTrue(pool.isAutoCommit());
                });
    }
}
