package com.yt.ai.as2;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yt.ai.config.As2Settings;
import com.yt.ai.domain.mapping.adapter.repository.IWorkflowMappingRepository;
import com.yt.ai.domain.mapping.service.GenericXmlMappingEngine;
import com.yt.ai.domain.mapping.service.MappingFormats;
import com.yt.ai.domain.mapping.service.OrderMappingEngine;
import com.yt.ai.domain.order.adapter.repository.IOrder850Repository;
import com.yt.ai.domain.order.model.Order850Models;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.domain.translation.service.ITranslationService;
import com.yt.ai.domain.translation.service.Order850Translator;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import com.yt.ai.types.enums.OrderJobState;
import com.yt.ai.types.observability.TechnicalFailure;
import com.yt.ai.workflow.WorkflowPortArchive;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.math.BigDecimal;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.DependsOn;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import static com.yt.ai.as2.OrderDispatchIntent.*;

/**
 * Database-backed queue with bounded workers and fenced dispatch. No automatic uncertain retries.
 */
@Slf4j
@Service
@DependsOn("configurationWriterLease")
public class Order850Runtime extends Order850Models {

    public static final String LEGACY_ENDPOINT = "https://test-open-api.cht-group.net/srm/yangteng-trading-platform-service/order/sync";

    public static final String TEST_ENDPOINT = LEGACY_ENDPOINT;

    public static final String BATCH_TEST_ENDPOINT = "https://test-open-api.cht-group.net/srm/yangteng-trading-platform-service/order/inner/orderSyncToOms";

    private HttpNode savedHttpNode(String code) throws Exception {
        return configurationStore.savedHttpNode(code);
    }

    private HttpNode httpNode(String code, Configuration c) throws Exception {
        return configurationStore.httpNode(code, c);
    }

    public HttpNodeView httpConfiguration(String code) throws Exception {
        return configurationStore.httpConfiguration(code);
    }

    public synchronized HttpNodeView configureHttp(String code, HttpNode node) throws Exception {
        return configurationStore.configureHttp(code, node);
    }

    static void validateHttp(HttpNode node) {
        OrderConfigurationStore.validateHttp(node);
    }

    static HttpRequest httpRequest(HttpNode n, String secret, JsonNode body, String key, ObjectMapper json) throws Exception {
        return OrderHttpGateway.httpRequest(n, secret, body, key, json);
    }

    private Delivery postHttp(HttpNode n, String secret, JsonNode body, String key) throws Exception {
        return httpGateway.postHttp(n, secret, body, key);
    }

    static Delivery httpResponse(HttpNode n, int status, byte[] body, ObjectMapper json) throws Exception {
        return OrderHttpGateway.httpResponse(n, status, body, json);
    }

    public Workflow workflow(String code) throws Exception {
        return configurationStore.workflow(code);
    }

    public synchronized Workflow configureWorkflow(String code, boolean enabled, int revision) throws Exception {
        return configurationStore.configureWorkflow(code, enabled, revision);
    }

    public List<Run> runs(String code) throws Exception {
        partners.get(code);
        return database.runs(code).stream().map(this::withDelivery).toList();
    }

    public Run run(String code, String id) throws Exception {
        partners.get(code);
        var r = database.run(id);
        if (r == null || !r.partnerCode().equals(code))
            throw new NoSuchElementException("执行日志不存在");
        return withDelivery(r);
    }

    public record OrderTrace(Job job, Source source, As2Runtime.Event event, String rawX12, MappingSnapshot mapping, Run run, List<IOrder850Repository.Attempt> attempts, Map<String, RequestSnapshot> requests, Map<String, ResponseSnapshot> responses) {
    }

