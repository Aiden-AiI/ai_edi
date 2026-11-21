package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/** Response fixtures capture the existing contract before extracting its implementation. */
class OrderSyncResponsePolicyTest {
    private static final String CONFIRMED = "内部接口确认 success=true、errCode=0";
    private static final String REJECTED = "内部接口未确认业务成功，请核对响应与订单";
    private static final String INCOMPLETE = "内部接口响应格式不完整，需核对处理结果";
    private final ObjectMapper mapper = new ObjectMapper();

    @TempDir
    Path directory;

    static Stream<Arguments> responseCases() {
        return Stream.of(
            sample("string zero", "JSON_FIELDS", 200, "{\"success\":true,\"errCode\":\"0\"}", true, false, CONFIRMED),
            sample("numeric zero", "JSON_FIELDS", 200, "{\"success\":true,\"errCode\":0}", true, false, CONFIRMED),
            sample("accepted business response", "JSON_FIELDS", 202, "{\"success\":true,\"errCode\":\"0\"}", true, false, CONFIRMED),
            sample("upper 2xx boundary", "JSON_FIELDS", 299, "{\"success\":true,\"errCode\":\"0\"}", true, false, CONFIRMED),
            sample("false success", "JSON_FIELDS", 200, "{\"success\":false,\"errCode\":\"0\"}", false, false, REJECTED + "；errCode=0"),
            sample("business rejection", "JSON_FIELDS", 200, "{\"success\":true,\"errCode\":\"SKU_MISSING\",\"errMessage\":\"listing SKU missing\",\"message\":\"fallback\"}", false, false, REJECTED + "；errCode=SKU_MISSING；listing SKU missing"),
            sample("blank error fallback", "JSON_FIELDS", 200, "{\"success\":false,\"errCode\":1,\"errMessage\":\" \",\"message\":\"fallback\"}", false, false, REJECTED + "；errCode=1；fallback"),
            sample("null error fallback", "JSON_FIELDS", 200, "{\"success\":false,\"errCode\":\"1\",\"errMessage\":null,\"message\":\"fallback\"}", false, false, REJECTED + "；errCode=1；fallback"),
            sample("empty scalar code", "JSON_FIELDS", 200, "{\"success\":true,\"errCode\":\"\"}", false, false, REJECTED),
            sample("boolean scalar code", "JSON_FIELDS", 200, "{\"success\":true,\"errCode\":false}", false, false, REJECTED + "；errCode=false"),
            sample("decimal zero", "JSON_FIELDS", 200, "{\"success\":true,\"errCode\":0.0}", false, false, REJECTED + "；errCode=0.0"),
            sample("string success", "JSON_FIELDS", 200, "{\"success\":\"true\",\"errCode\":\"0\"}", false, true, INCOMPLETE + "；errCode=0"),
            sample("missing success", "JSON_FIELDS", 200, "{\"errCode\":\"0\"}", false, true, INCOMPLETE + "；errCode=0"),
            sample("missing code", "JSON_FIELDS", 200, "{\"success\":true}", false, true, INCOMPLETE),
            sample("null code", "JSON_FIELDS", 200, "{\"success\":true,\"errCode\":null}", false, true, INCOMPLETE),
            sample("object code", "JSON_FIELDS", 200, "{\"success\":true,\"errCode\":{}}", false, true, INCOMPLETE),
            sample("array code", "JSON_FIELDS", 200, "{\"success\":true,\"errCode\":[]}", false, true, INCOMPLETE),
            sample("empty object", "JSON_FIELDS", 200, "{}", false, true, INCOMPLETE),
            sample("array response", "JSON_FIELDS", 200, "[{\"success\":true,\"errCode\":\"0\"}]", false, true, INCOMPLETE),
            sample("null response", "JSON_FIELDS", 200, "null", false, true, INCOMPLETE),
            sample("scalar response", "JSON_FIELDS", 200, "\"ok\"", false, true, INCOMPLETE),
            sample("invalid JSON", "JSON_FIELDS", 200, "{", false, true, INCOMPLETE),
            sample("empty accepted body", "JSON_FIELDS", 202, "", false, true, INCOMPLETE),
            sample("empty no-content body", "JSON_FIELDS", 204, "", false, true, INCOMPLETE),
            sample("non-2xx overrides business success", "JSON_FIELDS", 500, "{\"success\":true,\"errCode\":\"0\"}", false, true, "内部接口HTTP状态 500，需核对处理结果；errCode=0"),
            sample("HTTP rejection includes error", "JSON_FIELDS", 400, "{\"success\":false,\"errCode\":\"BAD_REQUEST\",\"errMessage\":\"invalid order\"}", false, true, "内部接口HTTP状态 400，需核对处理结果；errCode=BAD_REQUEST；invalid order"),
            sample("below 2xx", "JSON_FIELDS", 199, "ok", false, true, "内部接口HTTP状态 199，需核对处理结果"),
            sample("redirect", "JSON_FIELDS", 300, "ok", false, true, "内部接口HTTP状态 300，需核对处理结果"),
            sample("HTTP rule accepts plain text", "HTTP_STATUS", 200, "ok", true, false, "内部接口HTTP 200，符合节点成功规则"),
            sample("HTTP rule accepts empty body", "HTTP_STATUS", 204, "", true, false, "内部接口HTTP 204，符合节点成功规则"),
            sample("HTTP rule ignores business fields", "HTTP_STATUS", 200, "{\"success\":false,\"errCode\":\"SKU_MISSING\"}", true, false, "内部接口HTTP 200，符合节点成功规则"),
            sample("HTTP rule non-2xx", "HTTP_STATUS", 500, "error", false, true, "内部接口HTTP状态 500，需核对处理结果"),
            sample("unknown rule uses JSON fields", "UNKNOWN", 200, "{}", false, true, INCOMPLETE),
            sample("null rule uses JSON fields", null, 200, "{}", false, true, INCOMPLETE)
        );
    }

