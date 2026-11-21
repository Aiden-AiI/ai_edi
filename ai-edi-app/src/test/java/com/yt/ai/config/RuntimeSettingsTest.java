package com.yt.ai.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.env.MockEnvironment;
import static org.junit.jupiter.api.Assertions.*;

class RuntimeSettingsTest {
    @Configuration(proxyBeanMethods=false)
    @EnableConfigurationProperties({As2Settings.class, OrderWorkerSettings.class, ThreadPoolConfigProperties.class})
    static class Binding {}
    private final ApplicationContextRunner context = new ApplicationContextRunner().withUserConfiguration(Binding.class);

    @Test void defaultsAndExistingKeysBindWithoutChanges() {
        context.run(c -> {
            assertNull(c.getStartupFailure());
            assertEquals("data/as2", c.getBean(As2Settings.class).getDataDir());
            assertEquals("", c.getBean(As2Settings.class).getKeystorePassword());
            assertFalse(c.getBean(As2Settings.class).isAllowEmptyCidr());
            assertFalse(c.getBean(As2Settings.class).isAllowUnsignedInbound());
            assertFalse(c.getBean(As2Settings.class).isAllowUnencryptedInbound());
            assertEquals(8, c.getBean(OrderWorkerSettings.class).getConcurrency().getGlobal());
            assertEquals(120000, c.getBean(OrderWorkerSettings.class).getLeaseMs());
            assertTrue(c.getBean(OrderWorkerSettings.class).isSchemaInitEnabled());
            assertTrue(c.getBean(OrderWorkerSettings.class).isSchemaGuardEnabled());
        });
        context.withPropertyValues("edi.as2.data-dir=custom/as2", "edi.as2.receive-concurrency=3",
                "edi.order850.concurrency.global=4", "edi.order850.concurrency.per-partner=3",
                "edi.order850.concurrency.queue-capacity=12", "edi.order850.lease-ms=150000").run(c -> {
            assertNull(c.getStartupFailure());
            assertEquals("custom/as2", c.getBean(As2Settings.class).getDataDir());
            assertEquals(3, c.getBean(As2Settings.class).getReceiveConcurrency());
            assertEquals(12, c.getBean(OrderWorkerSettings.class).getConcurrency().getQueueCapacity());
            assertEquals(150000, c.getBean(OrderWorkerSettings.class).getLeaseMs());
        });
    }

    @Test void malformedAndInconsistentSettingsFailAtStartup() {
        for (String property : new String[]{"edi.as2.data-dir=", "edi.as2.receive-concurrency=0",
                "edi.order850.concurrency.global=bad", "edi.order850.concurrency.per-partner=65",
                "edi.order850.lease-ms=1000", "thread.pool.executor.config.core-pool-size=bad",
                "thread.pool.executor.config.policy=Typo", "thread.pool.executor.config.max-pool-size=1"}) {
            context.withPropertyValues(property).run(c -> assertNotNull(c.getStartupFailure(), property));
        }
    }

    @Test void aiFallbackPrecedenceMatchesHistoricalEnvironment() {
        var env = new MockEnvironment().withProperty("spring.ai.openai.api-key", "spring-fixture")
                .withProperty("spring.ai.openai.chat.options.model", "spring-model");
        var settings = new AiEnvironmentSettings(env);
        assertEquals("spring-fixture", settings.apiKey());
        assertEquals("spring-model", settings.model());
        assertEquals("/v1/chat/completions", settings.completionsPath());
        env.withProperty("EDI_MAPPING_AI_API_KEY", "env-fixture").withProperty("EDI_MAPPING_AI_MODEL", "env-model");
        assertEquals("env-fixture", settings.apiKey());
        assertEquals("env-model", settings.model());
        env.withProperty("edi.mapping.ai.api-key", "edi-fixture").withProperty("edi.mapping.ai.model", "edi-model");
        assertEquals("edi-fixture", settings.apiKey());
        assertEquals("edi-model", settings.model());
    }
}
