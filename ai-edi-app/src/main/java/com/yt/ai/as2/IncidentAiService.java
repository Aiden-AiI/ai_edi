package com.yt.ai.as2;

import com.yt.ai.prompt.PromptCatalog;
import com.yt.ai.as2.runtime.AgentTrace;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.config.As2Settings;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.governance.PartnerScopeFilter;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import jakarta.annotation.PreDestroy;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.DependsOn;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Actual diagnostics use an allowlisted, locally extracted summary. Raw logs and identifiers never leave.
 */
@Service
@DependsOn("configurationWriterLease")
public class IncidentAiService implements com.yt.ai.config.GracefulExecutors.Participant {

    public record Incident(String key, String partner, String reference, String stage, String status, String timestamp, String category, String summary) {
    }

    public record Playbook(String fingerprint, String category, String model, int revision, String analysis, String analyzedAt) {
    }

    public record Finding(Incident incident, Playbook playbook) {
    }

    public record State(boolean automatic, List<Playbook> playbooks) {
    }

    public record View(boolean automatic, boolean running, String lastScan, String error, List<Finding> findings) {
    }

    // Only these public, source-controlled textbook descriptions may be sent to the model.
    static final Map<String, String> CATALOG = Map.of("UNCERTAIN_RESULT", "HTTP调用超时或结果不确定，需核对对端是否完成，不能盲目重发。", "NETWORK", "AS2或HTTP通信连接失败/超时，需要排查公网可达性、DNS、防火墙和连接超时。", "CERTIFICATE", "AS2签名验证或解密失败，需要核对双方证书、私钥匹配和签名加密算法。", "X12_VALIDATION", "X12解析或校验失败，需要核对ISA/GS/ST封套、控制号、版本和段计数。", "MAPPING", "XML/JSON字段映射失败，需要核对源路径、循环范围、必填字段和类型转换。", "BUSINESS_REJECTION", "内部订单HTTP接口业务拒绝，需要核对返回成功规则及SKU等基础资料。", "UNKNOWN", "EDI处理异常但无法本地分类，需要查看本地执行日志定位，信息不足不能确定根因。");

    private final Order850Database db;

    private final As2Runtime as2;

    private final PartnerConfigurationService partners;

    private final AiModelService models;

