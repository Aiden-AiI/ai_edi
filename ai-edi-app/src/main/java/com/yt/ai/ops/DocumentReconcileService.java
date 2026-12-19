package com.yt.ai.ops;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.alert.model.AlertModels.AlertCategory;
import com.yt.ai.domain.alert.model.AlertModels.AlertMessage;
import com.yt.ai.domain.alert.model.AlertModels.AlertSeverity;
import com.yt.ai.domain.governance.model.RbacModels;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.invoice810.adapter.repository.IInvoice810Repository;
import com.yt.ai.domain.order.adapter.repository.IOrder850Repository;
import com.yt.ai.domain.order.model.Order850Models;
import com.yt.ai.domain.order855.adapter.repository.IOrder855Repository;
import com.yt.ai.domain.order855.adapter.repository.IOrder855Repository.ConfirmationState;
import com.yt.ai.domain.order856.adapter.repository.IOrder856Repository;
import com.yt.ai.domain.order856.adapter.repository.IOrder856Repository.ShipmentReceiptState;
import com.yt.ai.domain.partner.model.entity.PartnerRule;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.domain.reconcile.adapter.repository.IDocumentReconcileRepository;
import com.yt.ai.domain.reconcile.adapter.repository.IDocumentReconcileRepository.PartnerOrderKey;
import com.yt.ai.domain.reconcile.adapter.repository.IDocumentReconcileRepository.UpsertIssueResult;
import com.yt.ai.domain.reconcile.model.ReconcileModels.Expected997Anomaly;
import com.yt.ai.domain.reconcile.model.ReconcileModels.IssueStatus;
import com.yt.ai.domain.reconcile.model.ReconcileModels.OrderBadge;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileCheckpoint;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileIssue;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileIssuePage;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileIssueQuery;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileReport;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileRuleCode;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileSummary;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ScanResult;
import com.yt.ai.domain.reconcile.service.DocumentReconcilePolicy;
import com.yt.ai.domain.reconcile.service.DocumentReconcilePolicy.PartnerThresholds;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * 跨单据全链路对账引擎（850 ↔ 855 ↔ 856 ↔ 810 ↔ 997）：
 * 定时扫描最近 30 天内订单与 997 预期回执，自动聚拢异常并推入异常中心与 SLA 告警，
 * 当条件恢复对齐时自动核销，同时生成日终对账汇总报告。
 */
@Slf4j
@Service
public class DocumentReconcileService {

    private static final long SCAN_WINDOW_MS = 30L * 24 * 3_600_000L;
    private static final int PAGE_BATCH_SIZE = 200;
    private static final int DEFAULT_MAX_ORDERS_PER_RUN = 100_000;
    private static final String SCAN_CHECKPOINT_KEY = "doc-reconcile-scan:default";
    private static final long CHECKPOINT_WINDOW_DRIFT_TOLERANCE_MS = 3_600_000L;
    private static final String COVERAGE_COMPLETE = "COMPLETE";
    private static final String COVERAGE_PARTIAL_CHECKPOINT = "PARTIAL_CHECKPOINT";
    private static final String COVERAGE_LEGACY_TIME_GAP = "INCOMPLETE_LEGACY_TIME_GAP";

    private final int maxOrdersPerRun;

    private final IDocumentReconcileRepository repository;
    private final IOrder850Repository order850;
    private final IOrder855Repository order855;
    private final IOrder856Repository order856;
    private final IInvoice810Repository invoice810;
    private final PartnerConfigurationService partners;
    private final ExceptionHubService exceptionHub;
    private final AlertDispatchService alerts;
    private final ObjectMapper json;
    private final Clock clock;
    private volatile com.yt.ai.as2.Order850Database orderQueue;

    @Autowired(required = false)
    void attachOrderQueue(com.yt.ai.as2.Order850Database orderQueue) {
        this.orderQueue = orderQueue;
    }

    @Autowired
    public DocumentReconcileService(
            IDocumentReconcileRepository repository,
            IOrder850Repository order850,
            IOrder855Repository order855,
            IOrder856Repository order856,
            IInvoice810Repository invoice810,
            PartnerConfigurationService partners,
            ExceptionHubService exceptionHub,
            AlertDispatchService alerts,
            ObjectMapper json) {
        this(repository, order850, order855, order856, invoice810, partners, exceptionHub, alerts, json, Clock.systemUTC());
    }

