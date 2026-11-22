package com.yt.ai.domain.ai.model;

/**
 * AI 能力声明契约：任何 AI 能力必须同时声明无 AI 时的确定性兜底与校验闸门。
 */
public record AiCapabilitySpec(
        String id,
        String name,
        String featureFlag,
        String deterministicFallback,
        String verificationGate,
        boolean readOnly) {

    public AiCapabilitySpec {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("AI能力标识不能为空");
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("AI能力[" + id + "]名称不能为空");
        }
        if (featureFlag == null || featureFlag.isBlank()) {
            throw new IllegalArgumentException("AI能力[" + id + "]开关标识不能为空");
        }
        if (deterministicFallback == null || deterministicFallback.isBlank()) {
            throw new IllegalArgumentException("AI能力[" + id + "]必须声明确定性兜底方案（AI-optional约束）");
        }
        if (verificationGate == null || verificationGate.isBlank()) {
            throw new IllegalArgumentException("AI能力[" + id + "]必须声明确定性校验闸门");
        }
    }
}