    private final As2FileStore store;

    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        var t = new Thread(r, "edi-ai-incidents");
        t.setDaemon(true);
        return t;
    });

    private final AtomicBoolean running = new AtomicBoolean();

    private final Map<String, Long> retries = new ConcurrentHashMap<>();

    private volatile State state;

    private volatile List<Incident> incidents = List.of();

    private volatile String error = "", lastScan = "";

    private int partnerOffset;

    private volatile com.yt.ai.domain.platform.adapter.repository.IP1PlatformRepository platformRepo;

    private ObjectMapper jsonMapper;

    @Autowired
    public IncidentAiService(Order850Database db, As2Runtime as2, PartnerConfigurationService partners, AiModelService models, ObjectMapper json, As2Settings settings) throws Exception {
        this(db, as2, partners, models, json, settings.getDataDir());
    }

    public IncidentAiService(Order850Database db, As2Runtime as2, PartnerConfigurationService partners, AiModelService models, ObjectMapper json, String directory) throws Exception {
        this.db = db;
        this.as2 = as2;
        this.partners = partners;
        this.models = models;
        this.jsonMapper = json;
        store = new As2FileStore(Path.of(directory), json);
        var saved = store.read("ai/incident-playbooks.json", State.class);
        state = saved == null ? new State(true, List.of()) : saved;
    }

    @Autowired(required = false)
    public synchronized void attachPlatformRepository(
            com.yt.ai.domain.platform.adapter.repository.IP1PlatformRepository platformRepo) {
        this.platformRepo = platformRepo;
        reloadFromRepo();
    }

    private synchronized State reloadFromRepo() {
        var repo = this.platformRepo;
        if (repo == null) return state;
        repo.loadIncidentState("default").ifPresent(rec -> {
            try {
                List<Playbook> list = jsonMapper.readValue(
                        rec.playbooksJson(),
                        new com.fasterxml.jackson.core.type.TypeReference<List<Playbook>>() {});
                state = new State(rec.automatic(), list == null ? List.of() : List.copyOf(list));
            } catch (Exception ignored) {}
        });
        return state;
    }

    public View view(String partner) {
        PartnerScopeFilter.requirePartner(partner);
        var s = reloadFromRepo();
        if (PartnerScopeFilter.isEmptyDenied()) {
            return new View(s.automatic(), running.get(), lastScan, error, List.of());
        }
        return new View(
                s.automatic(),
                running.get(),
                lastScan,
                error,
                incidents.stream()
                        .filter(i -> PartnerScopeFilter.allows(i.partner()))
                        .filter(i -> partner == null || partner.isBlank() || partner.equals(i.partner()))
                        .limit(20)
                        .map(i -> new Finding(
                                i,
                                s.playbooks().stream()
                                        .filter(p -> Objects.equals(p.fingerprint(), fingerprint(i)))
                                        .findFirst()
                                        .orElse(null)))
                        .toList());
    }

    public synchronized View configure(boolean enabled) throws Exception {
        State current = reloadFromRepo();
        persist(new State(enabled, current.playbooks()));
        return view(null);
    }

    @Scheduled(initialDelay = 15000, fixedDelayString = "${edi.ai.incidents.poll-ms:60000}")
    public void poll() {
        if (reloadFromRepo().automatic())
            scan();
    }

    public void scan() {
        if (running.compareAndSet(false, true))
            try {
                worker.execute(() -> {
                    try {
                        incidents = collect();
                        generate();
                        error = "";
                    } catch (Exception e) {
                        error = "异常分析暂不可用：" + Objects.toString(e.getMessage(), "服务异常");
                    } finally {
                        lastScan = Instant.now().toString();
                        running.set(false);
                    }
                });
            } catch (RejectedExecutionException e) {
                running.set(false);
            }
    }

    List<Incident> collect() throws Exception {
        var result = new LinkedHashMap<String, Incident>();
        for (String status : List.of("ERROR", "UNCONFIRMED")) for (var j : db.jobs(null, status, null, 1, 20).items()) {
            var i = new Incident("order:" + j.id(), j.partnerCode(), j.orderId(), "内部系统同步", j.status(), j.timestamp(), classify(j.status(), j.detail()), summarize(j.detail()));
            result.put(i.key(), i);
        }
        for (var s : db.sources(null, 1, 50).items()) if (failed(s.status())) {
            var i = new Incident("source:" + s.id(), s.partnerCode(), s.messageId(), "报文接收与转换", s.status(), s.timestamp(), classify(s.status(), s.detail()), summarize(s.detail()));
            result.put(i.key(), i);
        }
        // Round-robin partner scan, bounded to 20 partners and 5 failures per partner per cycle.
        var scanned = new HashSet<String>();
        var list = partners.list();
        if (!list.isEmpty()) {
            int start = partnerOffset % list.size(), count = Math.min(20, list.size());
            for (int n = 0; n < count; n++) {
                var p = list.get((start + n) % list.size());
                scanned.add(p.getPartnerCode());
                for (var e : as2.events(p.getPartnerCode()).stream().filter(e -> failed(e.status())).limit(5).toList()) {
                    var i = new Incident("as2:" + e.id(), e.partnerCode(), e.messageId(), "AS2 通信", e.status(), e.timestamp(), classify(e.status(), e.detail()), summarize(e.detail()));
                    result.put(i.key(), i);
                }
            }
            partnerOffset = (start + count) % list.size();
        }
        // Keep previous AS2 results for partners outside this cycle; source/order snapshots are replaced.
        for (var i : incidents) if (i.key().startsWith("as2:") && !scanned.contains(i.partner()) && !result.containsKey(i.key()))
            result.put(i.key(), i);
        return result.values().stream().sorted(Comparator.comparing(Incident::timestamp).reversed()).limit(200).toList();
    }

    static boolean failed(String s) {
        return s != null && (s.contains("ERROR") || s.contains("FAIL") || s.contains("REJECT") || s.contains("INVALID") || s.equals("UNCONFIRMED"));
    }

    static String classify(String status, String evidence) {
        String s = Objects.toString(evidence, "").toLowerCase(Locale.ROOT);
        if ("UNCONFIRMED".equals(status))
            return "UNCERTAIN_RESULT";
        if (s.matches("(?s).*(decrypt|certificate|signature|证书|解密|验签).*"))
            return "CERTIFICATE";
        if (s.matches("(?s).*(connect|timed out|timeout|dns|连接|超时).*"))
            return "NETWORK";
        if (s.matches("(?s).*(xpath|mapping|映射|类型转换).*"))
            return "MAPPING";
        if (s.matches("(?s).*(x12|isa|st02|段计数|封套).*"))
            return "X12_VALIDATION";
        if (s.matches("(?s).*(sku|oms|业务|success|errcode|http).*"))
            return "BUSINESS_REJECTION";
        return "UNKNOWN";
    }

    private volatile AiGatewayService gateway;

    @Autowired(required = false)
    void attachGateway(AiGatewayService gateway) {
        this.gateway = gateway;
    }

    void generate() throws Exception {
        try (var role = AgentTrace.scopedPhase("INCIDENT")) {
            generateForRole();
        }
    }

    private void generateForRole() throws Exception {
        if (incidents.isEmpty())
            return;
        if (gateway != null && !gateway.isCapabilityAvailable(AiCapabilityRegistry.CAP_INCIDENT_ANALYSIS)) {
            return;
        }
        var model = models.taskView();
        if (!model.enabled() || (!model.keyConfigured() && !AiModelService.isLoopbackHttpUrl(model.baseUrl())))
            throw new IllegalStateException("请在AI配置中启用模型并配置密钥");
        String host = configuredHost(model.baseUrl());
        retries.entrySet().removeIf(e -> System.currentTimeMillis() - e.getValue() > 300000);
        int calls = 0;
        for (var incident : incidents) {
            if (calls >= 3)
                break;
            if (gateway != null && !gateway.isCapabilityAvailable(AiCapabilityRegistry.CAP_INCIDENT_ANALYSIS))
                break;
            String fingerprint = fingerprint(incident), key = fingerprint + ":" + model.revision() + ":" + model.model();
            if (state.playbooks().stream().anyMatch(p -> Objects.equals(p.fingerprint(), fingerprint) && p.revision() == model.revision() && p.model().equals(model.model())) || System.currentTimeMillis() - retries.getOrDefault(key, 0L) < 300000)
                continue;
            retries.put(key, System.currentTimeMillis());
            calls++;
            // Summary is constructed exclusively from approved diagnostic templates and bounded protocol numbers.
            String prompt = PromptCatalog.INCIDENT_USER.render(Map.of(
                    "stage", incident.stage(), "status", safeStatus(incident.status()),
                    "category", incident.category(), "summary", incident.summary(),
                    "background", CATALOG.getOrDefault(incident.category(), CATALOG.get("UNKNOWN"))));
            String answer;
            if (gateway != null) {
                var reply = gateway.invoke(new AiGatewayService.GatewayRequest(
                        AiCapabilityRegistry.CAP_INCIDENT_ANALYSIS,
                        "INCIDENT",
                        PromptCatalog.INCIDENT_SYSTEM.text(),
                        prompt,
                        4096,
                        0,
                        key));
                if (reply.isEmpty()) continue;
                answer = reply.get().content();
            } else {
                answer = models.completeForHost(PromptCatalog.INCIDENT_SYSTEM.text(), prompt, host, 4096);
            }
            save(new Playbook(fingerprint, incident.category(), model.model(), model.revision(), answer.substring(0, Math.min(answer.length(), 4000)), Instant.now().toString()));
        }
    }

    static String configuredHost(String baseUrl) {
        String host;
        try {
            host = URI.create(Objects.toString(baseUrl, "")).getHost();
        } catch (IllegalArgumentException e) {
            host = null;
        }
        if (host == null || host.isBlank())
            throw new IllegalStateException("模型服务地址无效");
        return host;
    }

    static String safeStatus(String status) {
        return status != null && status.matches("[A-Z_]{1,40}") ? status : "UNKNOWN";
    }

    static String fingerprint(Incident i) {
        return As2FileStore.hash(("summary-v2\n" + i.key() + "\n" + i.timestamp() + "\n" + i.status() + "\n" + i.summary()).getBytes(StandardCharsets.UTF_8));
    }

    static String summarize(String raw) {
        String text = Objects.toString(raw, "");
        var result = new LinkedHashSet<String>();
        // Inspect the original locally. Never retain arbitrary matches, quoted values, stack traces or response bodies.
        var lower = text.toLowerCase(Locale.ROOT);
        var http = Pattern.compile("(?i)HTTP(?:状态|\\s+status)?\\s*[:=]?\\s*([1-5][0-9]{2})\\b").matcher(text);
        if (http.find())
            result.add("HTTP状态码：" + http.group(1));
        if (lower.matches("(?s).*(connect.*timed out|connection.*timeout|连接超时).*"))
            result.add("连接阶段超时。");
        else if (lower.matches("(?s).*(timeoutexception|timed out|request timeout|read timeout|请求超时|读取超时|调用超时).*"))
            result.add("请求超时，无法据此确认业务是否已完成。");
        if (lower.matches("(?s).*(connection refused|拒绝连接).*"))
            result.add("目标端拒绝连接。");
        if (lower.matches("(?s).*(unknownhost|dns.*(fail|error)|域名解析失败).*"))
            result.add("域名解析失败。");
        if (lower.matches("(?s).*(unable to decrypt|decryption failed|decrypt.*(fail|error)|解密失败).*"))
            result.add("AS2解密失败；需核对本方私钥与对方使用的公钥是否匹配。");
        if (lower.matches("(?s).*(signature.*(invalid|fail|mismatch)|invalid signature|验签失败|签名验证失败|签名校验异常).*"))
            result.add("签名校验异常。");
        if (lower.matches("(?s).*(certificate.*expir|证书.*过期).*"))
            result.add("证书有效期异常。");
        if (lower.matches("(?s).*(mic.*(mismatch|不匹配|失败)).*"))
            result.add("MIC完整性校验不匹配。");
        if (lower.matches("(?s).*(original-message-id.*(mismatch|不匹配|失败)).*"))
            result.add("MDN原始消息标识关联校验失败。");
        if (lower.matches("(?s).*(listing sku.*(没有维护|未维护|不存在)|sku.*not found).*"))
            result.add("内部业务拒绝：商品SKU基础资料未维护或不存在，具体商品值已隐藏。");
        if (lower.matches("(?s).*(duplicate|重复|唯一约束).*"))
            result.add("发现重复数据或唯一约束冲突。");
        if (lower.matches("(?s).*(cannot be null|not.null|不能为空|缺少.*必填).*"))
            result.add("必填字段缺失或数据库非空约束失败。");
        if (lower.matches("(?s).*(st02|控制号).*(mismatch|不匹配|不一致).*"))
            result.add("X12交易集控制号不一致。");
        if (lower.matches("(?s).*(段计数|segment count|se01).*(mismatch|不匹配|错误|不一致).*"))
            result.add("X12交易集段计数不一致。");
        if (lower.matches("(?s).*(x12.*(too short|太短|不足|无效|解析失败)).*"))
            result.add("X12输入长度不足、格式无效或解析失败。");
        if (lower.matches("(?s).*(xml.*(解析失败|parse error|invalid|无效)|saxparseexception).*"))
            result.add("XML结构解析失败。");
        if (lower.matches("(?s).*(xpath|映射).*(无效|invalid|失败|不存在).*"))
            result.add("映射路径无效或未匹配源字段。");
        if (lower.matches("(?s).*(numberformat|类型转换|cannot deserialize).*"))
            result.add("字段类型或数字转换失败。");
        if (lower.matches("(?s).*(cannot be null|not.null|不能为空|缺少.*必填).*"))
            for (String field : List.of("ship_no_later", "order_date", "order_type", "quantity", "unit_price", "recipient_name", "postal_code", "distributor_id", "aces_part_name", "distributor_sku")) if (lower.contains(field))
                result.add("相关结构字段：" + field + "（字段值已隐藏）。");
        if (text.contains("数据库中未查询到订单数据") || text.contains("订单不存在："))
            result.add("内部业务拒绝：数据库未找到对应订单，请核对订单是否已入库及同步接口选择。");
        if (result.isEmpty())
            result.add("无法安全提取具体错误信息；仅能确认异常状态，需要在本地查看原始日志。");
        return String.join("\n", result);
    }

    private synchronized void save(Playbook p) throws Exception {
        State current = reloadFromRepo();
        var next = new ArrayList<Playbook>();
        next.add(p);
        current.playbooks().stream().filter(old -> old.fingerprint() != null && !old.fingerprint().equals(p.fingerprint())).limit(199).forEach(next::add);
        persist(new State(current.automatic(), List.copyOf(next)));
    }

    private void persist(State s) throws Exception {
        var repo = this.platformRepo;
        if (repo != null) {
            repo.saveIncidentState(new com.yt.ai.domain.platform.adapter.repository.IP1PlatformRepository.IncidentPlaybookRecord(
                    "default",
                    "default",
                    s.automatic(),
                    jsonMapper.writeValueAsString(s.playbooks()),
                    System.currentTimeMillis()));
        } else {
            store.write("ai/incident-playbooks.json", s);
        }
        state = s;
    }

    @Override
    public java.util.List<com.yt.ai.config.GracefulExecutors.Pool> managedExecutors() {
        return java.util.List.of(com.yt.ai.config.GracefulExecutors.primary("incident-ai-worker", worker));
    }

    @PreDestroy
    public void stop() {
        com.yt.ai.config.GracefulExecutors.shutdown(worker, "incident-ai-worker", 5);
    }
}
