package com.yt.ai.inventory846;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.as2.As2Runtime;
import com.yt.ai.domain.inventory846.adapter.repository.IInventory846Repository;
import com.yt.ai.domain.inventory846.adapter.repository.IInventory846Repository.*;
import com.yt.ai.domain.inventory846.service.*;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.domain.translation.model.valobj.X12Interchange;
import com.yt.ai.domain.translation.service.ITranslationService;
import com.yt.ai.domain.translation.service.OutboundDocumentPolicy;
import com.yt.ai.domain.workflow.adapter.repository.IWorkflowRepository;
import com.yt.ai.infrastructure.storage.Inventory846Files;
import com.yt.ai.workflow.WorkflowPortArchive;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.io.*;
import java.time.Clock;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Slf4j
@Service
public class Inventory846Service implements com.yt.ai.config.GracefulExecutors.Participant {

    private static final long LEASE_DURATION_MS = 90_000L;
    private static final long LEASE_RENEW_INTERVAL_MS = 30_000L;
    /** 防止挂死工作线程无限续租阻塞全局队列：单次任务最长续租墙钟上限 30 分钟。 */
    private static final long MAX_TOTAL_LEASE_MS = 30L * 60_000L;

    public record Snapshot(
            Inventory846Profile profile,
            X12Interchange envelope,
            WorkflowPortArchive.Context context,
            String date,
            boolean autoSend) {}

    private final IInventory846Repository repository;
    private final Inventory846Files files;
    private final PartnerConfigurationService partners;
    private final ITranslationService translation;
    private final IWorkflowRepository workflows;
    private final WorkflowPortArchive archive;
    private final As2Runtime as2;
    private final ObjectMapper json;
    private final long maxBytes;
    private final Inventory846ReceivePersistence receivePersistence;
    private volatile com.yt.ai.ops.ExceptionHubService exceptionHub;
    private volatile Inventory846GateService gateService;
    private volatile org.springframework.beans.factory.ObjectProvider<Inventory846GateService> gateServiceProvider;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void attachExceptionHub(com.yt.ai.ops.ExceptionHubService hub) {
        this.exceptionHub = hub;
    }