    public OrderTrace orderTrace(String code, String id) throws Exception {
        partners.get(code);
        if (id == null || !id.matches("[a-f0-9]{64}"))
            throw new IllegalArgumentException("订单任务ID无效");
        var job = database.job(id);
        if (job == null || !code.equals(job.partnerCode()))
            throw new NoSuchElementException("订单任务不存在");
        String sourceId = job.sourceId();
        if (sourceId == null || !sourceId.matches("[a-f0-9]{64}"))
            throw new IllegalStateException("订单来源ID无效");
        var source = database.source(sourceId);
        if (source != null && !code.equals(source.partnerCode()))
            throw new IllegalStateException("订单来源伙伴不匹配");
        var event = store.read("events/" + sourceId + ".json", As2Runtime.Event.class);
        if (event != null && (!code.equals(event.partnerCode()) || !"IN".equals(event.direction())))
            event = null;
        var payload = store.read("inbox/" + sourceId + ".json", As2Runtime.StoredPayload.class);
        if (payload != null && source != null && !Objects.equals(payload.messageId(), source.messageId()))
            throw new IllegalStateException("订单来源报文不匹配");
        var savedRun = database.run(sourceId);
        if (savedRun != null && !code.equals(savedRun.partnerCode()))
            throw new IllegalStateException("订单日志伙伴不匹配");
        var attempts = database.attempts(code, id);
        Map<String, RequestSnapshot> requests = new LinkedHashMap<>();
        Map<String, ResponseSnapshot> responses = new LinkedHashMap<>();
        for (var attempt : attempts) {
            if (!attempt.id().matches("[a-zA-Z0-9-]{1,64}"))
                continue;
            var request = store.read("order850/requests/" + attempt.id() + ".json", RequestSnapshot.class);
            if (request != null && code.equals(request.partnerCode()))
                requests.put(attempt.id(), request);
            var response = store.read("order850/responses/" + attempt.id() + ".json", ResponseSnapshot.class);
            if (response != null && code.equals(response.partnerCode()))
                responses.put(attempt.id(), response);
        }
        var mapping = store.read("order850/maps/" + sourceId + ".json", MappingSnapshot.class);
        if (mapping != null && !code.equals(mapping.partnerCode()))
            throw new IllegalStateException("映射存档伙伴不匹配");
        return new OrderTrace(job, source, event, payload == null ? null : new String(payload.payload(), StandardCharsets.UTF_8), mapping, savedRun == null ? null : withDelivery(savedRun), attempts, requests, responses);
    }

    public Job refreshResponse(String code, String id) throws Exception {
        var trace = orderTrace(code, id);
        for (var attempt : trace.attempts()) {
            var snapshot = trace.responses().get(attempt.id());
            if (snapshot == null || snapshot.httpStatus() == null || snapshot.body() == null)
                continue;
            var node = savedHttpNode(code);
            var result = node == null ? response(snapshot.httpStatus(), snapshot.body().getBytes(StandardCharsets.UTF_8), json) : httpResponse(node, snapshot.httpStatus(), snapshot.body().getBytes(StandardCharsets.UTF_8), json);
            if (snapshot.truncated())
                throw new IllegalStateException("响应已截断，不能重新判定");
            return database.recordResponseDecision(code, id, OrderJobState.delivery(result.success(), result.uncertain()).name(), result.detail(), attempt.id());
        }
        throw new IllegalStateException("没有可用于核对的HTTP响应");
    }

    private Run withDelivery(Run run) {
        var related = database.related(run.id());
        if (related.isEmpty())
            return run;
        var steps = new ArrayList<>(run.steps());
        steps.removeIf(step -> step.node().equals("REST"));
        String status = related.stream().allMatch(j -> "SYNCED".equals(j.status())) ? "SUCCESS" : related.stream().anyMatch(j -> Set.of("ERROR", "UNCONFIRMED", "DISPATCHING").contains(j.status())) ? "ATTENTION" : "WAITING";
        steps.add(new Step("REST", status, related.stream().map(j -> j.orderId() + ": " + j.status() + " · " + j.detail()).collect(Collectors.joining("；"))));
        return new Run(run.id(), run.partnerCode(), run.messageId(), run.revision(), steps, run.timestamp());
    }

    @FunctionalInterface
    interface Transport {

        Delivery post(Configuration config, JsonNode body, String idempotencyKey) throws Exception;
    }

