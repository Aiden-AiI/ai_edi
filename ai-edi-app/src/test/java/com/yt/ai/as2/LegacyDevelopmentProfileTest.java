package com.yt.ai.as2;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;
import static org.junit.jupiter.api.Assertions.assertEquals;

class LegacyDevelopmentProfileTest {
    @Test void developmentProfileDoesNotOverrideTheSafeShadowDefault() {
        var yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application-dev.yml"));
        assertEquals("${EDI_SHADOW_ENABLED:false}", yaml.getObject().getProperty("edi.shadow.enabled"));
    }
}
