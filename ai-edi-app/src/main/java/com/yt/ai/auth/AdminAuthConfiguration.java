package com.yt.ai.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 仅在启用统一身份登录时装配 OA 客户端，未启用则完全不产生外部依赖。 */
@Configuration
public class AdminAuthConfiguration {

    @Bean
    public OaIdentityProvider oaIdentityProvider(ObjectMapper json, AdminAuthSettings settings) {
        return new OaAuthClient(json, settings.getOaBaseUrl(), settings.getConnectTimeoutMs(),
                settings.getReadTimeoutMs(), settings.isRecheckEnabled(), settings.getCryptKey());
    }
}