    private WorkflowPortArchive portArchive;
    @Autowired
    void attachPortArchive(WorkflowPortArchive archive) {
        this.portArchive=archive; inboxProcessor.attachPortArchive(archive);
    }
    private volatile com.yt.ai.ops.ExceptionHubService exceptionHub;
    private volatile com.yt.ai.ops.Order850RiskService riskService;
    @Autowired(required = false)
    void attachExceptionHub(com.yt.ai.ops.ExceptionHubService hub) {
        this.exceptionHub = hub;
        inboxProcessor.attachExceptionHub(hub);
    }
    @Autowired(required = false)
    void attachRiskService(com.yt.ai.ops.Order850RiskService riskService) {
        this.riskService = riskService;
        inboxProcessor.attachRiskService(riskService);
    }
    private void reportFailure(String partner, String stage, String refId, String orderId, String statusOrCode, String detail) {
        var hub = this.exceptionHub;
        if (hub == null) return;
        try {
            hub.recordFailure(partner, "850", stage, refId, orderId, statusOrCode, detail);
        } catch (Exception ignored) {}
    }
    private final As2FileStore store;

    private final ObjectMapper json;

    private final PartnerConfigurationService partners;

    private final Transport transport;

    private final Order850Database database;

    private final Order850Workers workers;

    private final boolean injectedTransport;

    private final OrderConfigurationStore configurationStore;

    private final OrderInboxProcessor inboxProcessor;

    private final OrderHttpGateway httpGateway;

    private final OrderLegacyMigration legacyMigration;

    private final Set<String> scheduled = ConcurrentHashMap.newKeySet();

    private final Order850Translator translator = new Order850Translator();

    @Autowired
    public Order850Runtime(PartnerConfigurationService partners, ObjectMapper json, As2Settings settings, Order850Database database, Order850Workers workers, IWorkflowMappingRepository mappings) {
        this(partners, json, settings.getDataDir(), settings.effectiveCredentialKey(), settings.effectiveCredentialPreviousKey(), null, database, workers, mappings);
    }

    public Order850Runtime(PartnerConfigurationService partners, ObjectMapper json, String directory, String password, Order850Database database, Order850Workers workers, IWorkflowMappingRepository mappings) {
        this(partners, json, directory, password, "", null, database, workers, mappings);
    }

    Order850Runtime(PartnerConfigurationService partners, ObjectMapper json, String directory, String password, Transport transport, Order850Database database, Order850Workers workers, IWorkflowMappingRepository mappings) {
        this(partners, json, directory, password, "", transport, database, workers, mappings);
    }

    Order850Runtime(PartnerConfigurationService partners, ObjectMapper json, String directory, String password, String previousPassword, Transport transport, Order850Database database, Order850Workers workers, IWorkflowMappingRepository mappings) {
        this.partners = partners;
        this.json = json;
        this.store = new As2FileStore(Path.of(directory), json);
        this.database = database;
        this.workers = workers;
        configurationStore = new OrderConfigurationStore(store, partners, database, password, previousPassword, mappings);
        inboxProcessor = new OrderInboxProcessor(store, json, partners, database, workers, configurationStore);
        httpGateway = new OrderHttpGateway(json);
        legacyMigration = new OrderLegacyMigration(store, json, database);
        this.transport = transport == null ? this::post : transport;
        this.injectedTransport = transport != null;
    }

    @Autowired(required = false)
    void attachTranslation(ITranslationService translation) {
        inboxProcessor.attachTranslation(translation);
    }

    @Value("${edi.order850.legacy-file-import-enabled:true}")
    private boolean legacyFileImportEnabled = true;

    @PostConstruct
    public void migrate() throws Exception {
        log.info("850 startup: legacy-file-import={}, queue-repair=true", legacyFileImportEnabled);
        legacyMigration.migrate(legacyFileImportEnabled);
        configurationStore.migrateMaps();
    }

    @Scheduled(fixedDelayString="${edi.order850.queue-repair-ms:30000}")
    public void repairPendingQueue() {
        try { legacyMigration.repairQueue(); }
        catch(Exception failure){log.warn("EDI_FAILURE stage=queue-repair evidence={}",TechnicalFailure.capture(failure));}
    }
    @PreDestroy void closeQueueRepair(){legacyMigration.close();}

