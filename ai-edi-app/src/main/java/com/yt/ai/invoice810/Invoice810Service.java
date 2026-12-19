package com.yt.ai.invoice810;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.as2.As2Runtime;
import com.yt.ai.as2.Order850Database;
import com.yt.ai.config.OrderWorkerSettings;
import com.yt.ai.domain.invoice810.adapter.repository.IInvoice810Repository;
import com.yt.ai.domain.invoice810.adapter.repository.IInvoice810Repository.Attempt;
import com.yt.ai.domain.invoice810.adapter.repository.IInvoice810Repository.Configuration;
import com.yt.ai.domain.invoice810.adapter.repository.IInvoice810Repository.Job;
import com.yt.ai.domain.invoice810.adapter.repository.IInvoice810Repository.Page;
import com.yt.ai.domain.invoice810.adapter.repository.IInvoice810Repository.Workflow;
import com.yt.ai.domain.invoice810.model.Invoice810Models.InvoiceLine;
import com.yt.ai.domain.invoice810.model.Invoice810Models.OrderPriceItem;
import com.yt.ai.domain.invoice810.model.Invoice810Models.ValidatedInvoice;
import com.yt.ai.domain.invoice810.service.Invoice810Validator;
import com.yt.ai.domain.mapping.service.MappingFormats;
import com.yt.ai.domain.order.adapter.repository.IOrder850Repository;
import com.yt.ai.domain.order856.adapter.repository.IOrder856Repository;
import com.yt.ai.domain.order856.service.ShipmentProgressPolicy;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.domain.translation.model.valobj.X12Delimiters;
import com.yt.ai.domain.translation.model.valobj.X12Segment;
import com.yt.ai.domain.translation.service.ITranslationService;
import com.yt.ai.domain.translation.service.OutboundDocumentPolicy;
import com.yt.ai.domain.translation.service.OutboundX12Envelope;
import com.yt.ai.domain.translation.service.X12BusinessXmlCodec;
import com.yt.ai.outbound.OutboundSendPolicy;
import com.yt.ai.types.enums.EdiEnum;
import com.yt.ai.types.observability.TechnicalFailure;
import com.yt.ai.workflow.WorkflowMappingService;
import com.yt.ai.workflow.WorkflowPortArchive;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * EDI 810 发票正式生产管道：Webhook 幂等接入、MAP 转换、BigDecimal 金额/三单核验、
 * X12 控制号分配、997 期望登记与同步/异步 AS2 可靠投递。
 */
@Slf4j
@Service
public class Invoice810Service implements com.yt.ai.config.GracefulExecutors.Participant {

    private static final Set<String> VALID_STATUSES =
            Set.of("READY", "QUEUED", "SENDING", "WAITING_MDN", "SENT", "ERROR", "UNCONFIRMED");

    public record ConfigurationView(
            boolean enabled,
            boolean autoSend,
            boolean tokenConfigured,
            boolean requireOrderMatch,
            BigDecimal amountTolerance,
            String webhookPath) {}

    public record ConfigurationInput(
            boolean enabled,
            boolean autoSend,
            String webhookToken,
            Boolean requireOrderMatch,
            BigDecimal amountTolerance) {}

    public record Preview(
            String invoiceNo,
            String purchaseOrder,
            String asnNumber,
            String currency,
            BigDecimal linesSubtotal,
            BigDecimal sacNetAmount,
            BigDecimal taxAmount,
            BigDecimal totalAmount,
            int lineCount,
            List<InvoiceLine> lines,
            String x12,
            String profile,
            List<X12Segment> businessSegments) {}

    private final IInvoice810Repository repository;
    private final PartnerConfigurationService partners;
    private final ObjectMapper json;
    private final ITranslationService translation;
    private final OutboundX12Envelope x12Envelope;
    private final As2Runtime as2;
    private final Order850Database slots;
    private final OrderWorkerSettings settings;
    private final WorkflowMappingService mapping;
    private volatile IOrder856Repository shipments;
    private volatile WorkflowPortArchive portArchive;
    private volatile com.yt.ai.ops.ExceptionHubService exceptionHub;

    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(
            2, 2, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(16), new ThreadPoolExecutor.AbortPolicy());

