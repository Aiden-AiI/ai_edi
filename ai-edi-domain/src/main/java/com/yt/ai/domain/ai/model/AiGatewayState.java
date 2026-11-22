package com.yt.ai.domain.ai.model;

/** AI 网关运行状态（含熔断器与全局/预算关闭状态）。 */
public enum AiGatewayState {
    AI_ON,
    DEGRADED,
    HALF_OPEN,
    AI_OFF
}