    void attachGateService(Inventory846GateService gateService) {
        this.gateService = gateService;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void attachGateServiceProvider(
            org.springframework.beans.factory.ObjectProvider<Inventory846GateService> provider) {
        this.gateServiceProvider = provider;
    }

    private void reportFailure(String partner, String stage, String refId, String statusOrCode, String detail) {
        var hub = this.exceptionHub;
        if (hub == null) return;
        try {
            hub.recordFailure(partner, "846", stage, refId, "", statusOrCode, detail);
        } catch (Exception ignored) {}
    }

    private void notifyReplayOutcome(String partner, String jobId, boolean succeeded, String detail) {
        var hub = this.exceptionHub;
        if (hub == null || partner == null || jobId == null) return;
        try {
            hub.recordReplayDeliveryOutcome(partner, "INVENTORY_846", jobId, succeeded, detail);
        } catch (Exception ignored) {}
    }

    private final Clock clock = Clock.systemUTC();
    private final Semaphore uploads = new Semaphore(2);
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "inv846-worker");
        t.setDaemon(true);
        return t;
    });
    private final ScheduledExecutorService leaseRenewer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "inv846-lease-renewer");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean busy = new AtomicBoolean();
    private volatile com.yt.ai.as2.Order850Database orderQueue;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void attachOrderQueue(com.yt.ai.as2.Order850Database orderQueue) {
        this.orderQueue = orderQueue;
    }

    public Inventory846Service(
            IInventory846Repository repository,
            Inventory846Files files,
            PartnerConfigurationService partners,
            ITranslationService translation,
            IWorkflowRepository workflows,
            WorkflowPortArchive archive,
            As2Runtime as2,
            ObjectMapper json,
            Inventory846ReceivePersistence receivePersistence,
            @Value("${edi.inventory846.max-upload-bytes:268435456}") long maxBytes) {
        this.repository = repository;
        this.files = files;
        this.partners = partners;
        this.translation = translation;
        this.workflows = workflows;
        this.archive = archive;
        this.as2 = as2;
        this.json = json;
        this.receivePersistence = receivePersistence;
        this.maxBytes = maxBytes;
        if (maxBytes < 1 || maxBytes > 512L * 1024 * 1024)
            throw new IllegalArgumentException("846上传上限须为1字节至512MiB");
    }

    @PostConstruct
    void recover() {
        // 租约感知恢复：仅回收无租约或租约已过期的滞留任务，绝不误杀存活兄弟节点任务
        recoverExpiredLeases();
        if (as2 != null) {
            as2.registerUpstreamListener((partnerCode, eventId, verified, targetJobStatus, detail) -> {
                var job = repository.forEvent(partnerCode, eventId);
                if (job != null && repository.completeAsyncMdn(partnerCode, eventId, targetJobStatus, detail)) {
                    notifyReplayOutcome(partnerCode, job.id(), verified, detail);
                }
            });
        }
    }

    @Scheduled(fixedDelay = 30_000)
    void recoverExpiredLeases() {
        for (var expired : repository.recoverAndReport(clock.millis())) {
            if ("SENDING".equals(expired.fromStatus())) {
                String msg = "846 发送租约过期，送达不明(UNCONFIRMED)；禁止自动重发";
                reportFailure(expired.partner(), "INVENTORY_846", expired.id(), "UNCONFIRMED", msg);
                notifyReplayOutcome(expired.partner(), expired.id(), false, msg);
            }
        }
    }

    @Override
    public List<com.yt.ai.config.GracefulExecutors.Pool> managedExecutors() {
        return List.of(
                com.yt.ai.config.GracefulExecutors.primary("inventory846-worker", worker),
                com.yt.ai.config.GracefulExecutors.postDrain("inventory846-lease-renewer", leaseRenewer));
    }

    @PreDestroy
    void close() {
        // 先排空在途 846 业务任务（保持租约续期心跳存活），待任务结束后再停租约续期线程
        com.yt.ai.config.GracefulExecutors.shutdown(worker, "inventory846-worker", 30);
        com.yt.ai.config.GracefulExecutors.shutdown(leaseRenewer, "inventory846-lease-renewer", 2);
    }

    public long maxBytes() {
        return maxBytes;
    }

    public Configuration configuration(String partner) {
        partners.get(partner);
        return repository.configuration(partner);
    }

    public void attach(String partner) {
        partners.get(partner);
        repository.attach(partner);
    }

    public Configuration configure(
            String partner,
            int revision,
            boolean enabled,
            boolean webhook,
            boolean auto,
            Inventory846Profile profile) {
        var old = configuration(partner);
        if (!old.installed()) throw new IllegalArgumentException("请先发布846工作流");
        var next = new Configuration(true, enabled, revision + 1, webhook, auto, profile);
        if (!repository.configure(partner, revision, next))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "846配置版本已变化，请刷新");
        return next;
    }

    private void requireEnabled(String partner) {
        receivePersistence.requireEnabled(partner);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Job receive(
            String partner,
            String filename,
            String key,
            String expectedHash,
            long contentLength,
            InputStream input)
            throws Exception {
        // NOT_SUPPORTED may still enable Spring synchronization. Keep preliminary
        // JDBC checks in a completed short transaction so no connection stays bound during upload.
        receivePersistence.verifyEnabled(partner);
        if (filename == null || !filename.matches("[A-Za-z0-9_-][A-Za-z0-9_.-]{0,75}\\.csv"))
            throw new IllegalArgumentException("X-File-Name须为不含路径的ASCII CSV文件名，最多80字符");
        if (key == null || !key.matches("[A-Za-z0-9_-]{8,128}"))
            throw new IllegalArgumentException("必须填写8至128字符的Idempotency-Key；重试使用同一个值");
        if (expectedHash != null && !expectedHash.matches("[a-fA-F0-9]{64}"))
            throw new IllegalArgumentException("X-Content-SHA256须为64位SHA-256");
        if (contentLength > maxBytes)
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "CSV超过上传上限");
        if (!uploads.tryAcquire())
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "上传并发已满，请稍后以同一幂等键重试");
        try (var upload = new PendingUpload()) {
            if (files.usableSpace()
                    < Math.max(
                            512L * 1024 * 1024,
                            (contentLength < 0 ? maxBytes : contentLength) * 20))
                throw new ResponseStatusException(
                        HttpStatus.INSUFFICIENT_STORAGE, "磁盘空间不足以接收并转换完整库存文件");
            String id = UUID.randomUUID().toString();
            var csv = files.receive(partner, id, filename, input, maxBytes);
            upload.artifact = csv;
            if (contentLength >= 0 && csv.bytes() != contentLength)
                throw new IllegalArgumentException("请求文件长度不完整");
            if (expectedHash != null && !csv.sha256().equalsIgnoreCase(expectedHash))
                throw new IllegalArgumentException("文件SHA-256不匹配，未创建任务");
            Job job = receivePersistence.persistReceived(partner, filename, key, id, csv);
            // Transfer file ownership only after the short transaction has committed.
            // Duplicates and failed commits keep csv for compensating cleanup below.
            if (job.id().equals(id)) upload.artifact = null;
            return job;
        } catch (Inventory846Files.FileLimitException e) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "CSV超过上传上限", e);
        }
    }

    /** Ownership is transferred only after the persistence proxy has committed successfully. */
    private final class PendingUpload implements AutoCloseable {
        private Artifact artifact;

        @Override
        public void close() throws IOException {
            try {
                if (artifact != null) files.delete(artifact);
            } finally {
                uploads.release();
            }
        }
    }

    public Job get(String p, String id) {
        partners.get(p);
        return repository.get(p, id);
    }

    public Page page(String p, String search, int page, int size) {
        return page(p, search, page, size, null);
    }

    public Page page(String p, String search, int page, int size, java.util.Set<String> allowedPartners) {
        if (p != null && !p.isBlank()) partners.get(p);
        if (page < 1 || page > 100000 || size < 1 || size > 100 || search.length() > 128)
            throw new IllegalArgumentException("库存分页参数无效");
        return repository.page(p == null ? "" : p, search, page, size, allowedPartners);
    }

    public Job queue(String p, String id, boolean confirmed) {
        requireEnabled(p);
        var job = get(p, id);
        if (!confirmed || !Set.of("READY", "SEND_FAILED").contains(job.status()))
            throw new IllegalArgumentException("仅待发送或确认未发送的846可人工确认发送；送达不明禁止直接重发");
        verifyEnvelope(p, snapshot(job));
        if (!repository.transition(id, job.status(), "QUEUED", job.items(), "已人工确认发送完整846", null))
            throw new IllegalArgumentException("库存状态已变化");
        return get(p, id);
    }

    public Job releaseBlockedJob(String p, String id, String actor, String reason) {
        requireEnabled(p);
        var job = get(p, id);
        if (!"BLOCKED".equals(job.status()))
            throw new IllegalStateException("仅处于 BLOCKED 状态的846任务可执行审批放行");
        verifyEnvelope(p, snapshot(job));
        String detail = "人工审批放行（" + actor + "）：" + reason;
        if (detail.length() > 900) detail = detail.substring(0, 900);
        if (!repository.transition(id, "BLOCKED", "QUEUED", job.items(), detail, null))
            throw new IllegalStateException("846任务状态已并发变化，请刷新");
        return get(p, id);
    }

    public Job rejectBlockedJob(String p, String id, String actor, String reason) {
        var job = get(p, id);
        if (!"BLOCKED".equals(job.status()))
            throw new IllegalStateException("仅处于 BLOCKED 状态的846任务可执行审批拒绝");
        String detail = "人工审批拒绝发送（" + actor + "）：" + reason;
        if (detail.length() > 900) detail = detail.substring(0, 900);
        if (!repository.transition(id, "BLOCKED", "REJECTED", job.items(), detail, null))
            throw new IllegalStateException("846任务状态已并发变化，请刷新");
        return get(p, id);
    }

    public Artifact artifact(String p, String id, String stage) {
        get(p, id);
        if (!Set.of("CSV", "XML", "MODEL", "X12").contains(stage))
            throw new IllegalArgumentException("文件阶段无效");
        var a = repository.artifact(p, id, stage);
        if (a == null) throw new NoSuchElementException("该阶段文件尚未生成");
        return a;
    }

    private Snapshot snapshot(Job j) {
        try {
            return json.readValue(j.snapshot(), Snapshot.class);
        } catch (Exception e) {
            throw new IllegalStateException("846执行快照无法读取", e);
        }
    }

    @Scheduled(fixedDelay = 2000)
    public void poll() {
        if (!busy.compareAndSet(false, true)) return;
        try {
            var jobs = repository.pending();
            if (jobs.isEmpty()) {
                busy.set(false);
                return;
            }
            worker.submit(
                    () -> {
                        try {
                            for (Job candidate : jobs) {
                                if (process(candidate)) {
                                    break;
                                }
                            }
                        } finally {
                            busy.set(false);
                        }
                    });
        } catch (RuntimeException e) {
            busy.set(false);
            throw e;
        }
    }

    private ScheduledFuture<?> startLeaseHeartbeat(String jobId, String owner, long fencingToken, long claimedAt) {
        long hardDeadline = claimedAt + MAX_TOTAL_LEASE_MS;
        return leaseRenewer.scheduleAtFixedRate(
                () -> {
                    try {
                        long now = clock.millis();
                        if (now >= hardDeadline) {
                            log.warn("846 任务已达最长续租上限(30m)，停止续期等待租约回收 job={} owner={} token={}",
                                    jobId, owner, fencingToken);
                            return;
                        }
                        boolean renewed = repository.renewLease(
                                jobId, owner, fencingToken, now, now + LEASE_DURATION_MS);
                        if (!renewed) {
                            log.warn("846 租约心跳续期未命中（任务已终态或租约易主） job={} owner={} token={}",
                                    jobId, owner, fencingToken);
                        }
                    } catch (Exception ex) {
                        log.warn("846 租约心跳续期异常 job={} owner={} token={}: {}",
                                jobId, owner, fencingToken, ex.getMessage());
                    }
                },
                LEASE_RENEW_INTERVAL_MS,
                LEASE_RENEW_INTERVAL_MS,
                TimeUnit.MILLISECONDS);
    }

    private boolean process(Job job) {
        if (job.status().equals("QUEUED")) {
            return send(job);
        }
        String jobOwner = "inv846-" + UUID.randomUUID();
        long now = clock.millis();
        OptionalLong tokenOpt = repository.claimWithLease(
                job.id(),
                "RECEIVED",
                "PROCESSING",
                jobOwner,
                now,
                now + LEASE_DURATION_MS,
                0,
                "CSV→XML→MAP→X12正在转换",
                null);
        if (tokenOpt.isEmpty()) {
            return false;
        }
        long fencingToken = tokenOpt.getAsLong();
        ScheduledFuture<?> heartbeat = startLeaseHeartbeat(job.id(), jobOwner, fencingToken, now);
        try {
            var snapshot = snapshot(job);
            var context = snapshot.context();
            var csv = artifact(job.partner(), job.id(), "CSV");
            long[] count = {0};
            archive.captureFile(context, "CSV", "INPUT", "file", "CSV", "RECEIVED", csv);
            var xml =
                    files.generate(
                            job.partner(),
                            job.id(),
                            "XML",
                            job.filename() + ".xml",
                            Inventory846Files.MAX_OUTPUT,
                            out -> {
                                try (var input = files.open(csv)) {
                                    count[0] =
                                            Inventory846Converter.csvToXml(
                                                    input, out, snapshot.profile());
                                }
                            });
            files.save(xml);
            archive.captureFile(context, "CSV", "OUTPUT", "file", "XML", "SUCCESS", xml);
            archive.captureFile(context, "MAP", "INPUT", "file", "XML", "RECEIVED", xml);
            var model =
                    files.generate(
                            job.partner(),
                            job.id(),
                            "MODEL",
                            job.filename() + ".model.xml",
                            Inventory846Files.MAX_OUTPUT,
                            out -> {
                                try (var input = files.open(xml)) {
                                    long items =
                                            Inventory846Converter.mapToBusinessXml(
                                                    input,
                                                    out,
                                                    snapshot.profile(),
                                                    job.filename()
                                                            .substring(
                                                                    0, job.filename().length() - 4),
                                                    LocalDate.parse(snapshot.date()));
                                    if (items != count[0])
                                        throw new IllegalStateException("CSV和MAP商品数不一致");
                                }
                            });
            files.save(model);
            archive.captureFile(context, "MAP", "OUTPUT", "file", "XML", "SUCCESS", model);
            archive.captureFile(context, "X12", "INPUT", "file", "XML", "RECEIVED", model);
            var x12 =
                    files.generate(
                            job.partner(),
                            job.id(),
                            "X12",
                            job.filename().substring(0, job.filename().length() - 4) + ".x12",
                            Inventory846Files.MAX_OUTPUT,
                            out -> {
                                try (var input = files.open(model)) {
                                    translation.writeBusinessXml(snapshot.envelope(), input, out);
                                }
                            });
            try (var input = files.open(x12)) {
                if (!translation.validate(input).isEmpty())
                    throw new IllegalArgumentException("846 X12交换头、控制号或段数校验失败");
            }
            files.save(x12);
            archive.captureFile(context, "X12", "OUTPUT", "file", "X12", "GENERATED", x12);
            var metrics = Inventory846Converter.consumeLastMetrics();
            if (metrics == null) {
                metrics = new Inventory846Converter.ConversionMetrics(count[0], count[0], 0L, 0.0);
            }
            var targetStatus = snapshot.autoSend() ? "QUEUED" : "READY";
            var detail = "完整846已生成，共" + count[0] + "件商品；尚未发送";
            var provider = this.gateServiceProvider;
            var gate = gateService != null ? gateService : (provider == null ? null : provider.getIfAvailable());
            if (gate != null) {
                var evaluation = gate.evaluateBatch(job, metrics);
                if (evaluation.status()
                        == com.yt.ai.domain.inventory846.model.Inventory846GateModels.GateStatus
                                .BLOCKED) {
                    String blockedDetail =
                            "846质量闸门已阻断发送："
                                    + Inventory846GatePolicy.summarizeViolations(
                                            evaluation.violations());
                    if (blockedDetail.length() > 900) {
                        blockedDetail = blockedDetail.substring(0, 900);
                    }
                    if (!repository.finishOwned(
                            job.id(), jobOwner, fencingToken, "PROCESSING", "BLOCKED", count[0], blockedDetail, null)) {
                        log.warn("846 转换租约已失活，放弃写入 BLOCKED job={} owner={} token={}", job.id(), jobOwner, fencingToken);
                    }
                    return true;
                }
                if (evaluation.status()
                        == com.yt.ai.domain.inventory846.model.Inventory846GateModels.GateStatus
                                .WARNED) {
                    detail =
                            "质量闸门预警（WARN_ONLY，共"
                                    + count[0]
                                    + "件SKU）："
                                    + Inventory846GatePolicy.summarizeViolations(
                                            evaluation.violations());
                    if (detail.length() > 900) {
                        detail = detail.substring(0, 900);
                    }
                }
            }
            if (!repository.finishOwned(
                    job.id(),
                    jobOwner,
                    fencingToken,
                    "PROCESSING",
                    targetStatus,
                    count[0],
                    detail,
                    null)) {
                log.warn("846 转换租约已失活，放弃写入 {} job={} owner={} token={}", targetStatus, job.id(), jobOwner, fencingToken);
            }
        } catch (Exception e) {
            log.error("846 conversion failed job={}", job.id(), e);
            if (repository.finishOwned(
                    job.id(), jobOwner, fencingToken, "PROCESSING", "ERROR", 0, safeError(e), null)) {
                reportFailure(job.partner(), "INVENTORY_846", job.id(), "ERROR", safeError(e));
            }
        } finally {
            heartbeat.cancel(false);
            Inventory846Converter.clearLastMetrics();
        }
        return true;
    }

    private void verifyEnvelope(String p, Snapshot snapshot) {
        var partner = partners.get(p);
        OutboundDocumentPolicy.requireEnvelopeMatches(snapshot.envelope(), partner);
    }

    private boolean send(Job job) {
        try {
            requireEnabled(job.partner());
            verifyEnvelope(job.partner(), snapshot(job));
        } catch (Exception e) {
            if (repository.transition(
                    job.id(), "QUEUED", "SEND_FAILED", job.items(), safeError(e), null)) {
                reportFailure(job.partner(), "INVENTORY_846", job.id(), "SEND_FAILED", safeError(e));
                notifyReplayOutcome(job.partner(), job.id(), false, safeError(e));
            }
            return true;
        }
        String event = UUID.randomUUID().toString();
        String jobOwner = "inv846-" + UUID.randomUUID();
        long now = clock.millis();
        OptionalLong tokenOpt = repository.claimWithLease(
                job.id(),
                "QUEUED",
                "SENDING",
                jobOwner,
                now,
                now + LEASE_DURATION_MS,
                job.items(),
                "正在发送完整846；禁止自动重发",
                event);
        if (tokenOpt.isEmpty()) {
            return false;
        }
        long fencingToken = tokenOpt.getAsLong();
        ScheduledFuture<?> heartbeat = startLeaseHeartbeat(job.id(), jobOwner, fencingToken, now);
        try {
            var artifact = artifact(job.partner(), job.id(), "X12");
            archive.linkExecutions(job.partner(), "846", job.id(), event);
            var oldContext = snapshot(job).context();
            var sendContext =
                    new WorkflowPortArchive.Context(
                            oldContext.partner(),
                            oldContext.workflow(),
                            event,
                            oldContext.reference(),
                            oldContext.revision(),
                            oldContext.nodes());
            archive.captureFile(sendContext, "AS2", "OUTPUT", "intent", "X12", "SENDING", artifact);
            var result =
                    as2.sendInventoryFile(
                            job.partner(),
                            event,
                            files.path(artifact),
                            artifact.sha256(),
                            snapshot(job).envelope());
            archive.captureFile(
                    sendContext, "AS2", "OUTPUT", "payload", "X12", result.status(), artifact);
            String nextStatus = ("MDN_VERIFIED".equals(result.status()) || "SENT_NO_MDN".equals(result.status()))
                    ? "SENT"
                    : result.status();
            boolean finalized = repository.finishOwned(
                    job.id(),
                    jobOwner,
                    fencingToken,
                    "SENDING",
                    nextStatus,
                    job.items(),
                    result.detail(),
                    event);
            if (!finalized) {
                log.warn("846 发送租约/Fencing 已失活，放弃覆盖终态 job={} owner={} token={} status={}",
                        job.id(), jobOwner, fencingToken, nextStatus);
                return true;
            }
            if ("WAITING_MDN".equals(result.status())) {
                as2.reconcileAsyncMdnIfFinalized(job.partner(), event);
            } else if ("SENT".equals(nextStatus)) {
                notifyReplayOutcome(job.partner(), job.id(), true, result.detail());
            } else {
                reportFailure(job.partner(), "INVENTORY_846", job.id(), result.status(), result.detail());
                notifyReplayOutcome(job.partner(), job.id(), false, result.detail());
            }
        } catch (Exception e) {
            log.error("846 delivery failed job={}", job.id(), e);
            if (repository.finishOwned(
                    job.id(),
                    jobOwner,
                    fencingToken,
                    "SENDING",
                    "UNCONFIRMED",
                    job.items(),
                    safeError(e) + "；禁止自动重发",
                    event)) {
                reportFailure(job.partner(), "INVENTORY_846", job.id(), "UNCONFIRMED", safeError(e));
                notifyReplayOutcome(job.partner(), job.id(), false, safeError(e));
            }
        } finally {
            heartbeat.cancel(false);
        }
        return true;
    }

    private static String safeError(Exception e) {
        String message = Objects.toString(e.getMessage(), "处理失败");
        return message.substring(0, Math.min(message.length(), 900));
    }
}