    public Invoice810Service(
            IInvoice810Repository repository,
            PartnerConfigurationService partners,
            ObjectMapper json,
            ITranslationService translation,
            As2Runtime as2,
            Order850Database slots,
            OrderWorkerSettings settings,
            WorkflowMappingService mapping) {
        this.repository = repository;
        this.partners = partners;
        this.json = json.copy()
                .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
        this.translation = translation;
        this.x12Envelope = new OutboundX12Envelope(translation);
        this.as2 = as2;
        this.slots = slots;
        this.settings = settings;
        this.mapping = mapping;
    }

    @Autowired(required = false)
    void attachPortArchive(WorkflowPortArchive archive) {
        this.portArchive = archive;
    }

    @Autowired(required = false)
    void attachShipments(IOrder856Repository shipments) {
        this.shipments = shipments;
    }

    @Autowired(required = false)
    void attachExceptionHub(com.yt.ai.ops.ExceptionHubService hub) {
        this.exceptionHub = hub;
    }

    @PostConstruct
    void registerAsyncMdnCallback() {
        as2.registerUpstreamListener((partnerCode, eventId, verified, targetJobStatus, detail) -> {
            if (repository.completeAsyncMdn(partnerCode, eventId, targetJobStatus, detail)) {
                repository.findJobIdByEvent(partnerCode, eventId)
                        .ifPresent(jobId -> notifyReplayOutcome(partnerCode, jobId, verified, detail));
            }
        });
    }

    private void notifyReplayOutcome(String partnerCode, String jobId, boolean succeeded, String detail) {
        var hub = this.exceptionHub;
        if (hub == null || partnerCode == null || jobId == null) return;
        try {
            hub.recordReplayDeliveryOutcome(partnerCode, "INVOICE_810", jobId, succeeded, detail);
        } catch (Exception ignored) {
        }
    }

    private void reportFailure(String partner, String refId, String orderNo, String statusOrCode, String detail) {
        var hub = this.exceptionHub;
        if (hub == null) return;
        try {
            hub.recordFailure(partner, "810", "INVOICE_810", refId, orderNo == null ? "" : orderNo, statusOrCode, detail);
        } catch (Exception ignored) {
        }
    }

    public Workflow workflow(String code) {
        partners.get(code);
        return repository.workflow(code);
    }

    public Workflow attachWorkflow(String code) {
        partners.get(code);
        return repository.attachWorkflow(code);
    }

    public Workflow updateWorkflow(String code, boolean enabled, int revision) {
        partners.get(code);
        if (!repository.updateWorkflow(code, enabled, revision)) {
            throw new IllegalArgumentException("810工作流版本已变化或尚未添加，请刷新");
        }
        return repository.workflow(code);
    }

    private void requireWebhook(String code) {
        if (repository.workflow(code) == null) {
            throw new IllegalArgumentException("请先在工作流模块添加或发布810工作流，才能配置Webhook端口");
        }
    }

    private boolean workflowEnabled(String code) {
        var w = repository.workflow(code);
        return w != null && w.enabled();
    }

    public String webhookTokenHash(String code) {
        partners.get(code);
        return repository.configuration(code).tokenHash();
    }

    public ConfigurationView configuration(String code) {
        partners.get(code);
        requireWebhook(code);
        var c = repository.configuration(code);
        return new ConfigurationView(
                c.enabled(),
                c.autoSend(),
                !c.tokenHash().isEmpty(),
                c.requireOrderMatch(),
                c.amountTolerance(),
                "/api/webhooks/partners/" + code + "/invoice810");
    }

    public ConfigurationView configure(String code, ConfigurationInput input) {
        partners.get(code);
        requireWebhook(code);
        var prev = repository.configuration(code);
        String hash = prev.tokenHash();
        if (input.webhookToken() != null && !input.webhookToken().isBlank()) {
            if (!input.webhookToken().matches("[A-Za-z0-9_-]{32,128}")) {
                throw new IllegalArgumentException("Webhook令牌须为32至128位字母、数字、下划线或短横线");
            }
            hash = sha256(input.webhookToken());
        }
        if (input.enabled() && hash.isEmpty()) {
            throw new IllegalArgumentException("启用810前请设置Webhook令牌");
        }
        boolean requireMatch = input.requireOrderMatch() != null ? input.requireOrderMatch() : prev.requireOrderMatch();
        BigDecimal tolerance = input.amountTolerance() != null ? input.amountTolerance() : prev.amountTolerance();
        if (tolerance == null || tolerance.signum() < 0 || tolerance.compareTo(new BigDecimal("100000")) > 0) {
            throw new IllegalArgumentException("发票金额容差须在 0 至 100000 之间");
        }
        repository.configure(code, new Configuration(
                input.enabled(), input.autoSend(), hash, requireMatch, tolerance, System.currentTimeMillis()));
        return configuration(code);
    }

