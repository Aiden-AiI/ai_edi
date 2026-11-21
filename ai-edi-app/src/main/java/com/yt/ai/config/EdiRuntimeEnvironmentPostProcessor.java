package com.yt.ai.config;

import java.io.IOException;
import java.util.LinkedHashMap;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.*;

/** Load persisted UI settings before any storage roots or worker pools are constructed. */
public final class EdiRuntimeEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {
    @Override public int getOrder() { return ConfigDataEnvironmentPostProcessor.ORDER + 1; }
    @Override public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        try {
            var values = EdiRuntimeConfiguration.read(EdiRuntimeConfiguration.file(environment));
            var external = EdiRuntimeConfiguration.externalKeys(environment);
            var properties = new LinkedHashMap<String, Object>();
            values.forEach((key, value) -> { if (!external.contains(key.toString())) properties.put(key.toString(), value); });
            // Existing EDI_* aliases also work when a profile omits its YAML placeholder.
            EdiRuntimeConfiguration.KEYS.forEach((key, alias) -> {
                if (external.contains(key) && environment.containsProperty(alias)) properties.put(key, environment.getProperty(alias));
            });
            var source = new MapPropertySource(EdiRuntimeConfiguration.SOURCE, properties);
            if (environment.getPropertySources().contains(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME))
                environment.getPropertySources().addAfter(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, source);
            else environment.getPropertySources().addFirst(source);
        } catch (IOException e) { throw new IllegalStateException("无法加载EDI运行设置", e); }
    }
}