    public DocumentReconcileService(
            IDocumentReconcileRepository repository,
            IOrder850Repository order850,
            IOrder855Repository order855,
            IOrder856Repository order856,
            IInvoice810Repository invoice810,
            PartnerConfigurationService partners,
            ExceptionHubService exceptionHub,
            AlertDispatchService alerts,
            ObjectMapper json,
            Clock clock) {
        this(repository, order850, order855, order856, invoice810, partners, exceptionHub, alerts, json, clock, DEFAULT_MAX_ORDERS_PER_RUN);
    }

    public DocumentReconcileService(
            IDocumentReconcileRepository repository,
            IOrder850Repository order850,
            IOrder855Repository order855,
            IOrder856Repository order856,
            IInvoice810Repository invoice810,
            PartnerConfigurationService partners,
            ExceptionHubService exceptionHub,
            AlertDispatchService alerts,
            ObjectMapper json,
            Clock clock,
            int maxOrdersPerRun) {
        this.repository = repository;
        this.order850 = order850;
        this.order855 = order855;
        this.order856 = order856;
        this.invoice810 = invoice810;
        this.partners = partners;
        this.exceptionHub = exceptionHub;
        this.alerts = alerts;
        this.json = json;
        this.clock = clock;
        this.maxOrdersPerRun = Math.max(1, maxOrdersPerRun);
    }

    @Scheduled(fixedDelayString = "${edi.ops.reconcile-scan-ms:300000}")
    public void scheduledScan() {
        var queue = this.orderQueue;
        // 每次执行使用独立且<=64字符的 owner，避免多线程调度器下 scan 与 dailyReport 并行重叠时互删锁
        String lockOwner = "reconcile-scan-" + java.util.UUID.randomUUID();
        if (queue != null && !queue.acquireReceive("ops:reconcile-scan", lockOwner, 120_000L)) {
            return;
        }
        try {
            runScan();
        } catch (Exception ex) {
            log.warn("定时全链路对账扫描失败: {}", ex.getMessage());
        } finally {
            if (queue != null) queue.releaseSlots(lockOwner);
        }
    }

    @Scheduled(cron = "${edi.ops.reconcile-report-cron:0 30 8 * * ?}")
    public void scheduledDailyReport() {
        var queue = this.orderQueue;
        String lockOwner = "reconcile-daily-" + java.util.UUID.randomUUID();
        if (queue != null && !queue.acquireReceive("ops:reconcile-daily", lockOwner, 120_000L)) {
            return;
        }
        try {
            generateDailyReport();
        } catch (Exception ex) {
            log.warn("定时生成日终对账报告失败: {}", ex.getMessage());
        } finally {
            if (queue != null) queue.releaseSlots(lockOwner);
        }
    }

    public ScanResult runScan() {
        return runScan(this.maxOrdersPerRun);
    }

