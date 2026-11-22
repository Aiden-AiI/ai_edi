package com.yt.ai.config;

import java.util.LinkedHashMap;
import java.util.Map;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** AI 治理配置：全局开关、统一超时、日预算与熔断参数。 */
@Data
@Component
@ConfigurationProperties(prefix = "edi.ai")
public class AiGovernanceSettings {

    /** AI 总开关；关闭后主链路与管理台全部工作于确定性规则模式。 */
    private boolean enabled = true;

    /** 可选环境变量覆盖的模型地址（用于测试/紧急切换到不可达或私有地址）。 */
    private String baseUrl = "";

    /** AI 网关单次请求硬超时（毫秒）。 */
    private int timeoutMs = 30000;

    /** 每日 Token 总预算（prompt + completion），<= 0 表示不限制。 */
    private long dailyTokenBudget = 2_000_000L;

    /** 熔断滑动窗口大小。 */
    private int circuitWindowSize = 5;

    /** 窗口内触发降级的失败次数阈值。 */
    private int circuitFailureThreshold = 3;

    /** 降级冷却秒数，到期后进入 HALF_OPEN 探测。 */
    private int circuitCooldownSeconds = 60;

    /** 网关同证据同模型响应缓存 TTL（秒），<= 0 禁用缓存。 */
    private long cacheTtlSeconds = 900;

    /** 能力级开关覆盖，如 capabilities.incidentAnalysis=false。 */
    private Map<String, Boolean> capabilities = new LinkedHashMap<>();

    public boolean capabilityEnabled(String flag) {
        if (!enabled) return false;
        if (flag == null || flag.isBlank()) return true;
        Boolean override = capabilities.get(flag);
        return override == null || override;
    }
}