    void awaitIdle() throws InterruptedException {
        workers.awaitIdle();
    }

    public Map<String, Object> metrics() {
        var result = new LinkedHashMap<>(database.metrics());
        result.putAll(workers.metrics());
        return result;
    }

    private Configuration stored(String code) throws Exception {
        return configurationStore.stored(code);
    }

    public ConfigurationView configuration(String code) throws Exception {
        return configurationStore.configuration(code);
    }

    public synchronized ConfigurationView configure(String code, Configuration c) throws Exception {
        return configurationStore.configure(code, c);
    }

    private String encrypt(String plain) throws Exception {
        return configurationStore.encrypt(plain);
    }

    private String decrypt(String encrypted) throws Exception {
        return configurationStore.decrypt(encrypted);
    }

    public Order850Translator.Translation preview(String code, byte[] payload) throws Exception {
        var c = stored(code);
        if (c == null)
            throw new IllegalStateException("请先保存850映射配置");
        if (payload.length == 0 || payload.length > 8 * 1024 * 1024)
            throw new IllegalArgumentException("850文件需为1字节至8MiB");
        var parsed = translator.parse(new String(payload, StandardCharsets.UTF_8), partners.get(code));
        return mapped(code, parsed, c);
    }

    public OrderMappingEngine.Config mapConfiguration(String code) throws Exception {
        return configurationStore.mapConfiguration(code);
    }

    public synchronized OrderMappingEngine.Config configureMap(String code, OrderMappingEngine.Config c) throws Exception {
        return configurationStore.configureMap(code, c);
    }

    private Order850Translator.Mapping mapping(Configuration c) {
        return OrderConfigurationStore.mapping(c);
    }

    private Order850Translator.Translation mapped(String code, Order850Translator.Parsed parsed, Configuration c) throws Exception {
        return OrderMappingEngine.apply(parsed, translator.map850(parsed, mapping(c)), mapConfiguration(code));
    }

    public MappingPreview sourceTemplate(String code, byte[] payload) throws Exception {
        partners.get(code);
        String xml = new String(payload, StandardCharsets.UTF_8).stripLeading();
        if (xml.startsWith("{")) return new MappingPreview(MappingFormats.source(xml), "", List.of(), "JSON", "");
        if (xml.startsWith("<")) {
            GenericXmlMappingEngine.document(xml);
            return new MappingPreview(xml, "", List.of(), "JSON", "");
        }
        var parsed = translator.parse(xml, partners.get(code));
        var config = stored(code);
        String source = config == null ? OrderMappingEngine.sourceXml(parsed) : OrderMappingEngine.sourceXml(parsed, translator.map850(parsed, mapping(config)));
        return new MappingPreview(source, "", List.of(), "JSON", "");
    }

    public MappingPreview previewMap(String code, byte[] payload, OrderMappingEngine.Config draft) throws Exception {
        partners.get(code);
        var input = new String(payload, StandardCharsets.UTF_8).stripLeading();
        if ((input.startsWith("<") || input.startsWith("{")) && draft.template() != null && !draft.template().isNull()) {
            var result = GenericXmlMappingEngine.apply(input, draft);
            return new MappingPreview(result.sourceXml(), result.targetXml(), List.of(new Order850Translator.Order("PREVIEW", "PREVIEW", (ObjectNode) result.json())), result.outputFormat(), result.output());
        }
        var c = stored(code);
        if (c == null)
            throw new IllegalStateException("请先设置订单映射默认值");
        var text = new String(payload, StandardCharsets.UTF_8).stripLeading();
        var parsed = text.startsWith("<") ? OrderMappingEngine.parseTemplate(text) : translator.parse(text, partners.get(code));
        var base = translator.map850(parsed, mapping(c));
        var result = OrderMappingEngine.apply(parsed, base, draft);
        var bodies = json.valueToTree(result.orders().stream().map(Order850Translator.Order::json).toList());
        var body = result.orders().size() == 1 ? bodies.get(0) : bodies;
        String outputXml = draft.targetXmlTemplate() != null && result.orders().size() == 1 ? GenericXmlMappingEngine.xml(body, draft.targetXmlTemplate()) : result.mappedXml();
        String format = "XML".equals(draft.outputFormat()) ? "XML" : "JSON";
        return new MappingPreview(OrderMappingEngine.sourceXml(parsed, base), outputXml, result.orders(), format, format.equals("XML") ? outputXml : body.toPrettyString());
    }

