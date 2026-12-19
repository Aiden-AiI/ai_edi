package com.yt.ai.ops;

import com.yt.ai.as2.As2Runtime;
import com.yt.ai.domain.alert.model.AlertModels.AlertCategory;
import com.yt.ai.domain.alert.model.AlertModels.AlertMessage;
import com.yt.ai.domain.alert.model.AlertModels.AlertSeverity;
import com.yt.ai.domain.as2.adapter.repository.IAs2AsyncMdnRepository;
import com.yt.ai.domain.as2.model.As2AsyncMdnModels.MdnOutboxLease;
import com.yt.ai.domain.as2.model.As2AsyncMdnModels.MdnOutboxTask;
import com.yt.ai.domain.as2.model.As2AsyncMdnModels.PendingAsyncMdn;
import com.yt.ai.domain.as2.service.As2CallbackUrlPolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * 异步 MDN 超时巡检与入站异步 MDN 回调可靠投递协调器。
 *
 * <ul>
 *   <li>扫描超时的出站 {@code WAITING_MDN} 记录，流转为 {@code MDN_TIMEOUT} 并联动异常中心与钉钉告警（严禁自动重发）。</li>
 *   <li>消费入站 {@code edi_as2_mdn_outbox}，再次校验防 SSRF 白名单并禁用 HTTP 重定向后向伙伴异步投递 MDN。</li>
 * </ul>
 */
@Slf4j
@Service
public class As2AsyncMdnCoordinator {

    private static final Set<String> RESTRICTED_HTTP_HEADERS =
            Set.of("content-length", "connection", "host", "expect", "upgrade", "transfer-encoding");

    private final IAs2AsyncMdnRepository repository;
    private final As2Runtime as2Runtime;
    private final ExceptionHubService exceptionHub;
    private final AlertDispatchService alerts;
    private final HttpClient httpClient;
    private final Clock clock;

