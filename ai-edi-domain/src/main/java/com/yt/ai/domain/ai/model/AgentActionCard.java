package com.yt.ai.domain.ai.model;

/** AI 对话结构化跳转动作卡（所有动作卡仅允许跳转到校验通过的站内 SPA Hash 路由）。 */
public record AgentActionCard(
        String id,
        String type,
        String title,
        String summary,
        String actionLabel,
        String targetHash,
        String severity,
        String partnerCode,
        String docType,
        String targetId) {}
