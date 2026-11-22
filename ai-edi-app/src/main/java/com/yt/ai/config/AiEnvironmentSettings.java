package com.yt.ai.config;

import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/** Central compatibility adapter for the historical EDI / Spring AI fallback chain. */
@Component
public class AiEnvironmentSettings {
    private final Environment environment;
    public AiEnvironmentSettings(Environment environment) { this.environment = environment; }
    public String explicitUrl() { return resolve("${edi.mapping.ai.url:${EDI_MAPPING_AI_URL:}}"); }
    public String baseUrl() { return resolve("${edi.ai.base-url:${EDI_AI_BASE_URL:${spring.ai.openai.base-url:https://apihub.agnes-ai.com}}}"); }
    public String completionsPath() { return resolve("${spring.ai.openai.chat.completions-path:/v1/chat/completions}"); }
    public String apiKey() { return resolve("${edi.mapping.ai.api-key:${EDI_MAPPING_AI_API_KEY:${spring.ai.openai.api-key:}}}"); }
    public String model() { return resolve("${edi.mapping.ai.model:${EDI_MAPPING_AI_MODEL:${spring.ai.openai.chat.options.model:agnes-2.5-flash}}}"); }
    private String resolve(String value) { return environment.resolveRequiredPlaceholders(value); }
}