    /**
     * 按不可变 (received_at, id) 键集游标分批执行全链路对账，支持安全预算暂停与检查点续跑。
     * 暂停时绝不自动核销本轮未评估的订单或 997 异常。
     */
    public ScanResult runScan(int orderBudget) {
        int safeBudget = Math.max(1, orderBudget);
        long nowMs = clock.millis();
        long defaultSinceMs = nowMs - SCAN_WINDOW_MS;
        long windowStart = defaultSinceMs;
        long windowEnd = nowMs;
        Long cursorReceivedAt = null;
        String cursorId = "";
        long priorOrders = 0L;
        long prior997 = 0L;

        ReconcileCheckpoint existing = repository.findCheckpoint(SCAN_CHECKPOINT_KEY).orElse(null);
        if (existing != null && "PAUSED".equalsIgnoreCase(existing.status())) {
            boolean windowStillCompatible =
                    existing.windowStart() >= defaultSinceMs - CHECKPOINT_WINDOW_DRIFT_TOLERANCE_MS
                            && existing.windowEnd() >= existing.windowStart()
                            && existing.windowEnd() <= nowMs + CHECKPOINT_WINDOW_DRIFT_TOLERANCE_MS
                            && defaultSinceMs <= existing.windowEnd();
            if (windowStillCompatible) {
                windowStart = existing.windowStart();
                windowEnd = existing.windowEnd();
                cursorReceivedAt = existing.cursorReceivedAt();
                cursorId = Objects.toString(existing.cursorId(), "");
                priorOrders = Math.max(0L, existing.processedOrders());
                prior997 = Math.max(0L, existing.processed997());
            } else {
                log.info("对账检查点窗口已过期或发生漂移，重置后从新窗口起始扫描 old=[{},{}] new=[{},{}]",
                        existing.windowStart(), existing.windowEnd(), defaultSinceMs, nowMs);
            }
        }

        Map<String, PartnerThresholds> thresholdsByPartner = new HashMap<>();
        Set<String> activeKeys = new HashSet<>();
        Set<String> evaluatedOrderIds = new HashSet<>();
        int scannedOrders = 0;
        int opened = 0;
        int refreshed = 0;
        boolean pausedAtBudget = false;
        boolean orderExhausted = false;

        while (!orderExhausted) {
            int remaining = safeBudget - scannedOrders;
            if (remaining <= 0) {
                // 仅在仍存在下一批数据时才标记暂停，防止恰好整除预算时误停
                var probe = order850.scanReceivedByCursor(windowStart, windowEnd, cursorReceivedAt, cursorId, 1);
                if (probe == null || probe.isEmpty()) {
                    orderExhausted = true;
                } else {
                    pausedAtBudget = true;
                }
                break;
            }
            int batchLimit = Math.min(PAGE_BATCH_SIZE, remaining);
            List<IOrder850Repository.ReceivedCursorItem> batch =
                    order850.scanReceivedByCursor(windowStart, windowEnd, cursorReceivedAt, cursorId, batchLimit);
            if (batch == null || batch.isEmpty()) {
                orderExhausted = true;
                break;
            }

            List<Order850Models.Job> batchOrders = new ArrayList<>(batch.size());
            for (var item : batch) {
                batchOrders.add(item.job());
            }
            Map<String, String> sourceXmlByOrderKey = new HashMap<>();
            Map<String, List<ConfirmationState>> confByKey = new HashMap<>();
            Map<String, List<ShipmentReceiptState>> shipByKey = new HashMap<>();
            Map<String, List<IInvoice810Repository.Job>> invByKey = new HashMap<>();
            loadOrderBatchRelations(batchOrders, sourceXmlByOrderKey, confByKey, shipByKey, invByKey);

            for (var item : batch) {
                Order850Models.Job order = item.job();
                scannedOrders++;
                cursorReceivedAt = item.receivedAt();
                cursorId = order.id();
                if (order.orderId() == null || order.orderId().isBlank()) {
                    continue;
                }
                evaluatedOrderIds.add(order.id());
                String k = orderKey(order.partnerCode(), order.orderId(), order.usageIndicator());
                PartnerThresholds th = thresholdsByPartner.computeIfAbsent(order.partnerCode(), this::loadThresholds);
                List<ReconcileIssue> evaluated = DocumentReconcilePolicy.evaluateOrder(
                        RbacModels.DEFAULT_ORG_ID,
                        order,
                        sourceXmlByOrderKey.getOrDefault(k, ""),
                        confByKey.getOrDefault(k, List.of()),
                        shipByKey.getOrDefault(k, List.of()),
                        invByKey.getOrDefault(k, List.of()),
                        th,
                        nowMs);
                for (ReconcileIssue candidate : evaluated) {
                    activeKeys.add(DocumentReconcilePolicy.issueCompositeKey(
                            candidate.orgId(), candidate.partnerCode(), candidate.environment(), candidate.ruleCode(), candidate.sourceRefId()));
                    UpsertIssueResult res = repository.upsertOpenIssue(candidate);
                    if (res.newlyOpened()) {
                        opened++;
                        escalateNewIssue(res.issue(), nowMs);
                    } else {
                        refreshed++;
                    }
                }
            }

            if (batch.size() < batchLimit) {
                orderExhausted = true;
            }
        }

        int scanned997 = 0;
        boolean sweep997 = false;
        if (orderExhausted && !pausedAtBudget) {
            Long ackCursorAt = null;
            String ackCursorId = "";
            while (true) {
                List<Expected997Anomaly> batch997 =
                        repository.find997AnomaliesByCursor(nowMs, windowStart, ackCursorAt, ackCursorId, PAGE_BATCH_SIZE);
                if (batch997 == null || batch997.isEmpty()) {
                    break;
                }
                for (Expected997Anomaly anomaly : batch997) {
                    scanned997++;
                    ackCursorAt = anomaly.updatedAt();
                    ackCursorId = anomaly.id();
                    ReconcileIssue candidate = DocumentReconcilePolicy.evaluate997Anomaly(RbacModels.DEFAULT_ORG_ID, anomaly, nowMs);
                    activeKeys.add(DocumentReconcilePolicy.issueCompositeKey(
                            candidate.orgId(), candidate.partnerCode(), candidate.environment(), candidate.ruleCode(), candidate.sourceRefId()));
                    UpsertIssueResult res = repository.upsertOpenIssue(candidate);
                    if (res.newlyOpened()) {
                        opened++;
                        escalateNewIssue(res.issue(), nowMs);
                    } else {
                        refreshed++;
                    }
                }
                if (batch997.size() < PAGE_BATCH_SIZE) {
                    break;
                }
            }
            sweep997 = true;
        }

        // 仅自动核销本轮实际评估过的订单；997 仅在订单与 997 游标全部完成时才执行全量收口
        int autoResolved = repository.autoResolveStale(
                RbacModels.DEFAULT_ORG_ID, activeKeys, evaluatedOrderIds, sweep997, nowMs);

        long legacyNullCount = order850.countLegacyMissingReceivedAt();
        if (pausedAtBudget) {
            repository.saveCheckpoint(new ReconcileCheckpoint(
                    SCAN_CHECKPOINT_KEY,
                    RbacModels.DEFAULT_ORG_ID,
                    windowStart,
                    windowEnd,
                    cursorReceivedAt,
                    cursorId,
                    priorOrders + scannedOrders,
                    prior997 + scanned997,
                    "PAUSED",
                    nowMs));
        } else {
            repository.saveCheckpoint(new ReconcileCheckpoint(
                    SCAN_CHECKPOINT_KEY,
                    RbacModels.DEFAULT_ORG_ID,
                    windowStart,
                    windowEnd,
                    null,
                    "",
                    0L,
                    0L,
                    COVERAGE_COMPLETE,
                    nowMs));
        }

        String coverageStatus = pausedAtBudget
                ? COVERAGE_PARTIAL_CHECKPOINT
                : (legacyNullCount > 0 ? COVERAGE_LEGACY_TIME_GAP : COVERAGE_COMPLETE);
        return new ScanResult(
                scannedOrders, scanned997, opened, refreshed, autoResolved, nowMs,
                coverageStatus, legacyNullCount, pausedAtBudget);
    }