    public AiMappingSample aiMappingSample(String code, byte[] payload) throws Exception {
        partners.get(code);
        String xml = new String(payload, StandardCharsets.UTF_8).stripLeading();
        if (xml.startsWith("<")) {
            GenericXmlMappingEngine.document(xml);
            return new AiMappingSample(xml, "{}", 1);
        }
        var c = stored(code);
        if (c == null)
            throw new IllegalStateException("请先保存伙伴映射默认值");
        var parsed = translator.parse(new String(payload, StandardCharsets.UTF_8), partners.get(code));
        var translated = translator.map850(parsed, mapping(c));
        var docs = new ArrayList<String>();
        for (int i = 0; i < parsed.transactions().size(); i++) {
            var document = OrderMappingEngine.source(parsed.transactions().get(i));
            OrderMappingEngine.addContext(document, translated.orders().get(i).json());
            docs.add(OrderMappingEngine.serialize(document));
        }
        return new AiMappingSample(String.join("\n", docs), json.writeValueAsString(translated.orders().stream().map(Order850Translator.Order::json).toList()), parsed.transactions().size());
    }

    public List<Source> sources(String code) throws Exception {
        partners.get(code);
        return database.sources(code, 1, 100).items();
    }

    public List<Job> jobs(String code) throws Exception {
        partners.get(code);
        return database.jobs(code, null, null, 1, 100).items();
    }

    @Scheduled(fixedDelayString = "${edi.order850.poll-ms:1000}")
    public void poll() {
        database.recover();
        for (var inbox : database.inboxCandidates(workers.global * 2)) schedule("inbox:" + inbox.id(), () -> processInbox(inbox));
        for (var p : partners.list()) if (p.isEnabled()) {
            try {
                var c = stored(p.getPartnerCode());
                if (c == null || !workflow(p.getPartnerCode()).enabled())
                    continue;
                var n = httpNode(p.getPartnerCode(), c);
                if (!n.enabled() || !n.autoPush())
                    continue;
                for (var j : database.candidates(p.getPartnerCode(), workers.perPartner * 2)) schedule("job:" + j.id(), () -> {
                    if (riskService != null && riskService.isBlocked(j.id())) {
                        return;
                    }
                    try {
                        dispatch(j, AUTOMATIC_SINGLE);
                    } catch (IllegalStateException deferred) {
                        /* Busy slots or competing claim: leave the persisted job for the next poll. */
                    } catch (Exception e) {
                        logFailure("dispatch", j.id(), e);
                    }
                });
            } catch (Exception e) {
                logFailure("partner", p.getPartnerCode(), e);
            }
        }
    }

    private void schedule(String id, Runnable work) {
        if (!scheduled.add(id))
            return;
        if (!workers.submit(() -> {
            try {
                work.run();
            } finally {
                scheduled.remove(id);
            }
        }))
            scheduled.remove(id);
    }

    private void processInbox(IOrder850Repository.Inbox inbox) {
        inboxProcessor.processInbox(inbox, translator);
    }

    private void logFailure(String stage, String id, Exception e) {
        log.warn("EDI_FAILURE stage={} reference={} evidence={}", stage, id, TechnicalFailure.capture(e));
    }

    public Job push(String code, String id, boolean confirmed) throws Exception {
        if (!confirmed)
            throw new IllegalArgumentException("请确认向内部接口推送订单");
        if (!id.matches("[a-f0-9]{64}"))
            throw new IllegalArgumentException("订单任务ID无效");
        var job = database.job(id);
        if (job == null || !job.partnerCode().equals(code))
            throw new NoSuchElementException("订单任务不存在");
        return dispatch(job, MANUAL_SINGLE);
    }