    @Autowired
    public As2AsyncMdnCoordinator(
            IAs2AsyncMdnRepository repository,
            As2Runtime as2Runtime,
            ExceptionHubService exceptionHub,
            AlertDispatchService alerts) {
        this(
                repository,
                as2Runtime,
                exceptionHub,
                alerts,
                HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(10))
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build(),
                Clock.systemUTC());
    }

    public As2AsyncMdnCoordinator(
            IAs2AsyncMdnRepository repository,
            As2Runtime as2Runtime,
            ExceptionHubService exceptionHub,
            AlertDispatchService alerts,
            HttpClient httpClient,
            Clock clock) {
        if (httpClient != null && httpClient.followRedirects() != HttpClient.Redirect.NEVER) {
            throw new IllegalArgumentException("Async MDN HttpClient must enforce Redirect.NEVER");
        }
        this.repository = repository;
        this.as2Runtime = as2Runtime;
        this.exceptionHub = exceptionHub;
        this.alerts = alerts;
        this.httpClient = httpClient;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${edi.as2.async-mdn-scan-ms:15000}")
    public int scanExpiredWaitingMdns() {
        long now = clock.millis();
        List<PendingAsyncMdn> expired = repository.findExpiredWaiting(now, 50);
        int count = 0;
        for (PendingAsyncMdn item : expired) {
            if (as2Runtime.expireWaitingAsyncMdn(item, now)) {
                count++;
                if (alerts != null) {
                    alerts.dispatch(new AlertMessage(
                            AlertCategory.SLA,
                            AlertSeverity.CRITICAL,
                            item.partnerCode(),
                            item.docType(),
                            "AS2_ASYNC_MDN_TIMEOUT",
                            "AS2 异步 MDN 超时未回执（" + item.partnerCode() + "）",
                            "单据类型：" + item.docType() + "\nMessage-ID：" + item.messageId()
                                    + "\n事件ID：" + item.eventId() + "\n处置建议：送达状态不明，请先联系伙伴核实后再人工处置，严禁盲目重发。",
                            "ASYNC_MDN_TIMEOUT:" + item.id(),
                            "#/exceptions"));
                }
            }
        }
        return count;
    }

    private static final String WORKER_OWNER = java.util.UUID.randomUUID().toString();

    @Scheduled(fixedDelayString = "${edi.as2.mdn-outbox-poll-ms:5000}")
    public int deliverOutboundAsyncMdns() {
        List<MdnOutboxTask> due = repository.findDueOutbox(clock.millis(), 25);
        int delivered = 0;
        for (MdnOutboxTask task : due) {
            long iterNow = clock.millis();
            String attemptOwner = WORKER_OWNER + ":" + java.util.UUID.randomUUID().toString().substring(0, 8);
            var lease = repository.claimOutboxWithLease(task.id(), attemptOwner, iterNow, iterNow + 60_000L);
            if (lease.isEmpty()) {
                continue;
            }
            if (deliverSingle(task, lease.get(), iterNow)) {
                delivered++;
            }
        }
        return delivered;
    }

    private boolean deliverSingle(MdnOutboxTask task, MdnOutboxLease lease, long now) {
        int nextAttemptCount = task.attempts() + 1;
        try {
            As2Runtime.Policy policy = as2Runtime.policy(task.partnerCode());
            URI target = As2CallbackUrlPolicy.validateAllowedCallback(
                    task.callbackUrl(), policy == null ? List.of() : policy.allowedAsyncMdnUrls());
            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder(target)
                    .timeout(Duration.ofSeconds(20))
                    .POST(HttpRequest.BodyPublishers.ofByteArray(task.body()));
            if (task.headers() != null) {
                task.headers().forEach((name, values) -> {
                    if (name == null || RESTRICTED_HTTP_HEADERS.contains(name.toLowerCase(Locale.ROOT))) {
                        return;
                    }
                    if (values != null) {
                        for (String val : values) {
                            if (val != null) {
                                reqBuilder.header(name, val);
                            }
                        }
                    }
                });
            }
            HttpResponse<Void> resp = httpClient.send(reqBuilder.build(), HttpResponse.BodyHandlers.discarding());
            int status = resp.statusCode();
            if (status >= 200 && status < 300) {
                if (!repository.completeOutboxSentOwned(lease, status, clock.millis())) {
                    log.warn("EDI_LEASE_FENCE_MISMATCH stage=as2-mdn-outbox task={} owner={} generation={} httpStatus={}",
                            lease.id(), lease.owner(), lease.generation(), status);
                    return false;
                }
                as2Runtime.recordDeliveredOutboundAsyncMdn(task, status);
                return true;
            }
            handleOutboxError(task, lease, nextAttemptCount, status, "伙伴异步MDN回调返回 HTTP " + status, now);
            return false;
        } catch (Exception ex) {
            String msg = Objects.toString(ex.getMessage(), ex.getClass().getSimpleName());
            log.warn("投递入站异步MDN失败 partner={} event={} attempt={}: {}", task.partnerCode(), task.eventId(), nextAttemptCount, msg);
            handleOutboxError(task, lease, nextAttemptCount, null, msg, now);
            return false;
        }
    }

    private void handleOutboxError(
            MdnOutboxTask task, MdnOutboxLease lease, int attempts, Integer httpStatus, String error, long now) {
        long backoffMs = Math.min(300_000L, (1L << Math.min(6, attempts)) * 5_000L);
        if (!repository.failOutboxAttemptOwned(
                lease, attempts, task.maxAttempts(), httpStatus, error, now + backoffMs, clock.millis())) {
            log.warn("EDI_LEASE_FENCE_MISMATCH stage=as2-mdn-outbox-fail task={} owner={} generation={} httpStatus={}",
                    lease.id(), lease.owner(), lease.generation(), httpStatus);
            return;
        }
        boolean explicitClientReject = httpStatus != null && httpStatus >= 400 && httpStatus < 500;
        if ((explicitClientReject || attempts >= task.maxAttempts()) && exceptionHub != null) {
            exceptionHub.recordFailure(
                    task.partnerCode(),
                    "AS2",
                    "AS2_TX",
                    task.eventId(),
                    "",
                    "AS2_MDN_TIMEOUT",
                    explicitClientReject
                            ? "伙伴异步MDN回调明确拒收（已停止重试）: " + error
                            : "向伙伴异步回推MDN连续失败已达上限: " + error);
        }
    }
}