    public void authenticate(String code, String authorization) {
        var c = repository.configuration(code);
        String token = authorization != null && authorization.startsWith("Bearer ") ? authorization.substring(7) : "";
        if (!workflowEnabled(code)
                || !c.enabled()
                || c.tokenHash().isEmpty()
                || token.length() > 128
                || !MessageDigest.isEqual(
                        c.tokenHash().getBytes(StandardCharsets.US_ASCII),
                        sha256(token).getBytes(StandardCharsets.US_ASCII))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Webhook未启用或令牌错误");
        }
    }

    public Preview preview(String code, String body) {
        return build(code, body, null, false);
    }

    private Preview build(String code, String body, WorkflowPortArchive.Context context, boolean enforceOrderMatchIfConfigured) {
        var p = partners.get(code);
        if (!p.isEnabled()) {
            throw new IllegalArgumentException("交易伙伴未启用");
        }
        if (!"00401".equals(p.getX12Version()) || !"004010".equals(p.getGsVersion())) {
            throw new IllegalArgumentException("810当前仅支持004010，需检查伙伴ISA/GS版本");
        }
        var d = new X12Delimiters(
                p.getElementSeparator() == 0 ? '*' : p.getElementSeparator(),
                p.getSegmentTerminator() == 0 ? '~' : p.getSegmentTerminator(),
                p.getComponentSeparator() == 0 ? '>' : p.getComponentSeparator(),
                null);

        ValidatedInvoice validated;
        int revision;
        try {
            JsonNode rawJson = MappingFormats.json(body);
            String asnHint = rawJson.path("Invoice").path("AsnNumber").asText("").trim();
            var config = mapping.get(code, "810");
            revision = config.revision();
            if (context != null) {
                portArchive.capture(context, "MAP", "INPUT", "json", "JSON", "RECEIVED", body, "Webhook送入MAP的发票JSON原文");
            }
            var result = mapping.preview(code, "810", body, config);
            validated = Invoice810Validator.translateAndValidate(result.json(), asnHint, d);
        } catch (Exception e) {
            if (context != null) {
                portArchive.capture(context, "MAP", "OUTPUT", "error", "XML", "ERROR", null, "810转换或校验失败：" + e.getMessage());
            }
            if (e instanceof IllegalArgumentException invalid) {
                throw invalid;
            }
            throw new IllegalArgumentException("810 MAP转换或金额校验失败，请检查JSON与映射模板", e);
        }

        var cfg = repository.configuration(code);
        if (enforceOrderMatchIfConfigured && cfg.requireOrderMatch()) {
            verifyThreeWayMatch(code, p.getUsageIndicator() == null || p.getUsageIndicator().isBlank() ? "P" : p.getUsageIndicator(), validated, cfg.amountTolerance());
        }

        String businessXml;
        try {
            businessXml = X12BusinessXmlCodec.write(validated.segments());
        } catch (Exception e) {
            throw new IllegalArgumentException("812/810业务段XML编码失败", e);
        }
        if (context != null) {
            portArchive.capture(context, "MAP", "OUTPUT", "model", "XML", "SUCCESS", businessXml, "映射规则 v" + revision + "；提交给X12编码器的业务段XML模型");
            portArchive.capture(context, "X12", "INPUT", "model", "XML", "RECEIVED", businessXml, "X12实际输入业务段XML模型");
        }
        byte[] bytes;
        try {
            bytes = x12Envelope.generateXml(p, EdiEnum.DocType.INVOICE_810, businessXml);
        } catch (Exception e) {
            throw new IllegalArgumentException("810 X12段模型编码失败", e);
        }
        String x12Text = new String(bytes, StandardCharsets.UTF_8);
        if (context != null) {
            portArchive.capture(context, "X12", "OUTPUT", "x12", "X12", "GENERATED", x12Text, "已生成交换头、控制号与完整810报文；此阶段不代表已发送");
        }
        return new Preview(
                validated.invoiceNo(),
                validated.purchaseOrder(),
                validated.asnNumber(),
                validated.currency(),
                validated.linesSubtotal(),
                validated.sacNetAmount(),
                validated.taxAmount(),
                validated.totalAmount(),
                validated.lineCount(),
                validated.lines(),
                x12Text,
                "WORKFLOW_MAP_810_R" + revision,
                validated.segments());
    }

