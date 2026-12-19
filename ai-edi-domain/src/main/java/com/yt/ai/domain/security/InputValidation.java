package com.yt.ai.domain.security;

/**
 * 轻量入口边界校验工具（零外部依赖，兼容离线构建环境）。
 */
public final class InputValidation {

    private InputValidation() {}

    public static String requireText(String value, String fieldName, int maxLength) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldName + "不能为空");
        }
        String trimmed = value.trim();
        if (trimmed.length() > maxLength) {
            throw new IllegalArgumentException(fieldName + "长度不能超过 " + maxLength + " 字符");
        }
        return trimmed;
    }

    public static String optionalText(String value, String fieldName, int maxLength) {
        if (value == null || value.isBlank()) {
            return "";
        }
        String trimmed = value.trim();
        if (trimmed.length() > maxLength) {
            throw new IllegalArgumentException(fieldName + "长度不能超过 " + maxLength + " 字符");
        }
        return trimmed;
    }

    public static void requireRange(int value, int min, int max, String fieldName) {
        if (value < min || value > max) {
            throw new IllegalArgumentException(fieldName + "须在 " + min + " 至 " + max + " 之间");
        }
    }

    public static void requireId(String value, String fieldName, int maxLength) {
        String clean = requireText(value, fieldName, maxLength);
        if (!clean.matches("[A-Za-z0-9._:@/-]+")) {
            throw new IllegalArgumentException(fieldName + "包含非法字符");
        }
    }
}
