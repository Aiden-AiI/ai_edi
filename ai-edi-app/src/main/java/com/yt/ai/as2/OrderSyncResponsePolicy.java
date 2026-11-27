package com.yt.ai.as2;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Interprets an order endpoint response without sending requests or updating state.
 * Incomplete responses remain uncertain; this policy never decides whether to retry.
 */
final class OrderSyncResponsePolicy {
    private static final int MAX_RESPONSE_BYTES = 65536;
    private static final int MAX_ERROR_CODE_CHARS = 128;
    private static final int MAX_ERROR_MESSAGE_CHARS = 512;

    private OrderSyncResponsePolicy() {
    }

    static Order850Runtime.Delivery evaluate(String successMode, int status, byte[] bytes,
                                            ObjectMapper mapper) {
        if ("HTTP_STATUS".equals(successMode) && bytes.length <= MAX_RESPONSE_BYTES && isHttpSuccess(status)) {
            return new Order850Runtime.Delivery(true,
                "内部接口HTTP " + status + "，符合节点成功规则", false, status,
                redactBody(new String(bytes, StandardCharsets.UTF_8)), false);
        }
        return evaluateBusinessResponse(status, bytes, mapper);
    }

    private static Order850Runtime.Delivery evaluateBusinessResponse(int status, byte[] bytes,
                                                                     ObjectMapper mapper) {
        boolean truncated = bytes.length > MAX_RESPONSE_BYTES;
        String rawBody = new String(Arrays.copyOf(bytes, Math.min(bytes.length, MAX_RESPONSE_BYTES)),
            StandardCharsets.UTF_8);
        String body = redactBody(rawBody);
        JsonNode result = parseResponse(rawBody, mapper);
        String errorSummary = summarizeErrors(result);

        if (truncated) {
            return new Order850Runtime.Delivery(false,
                "内部接口响应超过64KiB，需核对处理结果" + errorSummary, true, status, body, true);
        }
        if (!isHttpSuccess(status)) {
            return new Order850Runtime.Delivery(false,
                "内部接口HTTP状态 " + status + "，需核对处理结果" + errorSummary, true, status, body, false);
        }
        if (!hasBusinessConfirmationFields(result)) {
            return new Order850Runtime.Delivery(false,
                "内部接口响应格式不完整，需核对处理结果" + errorSummary, true, status, body, false);
        }

        boolean success = result.path("success").asBoolean() && "0".equals(result.path("errCode").asText());
        String detail = success ? "内部接口确认 success=true、errCode=0"
            : "内部接口未确认业务成功，请核对响应与订单" + errorSummary;
        return new Order850Runtime.Delivery(success, detail, false, status, body, false);
    }

    private static boolean isHttpSuccess(int status) {
        return status >= 200 && status < 300;
    }

    private static JsonNode parseResponse(String body, ObjectMapper mapper) {
        try {
            return mapper.readTree(body);
        } catch (JsonProcessingException ignored) {
            // A non-JSON response is classified as uncertain below, not as a delivery failure.
            return null;
        }
    }

    static String redactBody(String body) {
        if (body == null || body.isEmpty()) {
            return body;
        }
        return body
                .replaceAll("(?i)(\"(?:password|secret|token|access_token|api_key|authorization)\"\\s*:\\s*\")[^\"]*(\")", "$1[REDACTED]$2")
                .replaceAll("(?i)(Bearer\\s+)[A-Za-z0-9._~+/=-]+", "$1[REDACTED]");
    }

    private static boolean hasBusinessConfirmationFields(JsonNode result) {
        return result != null
            && result.isObject()
            && result.path("success").isBoolean()
            && result.hasNonNull("errCode")
            && result.path("errCode").isValueNode();
    }

    private static String summarizeErrors(JsonNode result) {
        if (result == null || !result.isObject()) {
            return "";
        }

        String code = limit(result.path("errCode").asText(""), MAX_ERROR_CODE_CHARS);
        String error = result.path("errMessage").asText("");
        if (error.isBlank()) {
            error = result.path("message").asText("");
        }

        String summary = "";
        if (!code.isBlank()) {
            summary += "；errCode=" + code;
        }
        if (!error.isBlank()) {
            summary += "；" + limit(error, MAX_ERROR_MESSAGE_CHARS);
        }
        return summary;
    }

    private static String limit(String value, int maxChars) {
        return value.substring(0, Math.min(value.length(), maxChars));
    }
}