    public List<Job> pushBatch(String code, List<String> ids, boolean confirmed) throws Exception {
        if (!confirmed)
            throw new IllegalArgumentException("请确认批量推送到内部接口");
        if (ids == null || ids.size() < 1 || ids.size() > 50 || new HashSet<>(ids).size() != ids.size())
            throw new IllegalArgumentException("每批请选择1至50张不重复的订单");
        for (String id : ids) {
            if (id == null || !id.matches("[a-f0-9]{64}"))
                throw new IllegalArgumentException("订单任务ID无效");
        }
        Map<String, Job> jobsById = database.jobsByIds(ids).stream()
                .filter(Objects::nonNull)
                .collect(Collectors.toMap(Job::id, j -> j, (a, b) -> a));
        List<Job> jobs = new ArrayList<>(ids.size());
        for (String id : ids) {
            var j = jobsById.get(id);
            if (j == null || !code.equals(j.partnerCode()))
                throw new IllegalArgumentException("批量订单必须属于同一伙伴");
            if (!OrderJobState.dispatchable(j.status()))
                throw new IllegalStateException("批量推送仅支持待推送或失败订单，请重新选择");
            jobs.add(j);
        }
        return dispatchBatch(jobs, MANUAL_BATCH);
    }

    private Job dispatch(Job j, OrderDispatchIntent intent) throws Exception {
        if ("SYNCED".equals(j.status()))
            return j;
        return dispatchBatch(List.of(j), intent).get(0);
    }

    /**
     * Normalize persisted legacy jobs without rewriting the original parsed payload.
     */
    JsonNode omsBody(JsonNode original) {
        var body = original.deepCopy();
        var order = body.path("yt_order");
        if (!order.isObject())
            throw new IllegalArgumentException("订单缺少yt_order对象");
        var object = (ObjectNode) order;
        var distributorInfo = object.get("yt_distributor_info");
        if (distributorInfo == null || !distributorInfo.isObject())
            throw new IllegalArgumentException("订单缺少分销商信息对象");
        if (distributorInfo.path("ship_no_later").asText("").isBlank())
            ((ObjectNode) distributorInfo).put("ship_no_later", Order850Translator.defaultShipNoLater(object.path("order_date").asText()));
        var details = object.get("yt_order_detail");
        var lines = json.createArrayNode();
        if (details != null && details.isObject())
            lines.add(details);
        else if (details != null && details.isArray())
            details.forEach(lines::add);
        if (lines.isEmpty())
            throw new IllegalArgumentException("订单缺少商品明细");
        for (var line : lines) {
            if (!line.isObject())
                throw new IllegalArgumentException("商品明细格式无效");
            for (String field : List.of("quantity", "unit_price")) {
                var value = line.get(field);
                if (value == null || !(value.isTextual() || value.isNumber()))
                    throw new IllegalArgumentException("商品数量/单价必须为数值字符串");
                try {
                    var number = new BigDecimal(value.asText());
                    if (number.signum() < 0 || ("quantity".equals(field) && number.signum() == 0))
                        throw new NumberFormatException();
                    ((ObjectNode) line).put(field, value.asText());
                } catch (NumberFormatException ex) {
                    throw new IllegalArgumentException("商品数量/单价无效");
                }
            }
        }
        object.set("yt_order_detail", lines.size() == 1 ? lines.get(0) : lines);
        var supplier = object.get("yt_supplier_info");
        if (supplier != null && supplier.isArray()) {
            if (supplier.size() > 1)
                throw new IllegalArgumentException("供应商明细应为单个对象，请核对历史订单");
            supplier = supplier.isEmpty() ? null : supplier.get(0);
        }
        if (supplier == null) {
            var defaults = json.createObjectNode();
            defaults.put("order_id", object.path("order_id").asText()).put("distributor_id", object.path("distributor_id").asText());
            defaults.put("supplier_number", object.path("yt_distributor_info").path("supplier_id").asText());
            for (String field : List.of("supplier_name", "delivery_contact", "phone", "address_line1", "address_line2", "city", "province", "postal_code", "country")) defaults.put(field, "");
            supplier = defaults;
        }
        if (!supplier.isObject())
            throw new IllegalArgumentException("供应商明细应为对象");
        object.set("yt_supplier_info", supplier);
        return body;
    }