    private void verifyThreeWayMatch(
            String partnerCode, String usageIndicator, ValidatedInvoice invoice, BigDecimal tolerance) {
        if (invoice.purchaseOrder() == null || invoice.purchaseOrder().isBlank()) {
            throw new IllegalArgumentException("已开启订单匹配校验，发票必须填写采购订单号（PurchaseOrder / BIG04）");
        }
        var orders = slots == null
                ? List.<IOrder850Repository.ShipmentOrder>of()
                : slots.shipmentOrders(List.of(new IOrder850Repository.ShipmentOrderKey(partnerCode, invoice.purchaseOrder())));
        var envOrders = orders == null
                ? List.<IOrder850Repository.ShipmentOrder>of()
                : orders.stream()
                        .filter(o -> Objects.equals(o.job().usageIndicator(), usageIndicator))
                        .toList();
        List<OrderPriceItem> orderItems = envOrders.isEmpty()
                ? List.of()
                : Invoice810Validator.parseOrderPriceItems(envOrders.get(0).sourceXml(), invoice.purchaseOrder());

        List<ShipmentProgressPolicy.Notice> notices = List.of();
        if (shipments != null) {
            var states = shipments.forOrders(List.of(new IOrder856Repository.OrderKey(partnerCode, invoice.purchaseOrder())));
            notices = states.stream()
                    .filter(s -> Objects.equals(s.usageIndicator(), usageIndicator)
                            && Set.of("SENT", "WAITING_MDN", "UNCONFIRMED").contains(Objects.toString(s.status(), "").toUpperCase(Locale.ROOT)))
                    .map(s -> ShipmentProgressPolicy.notice(s.x12()))
                    .toList();
        }
        Map<String, BigDecimal> priorInvoiced = new LinkedHashMap<>();
        for (Job existing : repository.forOrders(List.of(new IInvoice810Repository.OrderKey(partnerCode, invoice.purchaseOrder())))) {
            if (!Objects.equals(existing.environment(), usageIndicator)) continue;
            if ("ERROR".equalsIgnoreCase(existing.status()) || "REJECTED".equalsIgnoreCase(existing.status())) continue;
            if (invoice.invoiceNo().equals(existing.invoiceNo())) continue;
            Invoice810Validator.parseInvoicedQuantitiesFromX12(existing.x12())
                    .forEach((k, qty) -> priorInvoiced.merge(k, qty, BigDecimal::add));
        }
        Invoice810Validator.validateThreeWayMatch(invoice, orderItems, notices, priorInvoiced, tolerance);
    }

    public Job receive(String code, String body) {
        return receive(code, null, body);
    }

