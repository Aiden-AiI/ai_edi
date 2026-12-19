package com.yt.ai.config;

import com.yt.ai.domain.security.OutboundUrlGuard;
import jakarta.annotation.PostConstruct;
import java.util.Arrays;
import java.util.List;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 出站 SSRF 安全策略配置（同步注入领域层 {@link OutboundUrlGuard}）。
 */
@Data
@Component
@ConfigurationProperties(prefix = "edi.security.outbound")
public class OutboundSecuritySettings {

    /** 是否允许访问本机回环（dev 默认 true 便于本地联调，prod 强制默认 false）。 */
    private boolean allowLoopback = true;

    /** 保存配置时是否强制要求域名可解析（离线环境与单测默认 false）。 */
    private boolean requireDnsAtSave = false;

    /** 逗号分隔的允许出站内网主机名或后缀白名单（例如 .cht-group.net,oms.internal）。 */
    private String allowedHosts = "";

    /** 逗号分隔的允许出站内网 IP/CIDR 白名单（例如 10.20.0.0/16）。 */
    private String allowedCidrs = "";

    @PostConstruct
    public void apply() {
        OutboundUrlGuard.configure(new OutboundUrlGuard.Policy(
                allowLoopback,
                requireDnsAtSave,
                parseCsv(allowedHosts),
                parseCsv(allowedCidrs)));
    }

    private static List<String> parseCsv(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        return Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
    }
}
