package com.yt.ai.order856;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.as2.As2Runtime;
import com.yt.ai.as2.Order850Database;
import com.yt.ai.config.OrderWorkerSettings;
import com.yt.ai.domain.mapping.service.MappingFormats;
import com.yt.ai.domain.order.adapter.repository.IOrder850Repository;
import com.yt.ai.domain.order.model.Order850Models;
import com.yt.ai.domain.order856.adapter.repository.IOrder856Repository;
import com.yt.ai.domain.order856.adapter.repository.IOrder856Repository.*;
import com.yt.ai.domain.order856.service.Order856MappedTranslator;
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
public class Order856Service implements com.yt.ai.config.GracefulExecutors.Participant {
    public record ConfigurationView(boolean enabled, boolean autoSend, boolean tokenConfigured, String webhookPath) {}
    public record ConfigurationInput(boolean enabled, boolean autoSend, String webhookToken) {}
    public record Preview(String asnNumber, String purchaseOrder, String x12, String profile, List<X12Segment> businessSegments) {}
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
            hub.recordFailure(job.partnerCode(), "856", "ORDER_856", job.id(), job.asnNumber(), statusOrCode, detail);
        } catch (Exception ignored) {}
    }
    private void notifyReplayOutcome(String partnerCode, String jobId, boolean succeeded, String detail) {
        var hub = this.exceptionHub;
        if (hub == null || partnerCode == null || jobId == null) return;
        try {
            hub.recordReplayDeliveryOutcome(partnerCode, "ORDER_856", jobId, succeeded, detail);
        } catch (Exception ignored) {}
    }
    private final IOrder856Repository repository;
    private final PartnerConfigurationService partners;
    private final ObjectMapper json;
    private final ITranslationService translation;
    private final OutboundX12Envelope x12Envelope;
    private final As2Runtime as2;
    private final Order850Database slots;
    private final OrderWorkerSettings settings;
    private final WorkflowMappingService mapping;
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(2, 2, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(16), new ThreadPoolExecutor.AbortPolicy());
    public Order856Service(IOrder856Repository repository, PartnerConfigurationService partners, ObjectMapper json,
                           ITranslationService translation, As2Runtime as2, Order850Database slots, OrderWorkerSettings settings, WorkflowMappingService mapping) {
        this.mapping = mapping; this.repository = repository; this.partners = partners; this.json = json.copy().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
        this.translation = translation;
        this.x12Envelope = new OutboundX12Envelope(translation); this.as2 = as2; this.slots = slots; this.settings = settings;
    }
    public Workflow workflow(String code) { partners.get(code); return repository.workflow(code); }
    public Workflow attachWorkflow(String code) { partners.get(code); return repository.attachWorkflow(code); }
    public Workflow updateWorkflow(String code, boolean enabled, int revision) {
        partners.get(code);
        if (!repository.updateWorkflow(code, enabled, revision)) throw new IllegalArgumentException("856工作流版本已变化或尚未添加，请刷新");
        return repository.workflow(code);
    }
    private void requireWebhook(String code) {
        if (repository.workflow(code) == null) throw new IllegalArgumentException("请先在工作流模块添加856工作流，才能配置Webhook端口");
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
        return new ConfigurationView(c.enabled(), c.autoSend(), !c.tokenHash().isEmpty(), "/api/webhooks/partners/" + code + "/order856");
    }
    public ConfigurationView configure(String code, ConfigurationInput input) {
        partners.get(code);
        requireWebhook(code);
        String hash = repository.configuration(code).tokenHash();
        if (input.webhookToken() != null && !input.webhookToken().isBlank()) {
            if (!input.webhookToken().matches("[A-Za-z0-9_-]{32,128}")) throw new IllegalArgumentException("Webhook令牌须为32至128位字母、数字、下划线或短横线");
            hash = hash(input.webhookToken());
        }
        if (input.enabled() && hash.isEmpty()) throw new IllegalArgumentException("启用856前请设置Webhook令牌");
        repository.configure(code, new Configuration(input.enabled(), input.autoSend(), hash));
        return configuration(code);
    }
    public void authenticate(String code, String authorization) {
        var c = repository.configuration(code);
        String token = authorization != null && authorization.startsWith("Bearer ") ? authorization.substring(7) : "";
        if (!workflowEnabled(code) || !c.enabled() || c.tokenHash().isEmpty() || token.length() > 128 || !MessageDigest.isEqual(c.tokenHash().getBytes(StandardCharsets.US_ASCII), hash(token).getBytes(StandardCharsets.US_ASCII)))
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Webhook未启用或令牌错误");
    }
    public Preview preview(String code, String body) { return build(code, body); }
    private Preview build(String code,String body) { return build(code,body,null); }
    private Preview build(String code, String body,WorkflowPortArchive.Context context) {
        var p = partners.get(code);
        if (!p.isEnabled()) throw new IllegalArgumentException("交易伙伴未启用");
        if (!"00401".equals(p.getX12Version()) || !"004010".equals(p.getGsVersion()))
            throw new IllegalArgumentException("856当前仅支持004010，需检查伙伴ISA/GS版本");
        var d = new X12Delimiters(p.getElementSeparator() == 0 ? '*' : p.getElementSeparator(), p.getSegmentTerminator() == 0 ? '~' : p.getSegmentTerminator(), p.getComponentSeparator() == 0 ? '>' : p.getComponentSeparator(), null);
        // MAP: validate and map JSON business fields into 856 segments.
        List<X12Segment> segments;
        int revision;
        Order856MappedTranslator.Shipment c;
        try {
            MappingFormats.json(body); // Webhook input is JSON, independent of the uploaded source template.
            var config = mapping.get(code, "856");
            revision = config.revision();
            if(context!=null) portArchive.capture(context,"MAP","INPUT","json","JSON","RECEIVED",body,"Webhook送入MAP的JSON原文");
            var result = mapping.preview(code, "856", body, config);
            c = Order856MappedTranslator.translate(result.json(), d);
            segments = c.segments();
        } catch (Exception e) {
            if(context!=null) portArchive.capture(context,"MAP","OUTPUT","error","XML","ERROR",null,"MAP转换失败："+e.getMessage());
            if(e instanceof IllegalArgumentException invalid) throw invalid;
            throw new IllegalArgumentException("856 MAP转换失败，请检查JSON与映射模板", e);
        }
        // X12: shared partner envelope, control numbers, segment counts and wire validation.
        String businessXml;
        try { businessXml=X12BusinessXmlCodec.write(segments); }
        catch(Exception e) { throw new IllegalArgumentException("X12业务段XML编码失败",e); }
        if(context!=null) {
            portArchive.capture(context,"MAP","OUTPUT","model","XML","SUCCESS",businessXml,"映射规则 v"+revision+"；提交给X12编码器的业务段XML模型");
            portArchive.capture(context,"X12","INPUT","model","XML","RECEIVED",businessXml,"X12实际输入业务段XML模型");
        }
        byte[] bytes;
        try { bytes = x12Envelope.generateXml(p, EdiEnum.DocType.ASN_856, businessXml); }
        catch (Exception e) { throw new IllegalArgumentException("X12段模型编码失败",e); }
        if(context!=null) portArchive.capture(context,"X12","OUTPUT","x12","X12","GENERATED",new String(bytes,StandardCharsets.UTF_8),"已生成交换头、控制号与完整报文；此阶段不代表已发送");
        return new Preview(c.asnNumber(), c.purchaseOrder(), new String(bytes, StandardCharsets.UTF_8), "WORKFLOW_MAP_856_R" + revision, segments);
    }
    public Job receive(String code, String body) {
        var config = repository.configuration(code);
        if (!workflowEnabled(code) || !config.enabled()) throw new IllegalArgumentException("856工作流或Webhook端口已停用");
        String execution=UUID.randomUUID().toString();
        String reference="Webhook";
        try { reference=json.readTree(body).path("ASN").path("DistributorOrderId").asText("Webhook"); } catch(Exception ignored) { /* Invalid bodies are still recorded at the inlet. */ }
        var context=portArchive==null?null:portArchive.context(code,"856",execution,reference);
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
            var candidate = new Job(execution, code, preview.asnNumber(), preview.purchaseOrder(), hash(canonical + "\n" + partners.get(code).getUsageIndicator() + "\n" + partners.get(code).getSelfIsaId() + "\n" + partners.get(code).getIsaId()), canonical, preview.x12(), config.autoSend() ? "QUEUED" : "READY", null, "Webhook已接收并校验，待发送856", now, now,preview.profile());
            var saved = repository.createOrGet(candidate);
            if (!saved.payloadHash().equals(candidate.payloadHash()) && !sameLegacyNotification(saved, canonical)) throw new ResponseStatusException(HttpStatus.CONFLICT, "同伙伴AsnNumber已存在不同发货内容，未覆盖或发送；更正订单需约定版本协议");
            if(context!=null) portArchive.capture(context,"WEBHOOK","OUTPUT","json","JSON","ACCEPTED",body,"已送入MAP并持久化任务 "+saved.id()+"；不代表AS2已投递");
            return saved;
        } catch (RuntimeException e) { throw e; }
        catch (Exception e) { throw new IllegalStateException("856快照保存失败", e); }
    }
    public Page page(String code, int page, int size) {
        partners.get(code);
        if (page < 1 || page > 100000 || size < 1 || size > 100) throw new IllegalArgumentException("分页参数无效");
        return repository.browse(code,page,size,null,null,partners.get(code).getUsageIndicator());
    }
    public Page page(String code,int page,int size,String po,String status) {
        partners.get(code);
        validatePage(page,size,po,status);
        return repository.browse(code,page,size,po==null?"":po.trim(),status,partners.get(code).getUsageIndicator());
    }
    public Page browse(String code,int page,int size,String po,String status) {
        if(code!=null&&!code.isBlank()) partners.get(code);
        validatePage(page,size,po,status);
        return repository.browse(code,page,size,po==null?"":po.trim(),status);
    }
    public Page browse(String code,int page,int size,String po,String status,String environment) {
        return browse(code,page,size,po,status,environment,null);
    }
    public Page browse(String code,int page,int size,String po,String status,String environment,java.util.Set<String> allowedPartners) {
        if(environment!=null&&!environment.isBlank()&&!Set.of("T","P").contains(environment)) throw new IllegalArgumentException("环境必须为T或P");
        if(code!=null&&!code.isBlank()) partners.get(code);
        validatePage(page,size,po,status);
        return repository.browse(code,page,size,po==null?"":po.trim(),status,(environment==null||environment.isBlank())?null:environment,allowedPartners);
    }
    private static void validatePage(int page,int size,String po,String status) {
        if(page<1||page>100000||size<1||size>100) throw new IllegalArgumentException("分页参数无效");
        if(po!=null&&po.length()>128) throw new IllegalArgumentException("订单号过长");
        if(status!=null&&!status.isBlank()&&!Set.of("READY","QUEUED","SENDING","WAITING_MDN","SENT","ERROR","UNCONFIRMED").contains(status)) throw new IllegalArgumentException("发货回传状态无效");
    }
    public record ShipmentState(String label,String deliveryStatus,String id,long updatedAt,int notices,
                                ShipmentProgressPolicy.Progress progress) {}
    public record ShipmentDetail(Job job, ShipmentProgressPolicy.Notice shipment,
                                 ShipmentProgressPolicy.Progress progress) {}
    public ShipmentDetail detail(String code,String id) {
        var job=get(code,id);
        var notice=ShipmentProgressPolicy.notice(job.x12());
        var key=new OrderKey(code,job.purchaseOrder());
        return new ShipmentDetail(job,notice,progress(List.of(key)).get(progressKey(code,job.purchaseOrder(),notice.usageIndicator())));
    }
    public Map<String,ShipmentProgressPolicy.Progress> progress(List<OrderKey> keys) {
        return progress(keys,repository.forOrders(keys));
    }
    private static String progressKey(String partner,String po,String usage) { return partner+"\u0000"+po+"\u0000"+usage; }
    private Map<String,ShipmentProgressPolicy.Progress> progress(List<OrderKey> keys,List<ShipmentReceiptState> states) {
        var originals=slots.shipmentOrders(keys.stream().map(k -> new IOrder850Repository.ShipmentOrderKey(k.partnerCode(),k.purchaseOrder())).toList());
        if(originals==null) originals=List.of();
        var result=new HashMap<String,ShipmentProgressPolicy.Progress>();
        for(var key:keys) for(String usage:List.of("P","T")) {
            var matching=originals.stream().filter(o -> o.job().partnerCode().equals(key.partnerCode()) && o.job().orderId().equals(key.purchaseOrder()) && usage.equals(o.job().usageIndicator())).toList();
            var notices=states.stream().filter(state -> state.partnerCode().equals(key.partnerCode()) && state.purchaseOrder().equals(key.purchaseOrder()) && usage.equals(state.usageIndicator()))
                .map(state -> ShipmentProgressPolicy.notice(state.x12())).toList();
            var ordered=matching.isEmpty()?List.<ShipmentProgressPolicy.Item>of():ShipmentProgressPolicy.ordered(matching.get(0).sourceXml(),key.purchaseOrder());
            String issue=matching.isEmpty()?"未找到同伙伴、同测试/生产环境的850订单":matching.stream().map(o -> o.job().payloadHash()).distinct().count()>1?"同采购订单号存在不同850版本，需先核对订购数量":"";
            result.put(progressKey(key.partnerCode(),key.purchaseOrder(),usage),ShipmentProgressPolicy.progress(ordered,notices,issue));
        }
        return result;
    }
    public Map<String,ShipmentState> currentStates(List<Order850Models.Job> orders) {
        var keys=orders.stream().map(order->new OrderKey(order.partnerCode(),order.orderId())).distinct().toList();
        var states=repository.forOrders(keys);
        var progress=progress(keys,states);
        var result=new HashMap<String,ShipmentState>();
        for(var order:orders) {
            var matches=states.stream().filter(state->state.partnerCode().equals(order.partnerCode())&&state.purchaseOrder().equals(order.orderId())&&Objects.equals(state.usageIndicator(),order.usageIndicator())).toList();
            var p=progress.get(progressKey(order.partnerCode(),order.orderId(),order.usageIndicator()));
            var latest=matches.isEmpty()?null:matches.get(0);
            result.put(order.id(),new ShipmentState(p==null?"无法核对":p.label(),latest==null?"":latest.status(),latest==null?"":latest.id(),latest==null?0:latest.updatedAt(),matches.size(),p));
        }
        return result;
    }
    public Job get(String code, String id) { partners.get(code); return repository.get(code, id); }
    public List<Attempt> attempts(String code, String id) { partners.get(code); return repository.attempts(code, id); }
    public Job queue(String code, String id, boolean confirmed, String note) {
        var job = get(code, id);
        if (!workflowEnabled(code) || !repository.configuration(code).enabled() || !partners.get(code).isEnabled()) throw new IllegalArgumentException("伙伴或856未启用");
        if (!confirmed) throw new IllegalArgumentException("请明确确认发送856");
        OutboundDocumentPolicy.requireSendable(job.status(), true, note);
        if (!repository.queue(code, id, job.status(), note == null || note.isBlank() ? "人工确认发送856" : "核对后发送：" + note)) throw new IllegalArgumentException("任务状态已变化，请刷新");
        return get(code, id);
    }
    @Scheduled(fixedDelay = 2000)
    public void poll() {
        for (var expired : repository.recoverAndReport(System.currentTimeMillis())) {
            notifyReplayOutcome(expired.partnerCode(), expired.id(), false, "856 发送租约过期，送达不明(UNCONFIRMED)");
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
            if (envelope.hasErrors()) throw new IllegalArgumentException("冻结856报文信封无效");
            OutboundDocumentPolicy.requireEnvelopeMatches(envelope.interchange(), partners.get(job.partnerCode()));
            transportStarted = true;
            var event = as2.sendShipNotice(job.partnerCode(), job.x12().getBytes(StandardCharsets.US_ASCII));
            if(portArchive!=null)portArchive.linkExecutions(job.partnerCode(),"856",event.id(),job.id());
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
            log.warn("EDI_FAILURE stage=order856-send partner={} job={} evidence={}", job.partnerCode(), job.id(), TechnicalFailure.capture(e));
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
        return List.of(com.yt.ai.config.GracefulExecutors.primary("order856-workers", workers));
    }
    @PreDestroy
    public void shutdown() { com.yt.ai.config.GracefulExecutors.shutdown(workers, "order856-workers", 15); }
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