    private void loadOrderBatchRelations(
            List<Order850Models.Job> orders,
            Map<String, String> sourceXmlByOrderKey,
            Map<String, List<ConfirmationState>> confByKey,
            Map<String, List<ShipmentReceiptState>> shipByKey,
            Map<String, List<IInvoice810Repository.Job>> invByKey) {
        if (orders.isEmpty()) {
            return;
        }
        List<IOrder850Repository.ShipmentOrderKey> orderKeys = orders.stream()
                .filter(o -> o.orderId() != null && !o.orderId().isBlank())
                .map(o -> new IOrder850Repository.ShipmentOrderKey(o.partnerCode(), o.orderId()))
                .distinct()
                .toList();
        for (var chunk : partition(orderKeys, 100)) {
            for (var so : order850.shipmentOrders(chunk)) {
                if (so.job() != null && so.sourceXml() != null) {
                    sourceXmlByOrderKey.put(orderKey(so.job().partnerCode(), so.job().orderId(), so.job().usageIndicator()), so.sourceXml());
                }
            }
        }
        List<IOrder855Repository.OrderKey> keys855 = orders.stream()
                .filter(o -> o.orderId() != null && !o.orderId().isBlank())
                .map(o -> new IOrder855Repository.OrderKey(o.partnerCode(), o.orderId()))
                .distinct()
                .toList();
        for (var chunk : partition(keys855, 100)) {
            for (var c : order855.forOrders(chunk)) {
                confByKey.computeIfAbsent(orderKey(c.partnerCode(), c.purchaseOrder(), c.usageIndicator()), k -> new ArrayList<>()).add(c);
            }
        }
        List<IOrder856Repository.OrderKey> keys856 = orders.stream()
                .filter(o -> o.orderId() != null && !o.orderId().isBlank())
                .map(o -> new IOrder856Repository.OrderKey(o.partnerCode(), o.orderId()))
                .distinct()
                .toList();
        for (var chunk : partition(keys856, 100)) {
            for (var s : order856.forOrders(chunk)) {
                shipByKey.computeIfAbsent(orderKey(s.partnerCode(), s.purchaseOrder(), s.usageIndicator()), k -> new ArrayList<>()).add(s);
            }
        }
        List<IInvoice810Repository.OrderKey> keys810 = orders.stream()
                .filter(o -> o.orderId() != null && !o.orderId().isBlank())
                .map(o -> new IInvoice810Repository.OrderKey(o.partnerCode(), o.orderId()))
                .distinct()
                .toList();
        for (var chunk : partition(keys810, 100)) {
            for (var inv : invoice810.forOrders(chunk)) {
                invByKey.computeIfAbsent(orderKey(inv.partnerCode(), inv.poNumber(), inv.environment()), k -> new ArrayList<>()).add(inv);
            }
        }
    }

