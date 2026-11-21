package com.yt.ai.api.dto;

/** Stable JSON fields for the existing partner management API. */
public record PartnerRuleDto(
        String docType,
        String ruleKey,
        String ruleValue,
        String remark) {}