    public Job receive(String code, String idempotencyKey, String body) {
        var config = repository.configuration(code);
        if (!workflowEnabled(code) || !config.enabled()) {
            throw new IllegalArgumentException("810工作流或Webhook端口已停用");
        }
        String execution = UUID.randomUUID().toString();
        String reference = "Webhook";
        try {
            reference = json.readTree(body).path("Invoice").path("InvoiceNo").asText("Webhook");
        } catch (Exception ignored) {
        }
        var context = portArchive == null ? null : portArchive.context(code, "810", execution, reference);
        if (context != null) {
            portArchive.capture(context, "WEBHOOK", "INPUT", "json", "JSON", "RECEIVED", body, "已通过端口鉴权的810发票请求体；不记录令牌");
        }
        Preview preview;
        try {
            preview = build(code, body, context, true);
        } catch (RuntimeException e) {
            if (context != null) {
                portArchive.capture(context, "WEBHOOK", "OUTPUT", "error", "JSON", "ERROR", null, "发票校验未通过，未进入发送队列：" + e.getMessage());
            }
            reportFailure(code, execution, reference, "INVOICE810_VALIDATION_ERROR", e.getMessage());
            throw e;
        }

        try {
            var partner = partners.get(code);
            String env = partner.getUsageIndicator() == null || partner.getUsageIndicator().isBlank()
                    ? "P"
                    : partner.getUsageIndicator();
            String fallbackKey = "INV:" + env + ":" + preview.invoiceNo();
            String cleanIdem = (idempotencyKey == null || idempotencyKey.isBlank())
                    ? (fallbackKey.matches("[A-Za-z0-9._:-]{3,128}")
                            ? fallbackKey
                            : ("INV:" + env + ":" + sha256(preview.invoiceNo()).substring(0, 32)))
                    : idempotencyKey.trim();
            if (cleanIdem.length() > 128 || !cleanIdem.matches("[A-Za-z0-9._:-]{3,128}")) {
                throw new IllegalArgumentException("Idempotency-Key 须为3至128位安全ASCII字符");
            }
            String canonical = json.writeValueAsString(canonical(MappingFormats.json(body)));
            String payloadHash = sha256(canonical + "\n" + env + "\n" + partner.getSelfIsaId() + "\n" + partner.getIsaId());
            long now = System.currentTimeMillis();
            var candidate = new Job(
                    execution,
                    code,
                    preview.invoiceNo(),
                    preview.purchaseOrder(),
                    preview.asnNumber(),
                    cleanIdem,
                    env,
                    payloadHash,
                    canonical,
                    preview.x12(),
                    config.autoSend() ? "QUEUED" : "READY",
                    null,
                    preview.totalAmount(),
                    preview.currency(),
                    preview.lineCount(),
                    preview.profile(),
                    "Webhook已接收并通过金额/三单核验，待发送810",
                    now,
                    now);
            var saved = repository.createOrGet(candidate);
            if (!saved.payloadHash().equals(candidate.payloadHash())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "同伙伴发票号或幂等键已存在不同账单内容，拒绝覆盖或重复开票");
            }
            if (context != null) {
                portArchive.capture(context, "WEBHOOK", "OUTPUT", "json", "JSON", "ACCEPTED", body, "已持久化810发票任务 " + saved.id() + "；不代表AS2已投递");
            }
            return saved;
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("810发票快照保存失败", e);
        }
    }

    public Page page(String code, int page, int size) {
        var p = partners.get(code);
        validatePage(page, size, null, null, null);
        return repository.browse(code, page, size, null, null, null, p.getUsageIndicator(), Set.of("*"));
    }

    public Page browse(
            String code,
            int page,
            int size,
            String invoiceNo,
            String poNumber,
            String status,
            String environment,
            Set<String> allowedPartners) {
        if (code != null && !code.isBlank()) {
            partners.get(code);
        }
        if (environment != null && !environment.isBlank() && !Set.of("T", "P").contains(environment)) {
            throw new IllegalArgumentException("环境必须为T或P");
        }
        validatePage(page, size, invoiceNo, poNumber, status);
        return repository.browse(code, page, size, invoiceNo, poNumber, status, environment, allowedPartners);
    }

    private static void validatePage(int page, int size, String invoiceNo, String poNumber, String status) {
        if (page < 1 || page > 100000 || size < 1 || size > 100) {
            throw new IllegalArgumentException("分页参数无效");
        }
        if (invoiceNo != null && invoiceNo.length() > 64) {
            throw new IllegalArgumentException("发票号筛选过长");
        }
        if (poNumber != null && poNumber.length() > 128) {
            throw new IllegalArgumentException("采购订单号筛选过长");
        }
        if (status != null && !status.isBlank() && !VALID_STATUSES.contains(status)) {
            throw new IllegalArgumentException("发票状态筛选无效");
        }
    }

    public Job get(String code, String id) {
        partners.get(code);
        return repository.get(code, id);
    }

    public List<Attempt> attempts(String code, String id) {
        partners.get(code);
        return repository.attempts(code, id);
    }

    public Job queue(String code, String id, boolean confirmed, String note) {
        var job = get(code, id);
        if (!workflowEnabled(code) || !repository.configuration(code).enabled() || !partners.get(code).isEnabled()) {
            throw new IllegalArgumentException("伙伴或810未启用");
        }
        OutboundDocumentPolicy.requireSendable(job.status(), confirmed, note);
        String msg = (note == null || note.isBlank()) ? "人工确认发送810发票" : "核对后发送810：" + note;
        if (!repository.queue(code, id, job.status(), msg)) {
            throw new IllegalArgumentException("发票任务状态已变化，请刷新");
        }
        return get(code, id);
    }

    @Scheduled(fixedDelay = 2000)
    public void poll() {
        for (var expired : repository.recoverAndReport(System.currentTimeMillis())) {
            notifyReplayOutcome(expired.partnerCode(), expired.id(), false, "810 发送租约过期，送达不明(UNCONFIRMED)");
        }
        for (var job : repository.candidates(16)) {
            if (workers.getQueue().remainingCapacity() == 0) break;
            try {
                workers.execute(() -> dispatch(job));
            } catch (RejectedExecutionException ignored) {
                break;
            }
        }
    }

    public void dispatch(Job job) {
        String owner = UUID.randomUUID().toString();
        boolean claimed = false;
        boolean transportStarted = false;
        try {
            if (!workflowEnabled(job.partnerCode())
                    || !repository.configuration(job.partnerCode()).enabled()
                    || !partners.get(job.partnerCode()).isEnabled()) {
                return;
            }
            if (!slots.acquireSlots(
                    job.partnerCode(),
                    owner,
                    settings.getConcurrency().getGlobal(),
                    settings.getConcurrency().getPerPartner(),
                    OutboundSendPolicy.LEASE_MS)) {
                return;
            }
            claimed = repository.claim(
                    job.partnerCode(), job.id(), owner, System.currentTimeMillis() + OutboundSendPolicy.LEASE_MS);
            if (!claimed || !repository.owns(job.id(), owner, System.currentTimeMillis())) {
                return;
            }
            var envelope = translation.parse(new ByteArrayInputStream(job.x12().getBytes(StandardCharsets.US_ASCII)));
            if (envelope.hasErrors()) {
                throw new IllegalArgumentException("冻结810报文信封无效");
            }
            OutboundDocumentPolicy.requireEnvelopeMatches(envelope.interchange(), partners.get(job.partnerCode()));
            transportStarted = true;
            var event = as2.sendInvoice(job.partnerCode(), job.x12().getBytes(StandardCharsets.US_ASCII));
            if (portArchive != null) {
                portArchive.linkExecutions(job.partnerCode(), "810", event.id(), job.id());
            }
            var result = OutboundSendPolicy.completed(event.status(), event.detail());
            repository.finish(job.id(), owner, result.state(), event.id(), result.detail());
            if ("WAITING_MDN".equals(event.status())) {
                as2.reconcileAsyncMdnIfFinalized(job.partnerCode(), event.id());
            } else if ("MDN_VERIFIED".equals(event.status()) || "SENT_NO_MDN".equals(event.status())) {
                notifyReplayOutcome(job.partnerCode(), job.id(), true, result.detail());
            } else {
                reportFailure(job.partnerCode(), job.id(), job.poNumber(), result.state(), result.detail());
                notifyReplayOutcome(job.partnerCode(), job.id(), false, result.detail());
            }
        } catch (Exception e) {
            log.warn("EDI_FAILURE stage=invoice810-send partner={} job={} evidence={}",
                    job.partnerCode(), job.id(), TechnicalFailure.capture(e));
            if (claimed) {
                var result = OutboundSendPolicy.failed(transportStarted);
                String errDetail = result.detail() + " (" + Objects.toString(e.getMessage(), e.getClass().getSimpleName()) + ")";
                repository.finish(job.id(), owner, result.state(), null, errDetail);
                reportFailure(job.partnerCode(), job.id(), job.poNumber(), result.state(), errDetail);
                notifyReplayOutcome(job.partnerCode(), job.id(), false, errDetail);
            }
        } finally {
            slots.releaseSlots(owner);
        }
    }

    @Override
    public List<com.yt.ai.config.GracefulExecutors.Pool> managedExecutors() {
        return List.of(com.yt.ai.config.GracefulExecutors.primary("invoice810-workers", workers));
    }

    @PreDestroy
    public void shutdown() {
        com.yt.ai.config.GracefulExecutors.shutdown(workers, "invoice810-workers", 15);
    }

    private JsonNode canonical(JsonNode value) {
        if (value.isObject()) {
            var sorted = json.createObjectNode();
            var keys = new TreeSet<String>();
            value.fieldNames().forEachRemaining(keys::add);
            keys.forEach(k -> sorted.set(k, canonical(value.get(k))));
            return sorted;
        }
        if (value.isArray()) {
            var array = json.createArrayNode();
            value.forEach(item -> array.add(canonical(item)));
            return array;
        }
        return value;
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