    private List<Job> dispatchBatch(List<Job> jobs, OrderDispatchIntent intent) throws Exception {
        String code = jobs.get(0).partnerCode();
        var c = stored(code);
        var p = partners.get(code);
        if (!workflow(code).enabled())
            throw new IllegalStateException("工作流已暂停，请先启用");
        if (c == null || !p.isEnabled())
            throw new IllegalStateException("请先启用伙伴与850接口推送");
        var node = httpNode(code, c);
        if (!node.enabled())
            throw new IllegalStateException("HTTP节点推送已停用");
        if (intent == AUTOMATIC_SINGLE && !node.autoPush())
            return jobs;
        var body = json.createArrayNode();
        for (var j : jobs) {
            if (!code.equals(j.partnerCode()))
                throw new IllegalArgumentException("批量订单必须属于同一伙伴");
            if (!OrderJobState.dispatchable(j.status()))
                throw new IllegalStateException("此前推送状态不确定或已完成，请先核对内部系统");
            if (!Objects.equals(p.getUsageIndicator(), j.usageIndicator()))
                throw new IllegalStateException("订单测试/生产标识与当前伙伴不匹配");
            if (riskService != null) {
                riskService.assertDispatchAllowed(j);
            }
            var snapshot = store.read("order850/maps/" + j.sourceId() + ".json", MappingSnapshot.class);
            body.add(snapshot != null && snapshot.exactBody() ? j.body().deepCopy() : omsBody(j.body()));
        }
        boolean custom = savedHttpNode(code) != null;
        boolean useBatch = custom ? "ARRAY".equals(node.bodyMode()) : intent == MANUAL_BATCH || c.forceBatch();
        if (!useBatch && jobs.size() > 1)
            throw new IllegalArgumentException("HTTP节点使用单对象请求体，批量推送请先改为数组请求体");
        String endpoint = custom ? node.url() : useBatch ? batchEndpoint(c.endpoint()) : c.endpoint();
        String idempotency = jobs.size() == 1 ? jobs.get(0).id() : As2FileStore.hash(jobs.stream().map(Job::id).sorted().collect(Collectors.joining("\n")).getBytes(StandardCharsets.UTF_8));
        String owner = UUID.randomUUID().toString();
        long dispatchLeaseMs = Order850DispatchTiming.leaseMs(workers.leaseMs, node.timeoutMs());
        if (!database.acquireSlots(code, owner, workers.global, workers.perPartner, dispatchLeaseMs))
            throw new IllegalStateException("并发额度已满，请稍后重试；任务未发送");
        try {
            store.write("order850/requests/" + owner + ".json", new RequestSnapshot(code, endpoint, useBatch ? body : body.get(0), Instant.now().toString()));
            // One short transaction claims the entire batch, ordered to avoid cross-batch deadlocks.
            var ordered = jobs.stream().sorted(Comparator.comparing(Job::id)).toList();
            try {
                database.transaction(() -> {
                    database.claimJobs(ordered, owner, dispatchLeaseMs);
                    database.createAttempt(owner, code, jobs, idempotency, As2FileStore.hash(json.writeValueAsBytes(body)));
                    return null;
                });
            } catch (DuplicateKeyException conflict) {
                throw new IllegalStateException("并发在途，请等待或核对；任务未发送", conflict);
            }
            var portContext=portArchive==null?null:portArchive.context(code,"850",owner,jobs.stream().map(Job::orderId).collect(Collectors.joining(",")));
            if(portArchive!=null) portArchive.capture(portContext,"REST","INPUT","request","JSON","DISPATCHING",json.writeValueAsString(useBatch?body:body.get(0)),"实际内部接口HTTP请求体；不保存鉴权请求头");
            Delivery delivery;
            String token = null;
            try {
                var plain = new Configuration(c.enabled(), endpoint, c.distributorId(), c.supplierId(), c.country(), c.shipVia(), c.storeName(), false, token = "NONE".equals(node.authType()) ? null : decrypt(node.secret()));
                delivery = custom && !injectedTransport ? postHttp(node, token, useBatch ? body : body.get(0), idempotency) : transport.post(plain, useBatch ? body : body.get(0), idempotency);
            } catch (Exception ex) {
                log.warn("EDI_FAILURE stage=order-http partner={} attempt={} orderIds={} evidence={}", code, owner, jobs.stream().map(Job::orderId).toList(), TechnicalFailure.capture(ex));
                store.write("order850/responses/" + owner + ".json", new ResponseSnapshot(code, null, null, false, "未收到HTTP响应：" + ex.getClass().getSimpleName(), Instant.now().toString()));
                database.finishBatch(jobs, owner, "UNCONFIRMED", "未取得有效成功响应（" + ex.getClass().getSimpleName() + "），需核对内部系统；禁止自动重发", "响应不确定");
                if(portArchive!=null) portArchive.capture(portContext,"REST","OUTPUT","response","HTTP","UNCONFIRMED",null,"未收到HTTP响应；未伪造响应内容");
                for (Job j : jobs) {
                    reportFailure(code, "REST_PUSH", j.id(), j.orderId(), "UNCONFIRMED", "未取得有效成功响应（" + ex.getClass().getSimpleName() + "）");
                }
                return readBackJobsInOrder(jobs);
            }
            store.write("order850/responses/" + owner + ".json", new ResponseSnapshot(code, delivery.httpStatus(), redactHttp(delivery.responseBody(), node, token), delivery.truncated(), null, Instant.now().toString()));
            String status = OrderJobState.delivery(delivery.success(), delivery.uncertain()).name();
            String redactedDetail = redactHttp(delivery.detail(), node, token);
            database.finishBatch(jobs, owner, status, redactedDetail, redactedDetail);
            if (!"SYNCED".equals(status)) {
                String excDetail = "HTTP " + delivery.httpStatus() + " " + redactedDetail;
                for (Job j : jobs) {
                    reportFailure(code, "REST_PUSH", j.id(), j.orderId(), status, excDetail);
                }
            }
            if(portArchive!=null) portArchive.capture(portContext,"REST","OUTPUT","response","HTTP",status,redactHttp(delivery.responseBody(),node,token),"HTTP "+delivery.httpStatus()+(delivery.truncated()?"；响应已截断":"；凭据已脱敏"));
            return readBackJobsInOrder(jobs);
        } finally {
            database.releaseSlots(owner);
        }
    }