    public ReconcileReport generateDailyReport() {
        long nowMs = clock.millis();
        long windowStart = nowMs - 24L * 3_600_000L;
        Long cursorReceivedAt = null;
        String cursorId = "";
        int totalOrders = 0;
        int alignedOrders = 0;

        // 按不可变 (received_at, id) 键集游标分批汇总，彻底消除 500 条截断与全量内存驻留
        while (true) {
            List<IOrder850Repository.ReceivedCursorItem> batch =
                    order850.scanReceivedByCursor(windowStart, nowMs, cursorReceivedAt, cursorId, PAGE_BATCH_SIZE);
            if (batch == null || batch.isEmpty()) {
                break;
            }
            List<PartnerOrderKey> orderKeys = new ArrayList<>(batch.size());
            for (var item : batch) {
                Order850Models.Job o = item.job();
                cursorReceivedAt = item.receivedAt();
                cursorId = o.id();
                totalOrders++;
                if (o.orderId() != null && !o.orderId().isBlank()) {
                    orderKeys.add(new PartnerOrderKey(o.partnerCode(), o.orderId()));
                }
            }
            Set<String> issuePos = new HashSet<>();
            for (ReconcileIssue issue : repository.openIssuesForOrders(RbacModels.DEFAULT_ORG_ID, orderKeys.stream().distinct().toList())) {
                issuePos.add(orderKey(issue.partnerCode(), issue.poNumber(), issue.environment()));
            }
            for (var item : batch) {
                Order850Models.Job o = item.job();
                if (!issuePos.contains(orderKey(o.partnerCode(), o.orderId(), o.usageIndicator()))) {
                    alignedOrders++;
                }
            }
            if (batch.size() < PAGE_BATCH_SIZE) {
                break;
            }
        }

        Map<String, Long> byRule = repository.countOpenByRule(RbacModels.DEFAULT_ORG_ID, List.of("*"));
        int overdue = (int) (byRule.getOrDefault(ReconcileRuleCode.ACK855_OVERDUE.name(), 0L)
                + byRule.getOrDefault(ReconcileRuleCode.ASN856_OVERDUE.name(), 0L));
        int mismatch = (int) (byRule.getOrDefault(ReconcileRuleCode.ASN856_QTY_MISMATCH.name(), 0L)
                + byRule.getOrDefault(ReconcileRuleCode.INV810_AMOUNT_MISMATCH.name(), 0L)
                + byRule.getOrDefault(ReconcileRuleCode.X12_997_OVERDUE_OR_REJECTED.name(), 0L));
        int openTotal = overdue + mismatch;

        long legacyNullCount = order850.countLegacyMissingReceivedAt();
        String coverageStatus = legacyNullCount > 0 ? COVERAGE_LEGACY_TIME_GAP : COVERAGE_COMPLETE;
        String reportDate = LocalDate.ofInstant(Instant.ofEpochMilli(nowMs), ZoneOffset.UTC).toString();
        int revision = nextReportRevision(RbacModels.DEFAULT_ORG_ID, reportDate);

        Map<String, Object> metricsPayload = new LinkedHashMap<>(byRule);
        metricsPayload.put("revision", revision);
        metricsPayload.put("coverageStatus", coverageStatus);
        metricsPayload.put("legacyNullReceivedAtCount", legacyNullCount);
        metricsPayload.put("processedOrders", totalOrders);
        metricsPayload.put("truncated", false);

        String metricsJson;
        try {
            metricsJson = json.writeValueAsString(metricsPayload);
        } catch (Exception ex) {
            metricsJson = "{}";
        }
        String summaryText = legacyNullCount > 0
                ? String.format(
                        "%s 全链路对账日报（修订 #%d · 存在历史时间缺口）：近24小时可定位接收时间订单 %d 笔，对齐 %d 笔，当前未关闭差异 %d 项（超时未回 %d，数量/金额/997 差异 %d）；另有 %d 笔历史订单缺少不可变 received_at，未纳入本窗口且未使用 updated_at 冒充。",
                        reportDate, revision, totalOrders, alignedOrders, openTotal, overdue, mismatch, legacyNullCount)
                : String.format(
                        "%s 全链路对账日报（修订 #%d）：近24小时订单 %d 笔，对齐 %d 笔，当前未关闭差异 %d 项（超时未回 %d，数量/金额/997 差异 %d）。",
                        reportDate, revision, totalOrders, alignedOrders, openTotal, overdue, mismatch);
        ReconcileReport saved = repository.upsertDailyReport(new ReconcileReport(
                UUID.randomUUID().toString(),
                RbacModels.DEFAULT_ORG_ID,
                reportDate,
                windowStart,
                nowMs,
                totalOrders,
                alignedOrders,
                overdue,
                mismatch,
                openTotal,
                metricsJson,
                summaryText,
                nowMs));
        if (openTotal > 0 && alerts != null) {
            try {
                alerts.dispatch(new AlertMessage(
                        AlertCategory.SLA,
                        mismatch > 0 ? AlertSeverity.WARN : AlertSeverity.INFO,
                        "ALL",
                        "RECONCILE",
                        "RECONCILE_DAILY_DIGEST",
                        "EDI 全链路对账日报（" + reportDate + "）",
                        summaryText,
                        "RECONCILE_DIGEST:" + reportDate,
                        "#/exceptions?tab=reconcile"));
            } catch (Exception ex) {
                log.warn("发送对账日报告警失败: {}", ex.getMessage());
            }
        }
        return saved;
    }