    private static Arguments sample(String name, String mode, int status, String body,
                                    boolean success, boolean uncertain, String detail) {
        return Arguments.of(name, mode, status, body,
            new Order850Runtime.Delivery(success, detail, uncertain, status, body, false));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("responseCases")
    void preservesAllDeliveryFields(String name, String mode, int status, String body,
                                   Order850Runtime.Delivery expected) throws Exception {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        assertEquals(expected, OrderSyncResponsePolicy.evaluate(mode, status, bytes, mapper));
        assertEquals(expected, Order850Runtime.httpResponse(node(mode), status, bytes, mapper));
        if ("JSON_FIELDS".equals(mode)) {
            assertEquals(expected, Order850Runtime.response(status, bytes, mapper));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"JSON_FIELDS", "HTTP_STATUS"})
    void preservesResponseSizeBoundaryAndTruncationPrecedence(String mode) throws Exception {
        String success = "{\"success\":true,\"errCode\":\"0\"}";
        byte[] exact = (success + " ".repeat(65536 - success.length())).getBytes(StandardCharsets.UTF_8);
        String detail = "HTTP_STATUS".equals(mode) ? "内部接口HTTP 200，符合节点成功规则" : CONFIRMED;
        assertEquals(new Order850Runtime.Delivery(true, detail, false, 200,
            new String(exact, StandardCharsets.UTF_8), false),
            OrderSyncResponsePolicy.evaluate(mode, 200, exact, mapper));

        byte[] oversized = Arrays.copyOf(exact, 65537);
        oversized[65536] = ' ';
        for (int status : List.of(200, 500)) {
            assertEquals(new Order850Runtime.Delivery(false,
                "内部接口响应超过64KiB，需核对处理结果；errCode=0", true, status,
                new String(exact, StandardCharsets.UTF_8), true),
                OrderSyncResponsePolicy.evaluate(mode, status, oversized, mapper));
        }
    }

    @Test
    void truncatesBytesBeforeDecodingMultibyteResponse() throws Exception {
        byte[] oversized = ("a".repeat(65535) + "中").getBytes(StandardCharsets.UTF_8);
        assertEquals(new Order850Runtime.Delivery(false, "内部接口响应超过64KiB，需核对处理结果",
            true, 200, "a".repeat(65535) + "\uFFFD", true),
            OrderSyncResponsePolicy.evaluate("JSON_FIELDS", 200, oversized, mapper));
    }

    @Test
    void preservesErrorSummaryLimitsWithoutChangingStoredBody() throws Exception {
        String code = "C".repeat(129);
        String error = "错".repeat(513);
        String body = mapper.createObjectNode().put("success", false).put("errCode", code)
            .put("errMessage", error).toString();
        assertEquals(new Order850Runtime.Delivery(false,
            REJECTED + "；errCode=" + "C".repeat(128) + "；" + "错".repeat(512),
            false, 200, body, false), OrderSyncResponsePolicy.evaluate("JSON_FIELDS", 200, body.getBytes(StandardCharsets.UTF_8), mapper));
    }

    @ParameterizedTest
    @ValueSource(strings = {"JSON_FIELDS", "HTTP_STATUS"})
    void rechecksArchivedResponsesUsingConfiguredRuleWithoutResending(String mode) throws Exception {
        var harness = new Order850RuntimeTest();
        try {
            var runtime = harness.runtime(harness.partners(harness.partner()), mapper,
                directory.toString(), "test-long-keystore-password", (config, body, key) -> {
                    fail("Response reconciliation must not send another order");
                    return null;
                });
            runtime.configureHttp("TEST", node(mode));
            String id = "a".repeat(64);
            var job = new Order850Runtime.Job(id, "b".repeat(64), "TEST", "RECHECK",
                "T", "hash", mapper.createObjectNode(), "UNCONFIRMED", "pending", Instant.now().toString());
            harness.database.insertJob(job);
            harness.database.createAttempt("saved-response", "TEST", List.of(job), id, "hash");
            harness.database.finishAttempt("saved-response", "UNCONFIRMED", "pending");
            var store = new As2FileStore(directory, mapper);
            String response = "{\"success\":false,\"errCode\":\"SKU_MISSING\",\"errMessage\":\"listing SKU missing\"}";
            store.write("order850/responses/saved-response.json", snapshot(200, response, false));

            var decision = runtime.refreshResponse("TEST", id);
            assertEquals("HTTP_STATUS".equals(mode) ? "SYNCED" : "ERROR", decision.status());
            assertEquals("HTTP_STATUS".equals(mode) ? "内部接口HTTP 200，符合节点成功规则"
                : REJECTED + "；errCode=SKU_MISSING；listing SKU missing", decision.detail());
            assertEquals("RESPONSE_RECHECKED", harness.database.attempts("TEST", id).get(0).status());

            store.write("order850/responses/saved-response.json", snapshot(500, response, false));
            assertEquals("UNCONFIRMED", runtime.refreshResponse("TEST", id).status());

            store.write("order850/responses/saved-response.json", snapshot(200, response, true));
            assertEquals("响应已截断，不能重新判定",
                assertThrows(IllegalStateException.class, () -> runtime.refreshResponse("TEST", id)).getMessage());
            assertEquals("UNCONFIRMED", harness.database.job(id).status());
        } finally {
            harness.close();
        }
    }

    private static Order850Runtime.ResponseSnapshot snapshot(int status, String body, boolean truncated) {
        return new Order850Runtime.ResponseSnapshot("TEST", status, body, truncated, null, Instant.now().toString());
    }

    private static Order850Runtime.HttpNode node(String mode) {
        return new Order850Runtime.HttpNode(true, false, "https://example.com/orders", "POST",
            "OBJECT", "NONE", "", "", null, Map.of(), 15000, mode);
    }
}