    private List<Job> readBackJobsInOrder(List<Job> jobs) {
        if (jobs.isEmpty()) {
            return List.of();
        }
        List<String> ids = jobs.stream().map(Job::id).toList();
        Map<String, Job> latest = database.jobsByIds(ids).stream()
                .filter(Objects::nonNull)
                .collect(Collectors.toMap(Job::id, j -> j, (a, b) -> a));
        List<Job> ordered = new ArrayList<>(jobs.size());
        for (Job job : jobs) {
            ordered.add(latest.get(job.id()));
        }
        return ordered;
    }

    static String batchEndpoint(String endpoint) {
        return OrderConfigurationStore.batchEndpoint(endpoint);
    }

    private Delivery post(Configuration c, JsonNode body, String key) throws Exception {
        return httpGateway.post(c, body, key);
    }

    /**
     * Bounded response memory, including malicious or misconfigured OMS endpoints.
     */
    static final class LimitedBody extends OrderHttpGateway.LimitedBody {
    }

    static Delivery response(int status, byte[] body, ObjectMapper json) throws Exception {
        return OrderHttpGateway.response(status, body, json);
    }

    private static String redactHttp(String value, HttpNode n, String secret) {
        String result = redact(value, secret);
        if (secret != null && "BASIC".equals(n.authType()))
            result = redact(result, Base64.getEncoder().encodeToString((n.username() + ":" + secret).getBytes(StandardCharsets.UTF_8)));
        return result;
    }

    private static String redact(String value, String token) {
        return value == null ? null : token == null || token.isBlank() ? value : value.replace(token, "[REDACTED]");
    }
}