    private int nextReportRevision(String orgId, String reportDate) {
        try {
            var existing = repository.findDailyReport(orgId, reportDate);
            if (existing.isEmpty() || existing.get().metricsJson() == null || existing.get().metricsJson().isBlank()) {
                return 1;
            }
            var node = json.readTree(existing.get().metricsJson());
            int prev = node.path("revision").asInt(0);
            return prev >= 1 ? prev + 1 : 2;
        } catch (Exception ex) {
            return 1;
        }
    }

    public Map<String, OrderBadge> badgesForOrders(List<Order850Models.Job> jobs) {
        if (jobs == null || jobs.isEmpty()) {
            return Map.of();
        }
        List<PartnerOrderKey> keys = jobs.stream()
                .filter(j -> j.orderId() != null && !j.orderId().isBlank())
                .map(j -> new PartnerOrderKey(j.partnerCode(), j.orderId()))
                .distinct()
                .toList();
        List<ReconcileIssue> open = repository.openIssuesForOrders(RbacModels.DEFAULT_ORG_ID, keys);
        Map<String, List<ReconcileIssue>> grouped = new HashMap<>();
        for (ReconcileIssue issue : open) {
            grouped.computeIfAbsent(orderKey(issue.partnerCode(), issue.poNumber(), issue.environment()), k -> new ArrayList<>()).add(issue);
        }
        Map<String, OrderBadge> badges = new LinkedHashMap<>();
        for (Order850Models.Job job : jobs) {
            List<ReconcileIssue> matched = grouped.getOrDefault(orderKey(job.partnerCode(), job.orderId(), job.usageIndicator()), List.of());
            badges.put(job.id(), DocumentReconcilePolicy.badgeForIssues(matched));
        }
        return badges;
    }

