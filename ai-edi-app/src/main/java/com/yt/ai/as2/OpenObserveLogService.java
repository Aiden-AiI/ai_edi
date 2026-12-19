package com.yt.ai.as2;

import com.fasterxml.jackson.databind.*;
import com.yt.ai.domain.evidence.adapter.repository.IReadOnlyLogQuery;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import java.io.ByteArrayOutputStream;
import java.net.*;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class OpenObserveLogService {

    public record Config(int revision, boolean enabled, String baseUrl, String organization, String stream, String authType, String username, String secret, String messageField, String serviceField, String orderField, String traceField) {

        public Config(int revision, boolean enabled, String baseUrl, String organization, String stream, String authType, String username, String secret, String messageField, String serviceField, String orderField) {
            this(revision, enabled, baseUrl, organization, stream, authType, username, secret, messageField, serviceField, orderField, "trace");
        }
    }

    public record View(int revision, boolean enabled, String baseUrl, String organization, String stream, String authType, String username, boolean secretConfigured, String messageField, String serviceField, String orderField, String traceField) {
    }

    public record Evidence(String id, String timestamp, String service, String summary, String level, String trace, String sourceLink, String diagnostic) {

        public Evidence(String id, String timestamp, String service, String summary, String level, String trace, String sourceLink) {
            this(id, timestamp, service, summary, level, trace, sourceLink, "");
        }

        public Evidence(String id, String timestamp, String service, String summary, String level) {
            this(id, timestamp, service, summary, level, "", "");
        }
    }

    public record Result(String orderId, long start, long end, String status, String detail, List<Evidence> logs, String sourceLink, boolean truncated) {
    }

    private final AiEvidenceRepository store;

    private final AiSecretVault vault;

    private final ObjectMapper json;

    private final HttpClient client;

    private final IReadOnlyLogQuery queries;

    private final Semaphore slots = new Semaphore(2);

    @Autowired
    public OpenObserveLogService(AiEvidenceRepository store, AiSecretVault vault, ObjectMapper json, IReadOnlyLogQuery queries) {
        this(store, vault, json, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build(), queries);
    }

    OpenObserveLogService(AiEvidenceRepository store, AiSecretVault vault, ObjectMapper json, HttpClient client, IReadOnlyLogQuery queries) {
        this.store = store;
        this.vault = vault;
        this.json = json;
        this.client = client;
        this.queries = queries;
    }

    private Config config() {
        var c = store.get("CONNECTOR", "openobserve", Config.class);
        return c == null ? new Config(0, false, "https://test-openobserve.cht-group.net", "default", "cht_log_aws", "BASIC", "", "", "content", "service", "") : c;
    }

    public View view() {
        var c = config();
        return new View(c.revision(), c.enabled(), c.baseUrl(), c.organization(), c.stream(), c.authType(), c.username(), !c.secret().isBlank(), c.messageField(), c.serviceField(), c.orderField(), traceField(c));
    }

    public synchronized View save(Config c) {
        validate(c);
        var old = config();
        if (c.revision() != old.revision())
            throw new IllegalStateException("日志连接配置已变化，请刷新");
        boolean same = old.baseUrl().equals(c.baseUrl()) && old.authType().equals(c.authType()) && old.username().equals(c.username());
        String secret = c.secret() == null || c.secret().isBlank() ? same ? old.secret() : "" : vault.seal(c.secret());
        if (c.enabled() && secret.isBlank())
            throw new IllegalArgumentException("启用查询需要只读查询凭据");
        store.put("CONNECTOR", "openobserve", "", new Config(old.revision() + 1, c.enabled(), c.baseUrl().replaceAll("/+$", ""), c.organization(), c.stream(), c.authType(), c.username(), secret, c.messageField(), c.serviceField(), c.orderField(), traceField(c)));
        return view();
    }

    static void validate(Config c) {
        if (c == null)
            throw new IllegalArgumentException("连接配置为空");
        var u = URI.create(c.baseUrl());
        if (!"https".equals(u.getScheme()) || u.getHost() == null || u.getUserInfo() != null || u.getQuery() != null || u.getFragment() != null || !(u.getPath().isEmpty() || u.getPath().equals("/")))
            throw new IllegalArgumentException("日志地址须为HTTPS主机地址，不含路径或凭据");
        com.yt.ai.domain.security.OutboundUrlGuard.validateAtSave(c.baseUrl(), false);
        for (String x : List.of(c.organization(), c.stream(), c.messageField(), c.serviceField(), traceField(c))) if (!x.matches("[a-zA-Z_][a-zA-Z0-9_]{0,63}"))
            throw new IllegalArgumentException("组织、stream及字段名格式无效");
        if (c.orderField() != null && !c.orderField().isBlank() && !c.orderField().matches("[a-zA-Z_][a-zA-Z0-9_]{0,63}"))
            throw new IllegalArgumentException("订单字段名格式无效");
        if (!Set.of("BASIC", "BEARER").contains(c.authType()) || c.username() == null || c.username().length() > 128 || c.username().contains(":") || c.username().contains("\n"))
            throw new IllegalArgumentException("鉴权参数无效");
        if (c.secret() != null && (c.secret().length() > 4096 || c.secret().contains("\r") || c.secret().contains("\n")))
            throw new IllegalArgumentException("凭据格式无效");
    }

    String sql(Config c, String order) {
        return queries.byOrder(c.stream(),c.orderField(),order);
    }

    public Result search(String order, long start, long end) throws Exception {
        if (end < start || start < 0 || end - start > 31L * 86400000)
            throw new IllegalArgumentException("日志查询范围最多31天");
        var c = config();
        validate(c);
        String q = sql(c, order);
        String link = link(c, q, start, end);
        if (!c.enabled() || c.secret().isBlank())
            return new Result(order, start, end, "NOT_CONFIGURED", "请在AI配置的日志连接中启用OpenObserve并填写只读凭据", List.of(), link, false);
        if (!slots.tryAcquire())
            throw new IllegalStateException("日志查询并发已满，请稍后再试");
        try {
            var first = query(c, q, start, end);
            var logs = new ArrayList<Evidence>();
            var traces = new LinkedHashSet<String>();
            var seen = new HashSet<String>();
            append(c, first, logs, traces, seen, link);
            boolean truncated = first.path("total").asLong(logs.size()) > 100;
            boolean partial = false;
            for (String trace : traces.stream().limit(3).toList()) {
                String traceSql = queries.byTrace(c.stream(),traceField(c),trace);
                try {
                    var chain = query(c, traceSql, start, end);
                    append(c, chain, logs, new LinkedHashSet<>(), seen, link(c, traceSql, start, end));
                    truncated |= chain.path("total").asLong() > 100;
                } catch (Exception ex) {
                    if(Thread.currentThread().isInterrupted()) throw new InterruptedException();
                    partial = true;
                }
            }
            truncated |= logs.size() > 100 || traces.size() > 3;
            var bounded = List.copyOf(logs.subList(0, Math.min(100, logs.size())));
            return new Result(order, start, end, bounded.isEmpty() ? "NO_EVIDENCE" : partial ? "PARTIAL_EVIDENCE" : "EVIDENCE_FOUND", bounded.isEmpty() ? "未命中日志不代表同步成功；请核对时间范围及全文索引字段" : partial ? "订单日志已获取，部分trace链路查询失败；OMS结果待核对" : "已按订单号关联trace链路；日志作为核对证据，未改变HTTP同步状态", bounded, link, truncated);
        } finally {
            slots.release();
        }
    }

    private static String traceField(Config c) {
        return c.traceField() == null || c.traceField().isBlank() ? "trace" : c.traceField();
    }

    private static String link(Config c, String sql, long start, long end) {
        return c.baseUrl() + "/web/logs?stream_type=logs&stream=" + c.stream() + "&org_identifier=" + c.organization() + "&sql_mode=true&query=" + URLEncoder.encode(Base64.getEncoder().encodeToString(sql.getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8) + "&from=" + (start * 1000) + "&to=" + (end * 1000) + "&period=custom";
    }

    private JsonNode query(Config c, String sql, long start, long end) throws Exception {
        URI targetUri = URI.create(c.baseUrl() + "/api/" + c.organization() + "/_search");
        com.yt.ai.domain.security.OutboundUrlGuard.validateBeforeConnect(targetUri, false);
        String auth = c.authType().equals("BASIC") ? "Basic " + Base64.getEncoder().encodeToString((c.username() + ":" + vault.open(c.secret())).getBytes(StandardCharsets.UTF_8)) : "Bearer " + vault.open(c.secret());
        String body = json.writeValueAsString(Map.of("query", Map.of("sql", sql, "start_time", start * 1000, "end_time", end * 1000, "from", 0, "size", 100)));
        var req = HttpRequest.newBuilder(targetUri).timeout(Duration.ofSeconds(10)).header("Authorization", auth).header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build();
        var pending = client.sendAsync(req, info -> new LimitedBody(1024 * 1024));
        HttpResponse<byte[]> response;
        try {
            response = pending.get(12, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            throw ex;
        } catch (TimeoutException ex) {
            pending.cancel(true);
            throw new IllegalStateException("OpenObserve查询超时，OMS结果待核对");
        }
        if (response.statusCode() != 200)
            throw new IllegalStateException("OpenObserve HTTP " + response.statusCode() + "，请检查只读凭据、权限和查询字段");
        var parsed = json.readTree(response.body());
        if (parsed.path("error").isTextual())
            throw new IllegalStateException("OpenObserve查询失败，请核对索引字段");
        return parsed;
    }

    private void append(Config c, JsonNode parsed, List<Evidence> logs, Set<String> traces, Set<String> seen, String sourceLink) {
        for (var hit : parsed.path("hits")) {
            String text = hit.path(c.messageField()).asText("");
            if (text.isBlank())
                text = hit.path("content").asText(hit.path("message").asText(hit.path("log").asText("")));
            String trace = hit.path(traceField(c)).asText("");
            if (!trace.matches("[a-zA-Z0-9_-]{8,128}"))
                trace = "";
            if (!trace.isBlank())
                traces.add(trace);
            String key = hit.path("_timestamp").asText() + ":" + trace + ":" + As2FileStore.hash(text.getBytes(StandardCharsets.UTF_8));
            if (!seen.add(key))
                continue;
            long ts = hit.path("_timestamp").asLong(0) / 1000;
            String service = hit.path(c.serviceField()).asText("unknown");
            if (!service.matches("[a-zA-Z0-9_.-]{1,128}"))
                service = "unknown";
            String summary = AiLogSanitizer.diagnostic(text);
            if (text.contains("内部接口OMS同步失败"))
                summary = "发现内部接口OMS同步失败日志。\n" + summary;
            else if (text.toLowerCase(Locale.ROOT).contains("success") || text.contains("同步成功"))
                summary = "发现含成功文案的日志；需核对是否为最终业务阶段。";
            logs.add(new Evidence("log-" + logs.size(), ts == 0 ? "" : Instant.ofEpochMilli(ts).toString(), service, summary, IncidentAiService.safeStatus(hit.path("level").asText("UNKNOWN").toUpperCase(Locale.ROOT)), trace, sourceLink, AiLogSanitizer.diagnostic(text)));
        }
    }

    static class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {

        private final int limit;

        private final String overflowMessage;

        private final ByteArrayOutputStream body = new ByteArrayOutputStream();

        private final CompletableFuture<byte[]> result = new CompletableFuture<>();

        private Flow.Subscription subscription;

        LimitedBody(int limit) {
            this(limit, "日志响应超过1MiB，请缩小时间范围");
        }

        LimitedBody(int limit, String overflowMessage) {
            this.limit = limit;
            this.overflowMessage = overflowMessage;
        }

        public CompletionStage<byte[]> getBody() {
            return result;
        }

        public void onSubscribe(Flow.Subscription value) {
            subscription = value;
            value.request(1);
        }

        public void onNext(List<ByteBuffer> buffers) {
            for (var buffer : buffers) {
                if (buffer.remaining() > limit - body.size()) {
                    subscription.cancel();
                    result.completeExceptionally(new IllegalStateException(overflowMessage));
                    return;
                }
                byte[] part = new byte[buffer.remaining()];
                buffer.get(part);
                body.writeBytes(part);
            }
            subscription.request(1);
        }

        public void onError(Throwable error) {
            result.completeExceptionally(error);
        }

        public void onComplete() {
            result.complete(body.toByteArray());
        }
    }
}
