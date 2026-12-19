package com.yt.ai.as2;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.order.model.Order850Models.Configuration;
import com.yt.ai.domain.order.model.Order850Models.Delivery;
import com.yt.ai.domain.order.model.Order850Models.HttpNode;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;

/**
 * Reusable bounded HTTP transport and response evaluation, independent of queue ownership.
 */
final class OrderHttpGateway {

    private final ObjectMapper json;

    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).followRedirects(HttpClient.Redirect.NEVER).build();

    OrderHttpGateway(ObjectMapper json) {
        this.json = json;
    }

    static HttpRequest httpRequest(HttpNode n, String secret, JsonNode body, String idempotency, ObjectMapper mapper) throws Exception {
        OrderConfigurationStore.validateHttp(n);
        if (!"NONE".equals(n.authType()) && (secret == null || secret.isBlank() || secret.length() > 4096
                || secret.chars().anyMatch(c -> c < 32 || c == 127)))
            throw new IllegalArgumentException("HTTP鉴权凭据缺失或格式无效");
        try {
        var builder = HttpRequest.newBuilder(URI.create(n.url())).timeout(Duration.ofMillis(n.timeoutMs())).header("Content-Type", "application/json").header("Idempotency-Key", idempotency);
        if (n.headers() != null)
            n.headers().forEach(builder::header);
        switch(n.authType()) {
            case "HEADER" ->
                builder.header(n.authHeader(), secret);
            case "BEARER" ->
                builder.header("Authorization", "Bearer " + secret);
            case "BASIC" ->
                builder.header("Authorization", "Basic " + Base64.getEncoder().encodeToString((n.username() + ":" + secret).getBytes(StandardCharsets.UTF_8)));
        }
        return builder.method(n.method(), HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(body))).build();
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("HTTP请求配置无效");
        }
    }

    Delivery postHttp(HttpNode n, String secret, JsonNode body, String idempotency) throws Exception {
        var req = httpRequest(n, secret, body, idempotency, json);
        com.yt.ai.domain.security.OutboundUrlGuard.validateBeforeConnect(req.uri(), true);
        var future = client.sendAsync(req, info -> new LimitedBody());
        try {
            var result = future.get(Order850DispatchTiming.responseWaitMs(n.timeoutMs()), TimeUnit.MILLISECONDS);
            return httpResponse(n, result.statusCode(), result.body(), json);
        } finally {
            if (!future.isDone())
                future.cancel(true);
        }
    }

    static Delivery httpResponse(HttpNode n, int status, byte[] body, ObjectMapper mapper) throws Exception {
        return OrderSyncResponsePolicy.evaluate(n.successMode(), status, body, mapper);
    }

    Delivery post(Configuration c, JsonNode body, String idempotencyKey) throws Exception {
        var request = httpRequest(new HttpNode(c.enabled(), false, c.endpoint(), "POST", "OBJECT", "HEADER", "token", "", null, Map.of(), Order850DispatchTiming.DEFAULT_HTTP_TIMEOUT_MS, "JSON_FIELDS"), c.token(), body, idempotencyKey, json);
        com.yt.ai.domain.security.OutboundUrlGuard.validateBeforeConnect(request.uri(), true);
        var future = client.sendAsync(request, info -> new LimitedBody());
        try {
            var response = future.get(Order850DispatchTiming.DEFAULT_HTTP_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            return response(response.statusCode(), response.body(), json);
        } finally {
            if (!future.isDone())
                future.cancel(true);
        }
    }

    static Delivery response(int status, byte[] bytes, ObjectMapper json) throws Exception {
        return OrderSyncResponsePolicy.evaluate("JSON_FIELDS", status, bytes, json);
    }

    static class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {

        private final CompletableFuture<byte[]> body = new CompletableFuture<>();

        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();

        private Flow.Subscription subscription;

        public CompletionStage<byte[]> getBody() {
            return body;
        }

        public void onSubscribe(Flow.Subscription s) {
            subscription = s;
            s.request(1);
        }

        public void onNext(List<ByteBuffer> buffers) {
            for (var buffer : buffers) {
                int n = Math.min(buffer.remaining(), 65537 - bytes.size());
                byte[] part = new byte[n];
                buffer.get(part);
                bytes.writeBytes(part);
                if (bytes.size() > 65536) {
                    subscription.cancel();
                    body.complete(bytes.toByteArray());
                    return;
                }
            }
            subscription.request(1);
        }

        public void onError(Throwable error) {
            body.completeExceptionally(error);
        }

        public void onComplete() {
            body.complete(bytes.toByteArray());
        }
    }
}