    public ReconcileSummary summary(AdminPrincipal principal) {
        List<String> allowed = allowedPartners(principal);
        Map<String, Long> byRule = repository.countOpenByRule(RbacModels.DEFAULT_ORG_ID, allowed);
        long overdue = byRule.getOrDefault(ReconcileRuleCode.ACK855_OVERDUE.name(), 0L)
                + byRule.getOrDefault(ReconcileRuleCode.ASN856_OVERDUE.name(), 0L);
        long mismatch = byRule.getOrDefault(ReconcileRuleCode.ASN856_QTY_MISMATCH.name(), 0L)
                + byRule.getOrDefault(ReconcileRuleCode.INV810_AMOUNT_MISMATCH.name(), 0L)
                + byRule.getOrDefault(ReconcileRuleCode.X12_997_OVERDUE_OR_REJECTED.name(), 0L);
        List<ReconcileReport> reports = (principal == null || principal.allPartners())
                ? repository.listReports(RbacModels.DEFAULT_ORG_ID, 1)
                : List.of();
        return new ReconcileSummary(overdue + mismatch, overdue, mismatch, byRule, reports.isEmpty() ? null : reports.get(0));
    }

    public ReconcileIssuePage pageIssues(
            AdminPrincipal principal,
            String partner,
            String poNumber,
            ReconcileRuleCode ruleCode,
            IssueStatus status,
            int page,
            int size) {
        String cleanPartner = Objects.toString(partner, "").trim();
        if (!cleanPartner.isEmpty() && !canAccessPartner(principal, cleanPartner)) {
            throw new OpsForbiddenException("无权查看交易伙伴 " + cleanPartner + " 的对账差异");
        }
        return repository.pageIssues(new ReconcileIssueQuery(
                RbacModels.DEFAULT_ORG_ID,
                cleanPartner,
                Objects.toString(poNumber, "").trim(),
                ruleCode,
                status,
                allowedPartners(principal),
                page,
                size));
    }

    public ReconcileIssue resolveIssue(AdminPrincipal principal, String id, String note) {
        ReconcileIssue existing = repository.findIssue(RbacModels.DEFAULT_ORG_ID, Objects.toString(id, "").trim())
                .orElseThrow(() -> new NoSuchElementException("对账差异记录不存在: " + id));
        if (!canAccessPartner(principal, existing.partnerCode())) {
            throw new OpsForbiddenException("无权核销交易伙伴 " + existing.partnerCode() + " 的对账差异");
        }
        return repository.resolveIssue(RbacModels.DEFAULT_ORG_ID, existing.id(), note, clock.millis())
                .orElseThrow(() -> new NoSuchElementException("对账差异记录不存在: " + id));
    }

    public List<ReconcileReport> listReports(int limit) {
        return repository.listReports(RbacModels.DEFAULT_ORG_ID, limit);
    }

