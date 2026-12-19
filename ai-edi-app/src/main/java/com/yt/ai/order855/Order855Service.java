package com.yt.ai.order855;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.as2.As2Runtime;
import com.yt.ai.as2.Order850Database;
import com.yt.ai.config.OrderWorkerSettings;
import com.yt.ai.domain.mapping.service.MappingFormats;
import com.yt.ai.domain.order.model.Order850Models;
import com.yt.ai.domain.order855.adapter.repository.IOrder855Repository;
import com.yt.ai.domain.order855.adapter.repository.IOrder855Repository.*;
import com.yt.ai.domain.order855.model.OrderConfirmation;
import com.yt.ai.domain.order855.service.Order855MappedValidator;
import com.yt.ai.domain.order855.service.Order855Policy;
import com.yt.ai.domain.order855.service.Order855Translator;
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
import jakarta.annotation.PreDestroy;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.concurrent.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Slf4j
@Service
public class Order855Service implements com.yt.ai.config.GracefulExecutors.Participant {
    public record ConfigurationView(boolean enabled, boolean autoSend, boolean tokenConfigured, String webhookPath) {}
    public record ConfigurationInput(boolean enabled, boolean autoSend, String webhookToken) {}
    public record Preview(String orderId, String purchaseOrder, String x12, String profile, List<X12Segment> businessSegments) {}
    private WorkflowPortArchive portArchive;
    @Autowired
    void attachPortArchive(WorkflowPortArchive archive) { this.portArchive=archive; }
    private volatile com.yt.ai.ops.ExceptionHubService exceptionHub;
    @Autowired(required = false)
    void attachExceptionHub(com.yt.ai.ops.ExceptionHubService hub) { this.exceptionHub = hub; }
    private void reportFailure(Job job, String statusOrCode, String detail) {
        var hub = this.exceptionHub;
        if (hub == null || job == null) return;
        try {
            hub.recordFailure(job.partnerCode(), "855", "ORDER_855", job.id(), job.orderId(), statusOrCode, detail);
        } catch (Exception ignored) {}
    }
    private void notifyReplayOutcome(String partnerCode, String jobId, boolean succeeded, String detail) {
        var hub = this.exceptionHub;
        if (hub == null || partnerCode == null || jobId == null) return;
        try {
            hub.recordReplayDeliveryOutcome(partnerCode, "ORDER_855", jobId, succeeded, detail);
        } catch (Exception ignored) {}
    }
    private final IOrder855Repository repository;
    private final PartnerConfigurationService partners;
    private final ObjectMapper json;
    private final ITranslationService translation;
    private final OutboundX12Envelope x12Envelope;
    private final As2Runtime as2;
    private final Order850Database slots;
    private final OrderWorkerSettings settings;
    private final WorkflowMappingService mapping;
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(2, 2, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(16), new ThreadPoolExecutor.AbortPolicy());
    public Order855Service(IOrder855Repository repository, PartnerConfigurationService partners, ObjectMapper json,
                           ITranslationService translation, As2Runtime as2, Order850Database slots, OrderWorkerSettings settings, WorkflowMappingService mapping) {
        this.mapping = mapping; this.repository = repository; this.partners = partners; this.json = json.copy().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
        this.translation = translation;
        this.x12Envelope = new OutboundX12Envelope(translation); this.as2 = as2; this.slots = slots; this.settings = settings;
    }
    public Workflow workflow(String code) { partners.get(code); return repository.workflow(code); }
    public Workflow attachWorkflow(String code) { partners.get(code); return repository.attachWorkflow(code); }
    public Workflow updateWorkflow(String code, boolean enabled, int revision) {
        partners.get(code);
        if (!repository.updateWorkflow(code, enabled, revision)) throw new IllegalArgumentException("855工作流版本已变化或尚未添加，请刷新");
        return repository.workflow(code);
    }
    private void requireWebhook(String code) {
        if (repository.workflow(code) == null) throw new IllegalArgumentException("请先在工作流模块添加855工作流，才能配置Webhook端口");
    }
    private boolean workflowEnabled(String code) {
        var workflow = repository.workflow(code);
        return workflow != null && workflow.enabled();
    }
    /** Internal migration port; never included in management responses. */
    public String webhookTokenHash(String code) { partners.get(code); return repository.configuration(code).tokenHash(); }
    public ConfigurationView configuration(String code) {
        partners.get(code);
        requireWebhook(code);
        var c = repository.configuration(code);
        return new ConfigurationView(c.enabled(), c.autoSend(), !c.tokenHash().isEmpty(), "/api/webhooks/partners/" + code + "/order855");
    }
    public ConfigurationView configure(String code, ConfigurationInput input) {
        partners.get(code);
        requireWebhook(code);
        String hash = repository.configuration(code).tokenHash();
        if (input.webhookToken() != null && !input.webhookToken().isBlank()) {
            if (!input.webhookToken().matches("[A-Za-z0-9_-]{32,128}")) throw new IllegalArgumentException("Webhook令牌须为32至128位字母、数字、下划线或短横线");
            hash = hash(input.webhookToken());
        }
        if (input.enabled() && hash.isEmpty()) throw new IllegalArgumentException("启用855前请设置Webhook令牌");
        repository.configure(code, new Configuration(input.enabled(), input.autoSend(), hash));
        return configuration(code);
    }
    public void authenticate(String code, String authorization) {
        var c = repository.configuration(code);
        String token = authorization != null && authorization.startsWith("Bearer ") ? authorization.substring(7) : "";
        if (!workflowEnabled(code) || !c.enabled() || c.tokenHash().isEmpty() || token.length() > 128 || !MessageDigest.isEqual(c.tokenHash().getBytes(StandardCharsets.US_ASCII), hash(token).getBytes(StandardCharsets.US_ASCII)))
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Webhook未启用或令牌错误");
    }
    public record MappingProfile(String profile, String inputFormat, String outputFormat, boolean editable, List<Order855Translator.Rule> rules) {}
    public MappingProfile mapping(String code) {
        partners.get(code); requireWebhook(code);
        var config = mapping.get(code, "855");
        return new MappingProfile("WORKFLOW_MAP_855_R" + config.revision(), "JSON", "X12业务段", true, config.rules().stream().map(r -> new Order855Translator.Rule(r.source(), r.target())).toList());
    }
    public Preview preview(String code, String body) { return build(code, body); }
    private Preview build(String code,String body) { return build(code,body,null); }
    private Preview build(String code, String body,WorkflowPortArchive.Context context) {
        var p = partners.get(code);
        if (!p.isEnabled()) throw new IllegalArgumentException("交易伙伴未启用");
        if (!"00401".equals(p.getX12Version()) || !"004010".equals(p.getGsVersion()))
            throw new IllegalArgumentException("855当前仅支持004010，需检查伙伴ISA/GS版本");
        var d = new X12Delimiters(p.getElementSeparator() == 0 ? '*' : p.getElementSeparator(), p.getSegmentTerminator() == 0 ? '~' : p.getSegmentTerminator(), p.getComponentSeparator() == 0 ? '>' : p.getComponentSeparator(), null);
        // MAP: validate and map JSON business fields into 855 segments.
        List<X12Segment> segments;
        int revision;
        try {
            MappingFormats.json(body); // Webhook input is JSON, independent of the uploaded source template.
            var config = mapping.get(code, "855");
            revision = config.revision();
            if(context!=null) portArchive.capture(context,"MAP","INPUT","json","JSON","RECEIVED",body,"Webhook送入MAP的JSON原文");
            var result = mapping.preview(code, "855", body, config);
            segments = MappingFormats.segments(result.json(), d);
        } catch (Exception e) {
            if(context!=null) portArchive.capture(context,"MAP","OUTPUT","error","XML","ERROR",null,"MAP转换失败："+e.getMessage());
            if(e instanceof IllegalArgumentException invalid) throw invalid;
            throw new IllegalArgumentException("855 MAP转换失败，请检查JSON与映射模板", e);
        }
        var c = Order855MappedValidator.validate(segments, d);
        // X12: shared partner envelope, control numbers, segment counts and wire validation.
        String businessXml;
        try { businessXml=X12BusinessXmlCodec.write(segments); }
        catch(Exception e) { throw new IllegalArgumentException("X12业务段XML编码失败",e); }
        if(context!=null) {
            portArchive.capture(context,"MAP","OUTPUT","model","XML","SUCCESS",businessXml,"映射规则 v"+revision+"；提交给X12编码器的业务段XML模型");
            portArchive.capture(context,"X12","INPUT","model","XML","RECEIVED",businessXml,"X12实际输入业务段XML模型");
        }
        byte[] bytes;
        try { bytes = x12Envelope.generateXml(p, EdiEnum.DocType.PO_ACK_855, businessXml); }
        catch (Exception e) { throw new IllegalArgumentException("X12段模型编码失败",e); }
        if(context!=null) portArchive.capture(context,"X12","OUTPUT","x12","X12","GENERATED",new String(bytes,StandardCharsets.UTF_8),"已生成交换头、控制号与完整报文；此阶段不代表已发送");
        return new Preview(c.orderId(), c.distributor().purchaseOrder(), new String(bytes, StandardCharsets.UTF_8), "WORKFLOW_MAP_855_R" + revision, segments);
    }
    public Job receive(String code, String body) {
        var config = repository.configuration(code);
        if (!workflowEnabled(code) || !config.enabled()) throw new IllegalArgumentException("855工作流或Webhook端口已停用");
        String execution=UUID.randomUUID().toString();
        String reference="Webhook";
        try { reference=json.readTree(body).path("OrderConfirmation").path("DistributorOrderId").asText("Webhook"); } catch(Exception ignored) { /* Invalid bodies are still recorded at the inlet. */ }
        var context=portArchive==null?null:portArchive.context(code,"855",execution,reference);
        if(context!=null) portArchive.capture(context,"WEBHOOK","INPUT","json","JSON","RECEIVED",body,"已通过端口鉴权的请求体；不记录令牌");
        Preview preview;
        try { preview=build(code,body,context); }
        catch(RuntimeException e) {
            if(context!=null) portArchive.capture(context,"WEBHOOK","OUTPUT","error","JSON","ERROR",null,"通知未进入发送队列："+e.getMessage());
            throw e;
        }
        try {
            String canonical = json.writeValueAsString(canonical(MappingFormats.json(body)));
            long now = System.currentTimeMillis();
            var candidate = new Job(execution, code, preview.orderId(), preview.purchaseOrder(), hash(canonical + "\n" + partners.get(code).getUsageIndicator() + "\n" + partners.get(code).getSelfIsaId() + "\n" + partners.get(code).getIsaId()), canonical, preview.x12(), config.autoSend() ? "QUEUED" : "READY", null, "Webhook已接收并校验，待发送855", now, now);
            var saved = repository.createOrGet(candidate);
            if (!saved.payloadHash().equals(candidate.payloadHash()) && !sameLegacyNotification(saved, canonical)) throw new ResponseStatusException(HttpStatus.CONFLICT, "同伙伴OrderId已存在不同确认内容，未覆盖或发送；更正订单需约定版本协议");
            if(context!=null) portArchive.capture(context,"WEBHOOK","OUTPUT","json","JSON","ACCEPTED",body,"已送入MAP并持久化任务 "+saved.id()+"；不代表AS2已投递");
            return saved;
        } catch (RuntimeException e) { throw e; }
        catch (Exception e) { throw new IllegalStateException("855快照保存失败", e); }
    }
    public Page page(String code, int page, int size) {
        partners.get(code);
        if (page < 1 || page > 100000 || size < 1 || size > 100) throw new IllegalArgumentException("分页参数无效");
        return repository.browse(code, page, size, null, null, partners.get(code).getUsageIndicator());
    }
    /** Historical confirmations remain visible independently of the current workflow and original 850. */
    public Page browse(String code, int page, int size, String purchaseOrder, String status) {
        if (code != null && !code.isBlank()) partners.get(code);
        if (page < 1 || page > 100000 || size < 1 || size > 100) throw new IllegalArgumentException("分页参数无效");
        if (purchaseOrder != null && purchaseOrder.length() > 128) throw new IllegalArgumentException("采购订单号过长");
        if (status != null && !status.isBlank() && !Set.of("READY", "QUEUED", "SENDING", "WAITING_MDN", "SENT", "ERROR", "UNCONFIRMED").contains(status))
            throw new IllegalArgumentException("投递状态无效");
        return repository.browse(code, page, size, purchaseOrder == null ? "" : purchaseOrder.trim(), status);
    }
    public Page browse(String code, int page, int size, String purchaseOrder, String status, String environment) {
        return browse(code, page, size, purchaseOrder, status, environment, null);
    }
    public Page browse(String code, int page, int size, String purchaseOrder, String status, String environment, java.util.Set<String> allowedPartners) {
        if (environment == null || environment.isBlank()) {
            browseValidation(code, page, size, purchaseOrder, status);
            return repository.browse(code, page, size, purchaseOrder == null ? "" : purchaseOrder.trim(), status, null, allowedPartners);
        }
        if (!Set.of("T","P").contains(environment)) throw new IllegalArgumentException("环境必须为T或P");
        browseValidation(code,page,size,purchaseOrder,status);
        return repository.browse(code,page,size,purchaseOrder,status,environment,allowedPartners);
    }
    private void browseValidation(String code,int page,int size,String purchaseOrder,String status) {
        // The existing browse contract owns validation; no records are mutated by this read.
        if (code != null && !code.isBlank()) partners.get(code);
        if (page<1 || page>100000 || size<1 || size>100) throw new IllegalArgumentException("分页参数无效");
        if (purchaseOrder!=null && purchaseOrder.length()>128) throw new IllegalArgumentException("采购订单号过长");
        if (status!=null && !status.isBlank() && !Set.of("READY","QUEUED","SENDING","WAITING_MDN","SENT","ERROR","UNCONFIRMED").contains(status)) throw new IllegalArgumentException("状态无效");
    }
    public record CurrentState(String label, String confirmationStatus, String deliveryStatus,
                               String confirmationId, String detail, Long updatedAt) {}
    /** One batch query per order page; never match across partner or test/production context. */
    public Map<String, CurrentState> currentStates(List<Order850Models.Job> orders) {
        var keys = orders.stream().map(o -> new OrderKey(o.partnerCode(), o.orderId())).distinct().toList();
        var confirmations = repository.forOrders(keys);
        var result = new HashMap<String, CurrentState>();
        for (var order : orders) {
            ConfirmationState matched = null;
            for (var confirmation : confirmations) {
                if (!confirmation.partnerCode().equals(order.partnerCode()) || !confirmation.purchaseOrder().equals(order.orderId())) continue;
                if (Objects.equals(confirmation.usageIndicator(), order.usageIndicator())) { matched = confirmation; break; }
            }
            String label = Order855Policy.currentOrderLabel(order.status(), matched == null ? null : matched.status());
            result.put(order.id(), matched == null
                    ? new CurrentState(label, null, null, null, "依据850同步记录；尚未收到关联855确认", null)
                    : new CurrentState(label, "AC", matched.status(), matched.id(), matched.detail(), matched.updatedAt()));
        }
        return result;
    }
    public Job get(String code, String id) { partners.get(code); return repository.get(code, id); }
    public List<Attempt> attempts(String code, String id) { partners.get(code); return repository.attempts(code, id); }
    public Job queue(String code, String id, boolean confirmed, String note) {
        var job = get(code, id);
        if (!workflowEnabled(code) || !repository.configuration(code).enabled() || !partners.get(code).isEnabled()) throw new IllegalArgumentException("伙伴或855未启用");
        OutboundDocumentPolicy.requireSendable(job.status(), confirmed, note);
        if (!repository.queue(code, id, job.status(), note == null || note.isBlank() ? "人工确认发送855" : "核对后发送：" + note)) throw new IllegalArgumentException("任务状态已变化，请刷新");
        return get(code, id);
    }
    @Scheduled(fixedDelay = 2000)
    public void poll() {
        for (var expired : repository.recoverAndReport(System.currentTimeMillis())) {
            notifyReplayOutcome(expired.partnerCode(), expired.id(), false, "855 发送租约过期，送达不明(UNCONFIRMED)");
        }
        for (var job : repository.candidates(16)) {
            if (workers.getQueue().remainingCapacity() == 0) break;
            try { workers.execute(() -> dispatch(job)); }
            catch (RejectedExecutionException ignored) { break; }
        }
    }
    void dispatch(Job job) {
        String owner = UUID.randomUUID().toString();
        boolean claimed = false, transportStarted = false;
        try {
            if (!workflowEnabled(job.partnerCode()) || !repository.configuration(job.partnerCode()).enabled() || !partners.get(job.partnerCode()).isEnabled()) return;
            if (!slots.acquireSlots(job.partnerCode(), owner, settings.getConcurrency().getGlobal(), settings.getConcurrency().getPerPartner(), OutboundSendPolicy.LEASE_MS)) return;
            claimed = repository.claim(job.partnerCode(), job.id(), owner, System.currentTimeMillis() + OutboundSendPolicy.LEASE_MS);
            if (!claimed || !repository.owns(job.id(), owner, System.currentTimeMillis())) return;
            var envelope = translation.parse(new ByteArrayInputStream(job.x12().getBytes(StandardCharsets.US_ASCII)));
            if (envelope.hasErrors()) throw new IllegalArgumentException("冻结855报文信封无效");
            OutboundDocumentPolicy.requireEnvelopeMatches(envelope.interchange(), partners.get(job.partnerCode()));
            transportStarted = true;
            var event = as2.sendOrderConfirmation(job.partnerCode(), job.x12().getBytes(StandardCharsets.US_ASCII));
            if(portArchive!=null)portArchive.linkExecutions(job.partnerCode(),"855",event.id(),job.id());
            var result = OutboundSendPolicy.completed(event.status(), event.detail());
            repository.finish(job.id(), owner, result.state(), event.id(), result.detail());
            if ("WAITING_MDN".equals(event.status())) {
                as2.reconcileAsyncMdnIfFinalized(job.partnerCode(), event.id());
            } else if ("MDN_VERIFIED".equals(event.status()) || "SENT_NO_MDN".equals(event.status())) {
                notifyReplayOutcome(job.partnerCode(), job.id(), true, result.detail());
            } else {
                reportFailure(job, result.state(), result.detail());
                notifyReplayOutcome(job.partnerCode(), job.id(), false, result.detail());
            }
        } catch (Exception e) {
            log.warn("EDI_FAILURE stage=order855-send partner={} job={} evidence={}", job.partnerCode(), job.id(), TechnicalFailure.capture(e));
            if (claimed) {
                var result = OutboundSendPolicy.failed(transportStarted);
                repository.finish(job.id(), owner, result.state(), null, result.detail());
                String errDetail = result.detail() + " (" + Objects.toString(e.getMessage(), e.getClass().getSimpleName()) + ")";
                reportFailure(job, result.state(), errDetail);
                notifyReplayOutcome(job.partnerCode(), job.id(), false, errDetail);
            }
        } finally { slots.releaseSlots(owner); }
    }
    @Override
    public List<com.yt.ai.config.GracefulExecutors.Pool> managedExecutors() {
        return List.of(com.yt.ai.config.GracefulExecutors.primary("order855-workers", workers));
    }
    @PreDestroy
    public void shutdown() { com.yt.ai.config.GracefulExecutors.shutdown(workers, "order855-workers", 15); }
    private JsonNode canonical(JsonNode value) {
        if (value.isObject()) {
            var sorted = json.createObjectNode();
            var keys = new TreeSet<String>(); value.fieldNames().forEachRemaining(keys::add);
            keys.forEach(key -> sorted.set(key, canonical(value.get(key)))); return sorted;
        }
        if (value.isArray()) { var array = json.createArrayNode(); value.forEach(item -> array.add(canonical(item))); return array; }
        return value;
    }
    /** Older jobs hashed a typed JSON property order. Compare values and the frozen identity on retry. */
    private boolean sameLegacyNotification(Job saved, String body) {
        try {
            if (!json.writeValueAsString(canonical(MappingFormats.json(saved.json()))).equals(body)) return false;
            var parsed = translation.parse(new ByteArrayInputStream(saved.x12().getBytes(StandardCharsets.US_ASCII)));
            if (parsed.hasErrors()) return false;
            OutboundDocumentPolicy.requireEnvelopeMatches(parsed.interchange(), partners.get(saved.partnerCode()));
            return true;
        } catch (Exception e) { return false; }
    }
    private static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