    private void escalateNewIssue(ReconcileIssue issue, long nowMs) {
        if (exceptionHub != null) {
            try {
                var outcome = exceptionHub.recordFailure(
                        issue.partnerCode(),
                        issue.sourceDocType(),
                        "RECONCILE",
                        issue.sourceRefId(),
                        issue.poNumber(),
                        issue.ruleCode().name(),
                        issue.detail());
                if (outcome != null && outcome.item() != null) {
                    repository.attachExceptionCase(issue.orgId(), issue.id(), outcome.item().id(), nowMs);
                }
            } catch (Exception ex) {
                log.warn("写入对账异常单失败 issueId={}: {}", issue.id(), ex.getMessage());
            }
        }
        if (alerts != null) {
            try {
                AlertSeverity severity = "CRITICAL".equalsIgnoreCase(issue.severity())
                        ? AlertSeverity.CRITICAL
                        : AlertSeverity.WARN;
                alerts.dispatch(new AlertMessage(
                        AlertCategory.SLA,
                        severity,
                        issue.partnerCode(),
                        issue.sourceDocType(),
                        issue.ruleCode().name(),
                        issue.partnerCode() + " 对账异常：" + issue.ruleCode().label(),
                        issue.detail() + "\n预期：" + issue.expectedSummary() + "\n实际：" + issue.actualSummary(),
                        "RECONCILE:" + issue.partnerCode() + ":" + issue.ruleCode().name() + ":" + issue.sourceRefId(),
                        "#/exceptions?tab=reconcile"));
            } catch (Exception ex) {
                log.warn("派发对账 SLA 告警失败 issueId={}: {}", issue.id(), ex.getMessage());
            }
        }
    }

    private PartnerThresholds loadThresholds(String partnerCode) {
        int ackHours = 24;
        int asnHours = 72;
        BigDecimal tolerance = new BigDecimal("0.01");
        if (partnerCode == null || partnerCode.isBlank()) {
            return new PartnerThresholds(ackHours, asnHours, tolerance);
        }
        try {
            if (invoice810 != null) {
                var cfg810 = invoice810.configuration(partnerCode);
                if (cfg810 != null && cfg810.amountTolerance() != null && cfg810.amountTolerance().signum() >= 0) {
                    tolerance = cfg810.amountTolerance();
                }
            }
            if (partners != null) {
                for (PartnerRule rule : partners.rules(partnerCode)) {
                    if ("855".equals(rule.getDocType()) && "ACK_DEADLINE_HOURS".equals(rule.getRuleKey())) {
                        ackHours = parsePositiveInt(rule.getRuleValue(), ackHours);
                    } else if ("856".equals(rule.getDocType()) && "ASN_DEADLINE_HOURS".equals(rule.getRuleKey())) {
                        asnHours = parsePositiveInt(rule.getRuleValue(), asnHours);
                    } else if ("810".equals(rule.getDocType()) && "AMOUNT_TOLERANCE".equals(rule.getRuleKey())) {
                        tolerance = parseNonNegativeDecimal(rule.getRuleValue(), tolerance);
                    }
                }
            }
        } catch (Exception ignored) {
            // Fall back to safe defaults if partner has been archived or rules not configured.
        }
        return new PartnerThresholds(ackHours, asnHours, tolerance);
    }

    private static <T> List<List<T>> partition(List<T> items, int batchSize) {
        List<List<T>> batches = new ArrayList<>();
        for (int i = 0; i < items.size(); i += batchSize) {
            batches.add(items.subList(i, Math.min(i + batchSize, items.size())));
        }
        return batches;
    }

    private static int parsePositiveInt(String raw, int fallback) {
        try {
            int val = Integer.parseInt(Objects.toString(raw, "").trim());
            return val > 0 ? val : fallback;
        } catch (Exception ex) {
            return fallback;
        }
    }

    private static BigDecimal parseNonNegativeDecimal(String raw, BigDecimal fallback) {
        try {
            BigDecimal val = new BigDecimal(Objects.toString(raw, "").trim());
            return val.signum() >= 0 ? val : fallback;
        } catch (Exception ex) {
            return fallback;
        }
    }

    private static List<String> allowedPartners(AdminPrincipal principal) {
        if (principal == null || principal.allPartners()) {
            return List.of("*");
        }
        return List.copyOf(principal.partnerScopes());
    }

    private static boolean canAccessPartner(AdminPrincipal principal, String partnerCode) {
        if (principal == null || principal.allPartners()) {
            return true;
        }
        return principal.partnerScopes().contains(partnerCode);
    }

    private static String orderKey(String partnerCode, String poNumber, String env) {
        String normEnv = "T".equalsIgnoreCase(Objects.toString(env, "").trim()) ? "T" : "P";
        return Objects.toString(partnerCode, "") + "\u0000" + Objects.toString(poNumber, "") + "\u0000" + normEnv;
    }
}
