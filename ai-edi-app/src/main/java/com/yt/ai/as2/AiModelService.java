package com.yt.ai.as2;

import com.yt.ai.prompt.PromptCatalog;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.yt.ai.as2.runtime.AgentModelPolicyService;
import com.yt.ai.as2.runtime.AgentTrace;
import com.yt.ai.as2.runtime.ProviderUsage;
import com.yt.ai.config.AiEnvironmentSettings;
import com.yt.ai.config.As2Settings;
import com.yt.ai.domain.ai.model.AgentTelemetry;
import com.yt.ai.domain.security.OutboundUrlGuard;
import com.yt.ai.governance.DataGovernanceService;
import com.yt.ai.infrastructure.security.CredentialCipher;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.*;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.SSLException;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.DependsOn;
import org.springframework.stereotype.Service;

/**
 * Shared hot-reloadable OpenAI-compatible configuration. Only encrypted keys are persisted.
 */
@Slf4j
@Service
@DependsOn("configurationWriterLease")
public class AiModelService implements com.yt.ai.config.GracefulExecutors.Participant {

    public record Config(int revision, boolean enabled, String provider, String baseUrl, String completionsPath, String model, int contextTokens, int maxOutputTokens, double temperature, double topP, int timeoutMs, String apiKey) {
    }

    public record View(int revision, boolean enabled, String provider, String baseUrl, String completionsPath, String model, int contextTokens, int maxOutputTokens, double temperature, double topP, int timeoutMs, boolean keyConfigured, String source) {
    }

    public record TestResult(String model, String reply, long elapsedMs) {
    }

    public static final int MAX_CONTEXT_TOKENS = 1_048_576;
    public static final int MAX_OUTPUT_TOKENS = 384_000;
    /** 哨兵值：不在请求中下发 max_tokens，输出长度交给模型服务端默认（"跟随模型默认"）。 */
    public static final int MAX_OUTPUT_AUTO = 0;
    /** auto 模式下本地上下文预算的输出预留 token 数；服务端默认上限未知时采用保守值，避免挤占输入预算。 */
    public static final int AUTO_OUTPUT_RESERVE = 4096;

    public record ModelSpec(String id, String name, int contextTokens, int maxOutputTokens) {
    }

    public record DiscoveryRequest(String baseUrl, String modelsPath, String apiKey) {
    }

    public record DiscoveredModel(String id, String name, Integer contextTokens, Integer maxOutputTokens) {
    }

    public record ModelDiscovery(List<DiscoveredModel> models, boolean metadataComplete) {
        public ModelDiscovery { models = models == null ? List.of() : List.copyOf(models); }
    }

    /** Extra OpenAI-compatible endpoints that model roles may name. Keys are stored encrypted, never returned. */
    public record Provider(String id, String name, String baseUrl, String completionsPath, String modelsPath, String model, String apiKey, List<ModelSpec> models) {
        public Provider {
            modelsPath = modelsPath == null || modelsPath.isBlank() ? "/v1/models" : modelsPath;
            models = models == null ? List.of() : List.copyOf(models);
        }
        public Provider(String id, String name, String baseUrl, String completionsPath, String model, String apiKey) {
            this(id, name, baseUrl, completionsPath, "/v1/models", model, apiKey, List.of());
        }
        public Provider(String id, String name, String baseUrl, String completionsPath, String model, String apiKey, List<ModelSpec> models) {
            this(id, name, baseUrl, completionsPath, "/v1/models", model, apiKey, models);
        }
    }

    public record ProviderView(String id, String name, String baseUrl, String completionsPath, String modelsPath, String model, boolean keyConfigured, List<ModelSpec> models) {
    }

    public record Providers(int revision, List<Provider> items) {
        public Providers { items = items == null ? List.of() : List.copyOf(items); }
    }

    public record ProvidersView(int revision, List<ProviderView> items) {
    }

    private static final int MAX_PROVIDERS = 12;
    private static final Duration CAPACITY_SNAPSHOT_MAX_AGE = Duration.ofMinutes(15);

    private volatile AgentModelPolicyService modelPolicy;
    private volatile com.yt.ai.config.AiGovernanceSettings governance;
    private volatile DataGovernanceService dataGovernance;
    private volatile java.util.function.BooleanSupplier dailyBudgetExceeded;
    private volatile java.util.function.Consumer<AgentTelemetry.ModelCall> directUsageSink;

    @Autowired(required = false)
    void attachGovernance(com.yt.ai.config.AiGovernanceSettings governance) {
        this.governance = governance;
    }

    @Autowired(required = false)
    void attachDataGovernance(DataGovernanceService dataGovernance) {
        this.dataGovernance = dataGovernance;
    }

    void attachDailyBudgetGuard(
            java.util.function.BooleanSupplier dailyBudgetExceeded,
            java.util.function.Consumer<AgentTelemetry.ModelCall> directUsageSink) {
        this.dailyBudgetExceeded = dailyBudgetExceeded;
        this.directUsageSink = directUsageSink;
    }

    @Autowired(required=false)
    void attachModelPolicy(AgentModelPolicyService policy) { modelPolicy=policy; policy.attachProviderCatalog(this::providerExists); }

    public static boolean isLoopbackHttpUrl(String url) {
        if (url == null || url.isBlank()) return false;
        try {
            URI u = URI.create(url.strip());
            String host = u.getHost();
            return "http".equalsIgnoreCase(u.getScheme())
                    && host != null
                    // HTTP 本机免密仅允许明确回环 IP（与前端及 MappingAiController.resolveUrl 一致，规避 localhost 解析差异）
                    && ("127.0.0.1".equals(host) || "[::1]".equals(host) || "::1".equals(host));
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    /** Role view for preflight budgets. Public settings still show the configured base model. */
    public View taskView() throws Exception {
        var original=AgentTrace.modelConfig(this,this::effective);
        var c=modelPolicy==null ? original : resolve(original,AgentTrace.phase(),AgentTrace.modelPolicy(this,modelPolicy::settings));
        boolean enabled = c.enabled() && (governance == null || governance.isEnabled());
        return new View(c.revision(),enabled,c.provider(),c.baseUrl(),c.completionsPath(),c.model(),c.contextTokens(),c.maxOutputTokens(),c.temperature(),c.topP(),c.timeoutMs(),!Objects.toString(c.apiKey(),"").isBlank(),"ROLE");
    }

    public List<AgentTelemetry.ModelCall> taskUsage(String taskId) { return modelPolicy==null?List.of():modelPolicy.usage(taskId); }

    private final ObjectMapper json;

    private final As2FileStore store;

    private final Config environment;

    private final CredentialCipher credentialCipher;

    private final boolean encryptionConfigured;

    private final HttpClient client;

    private final Semaphore requests = new Semaphore(2);

    @Autowired
    public AiModelService(ObjectMapper json, As2Settings settings, AiEnvironmentSettings ai) {
        this(json, settings.getDataDir(), settings.effectiveCredentialKey(), settings.effectiveCredentialPreviousKey(), ai.explicitUrl(), ai.baseUrl(), ai.completionsPath(), ai.apiKey(), ai.model(), HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build());
    }

    public AiModelService(ObjectMapper json, String directory, String password, String explicit, String base, String path, String apiKey, String model) {
        this(json,directory,password,"",explicit,base,path,apiKey,model,HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build());
    }
    AiModelService(ObjectMapper json, String directory, String password, String explicit, String base, String path, String apiKey, String model,HttpClient client) {
        this(json,directory,password,"",explicit,base,path,apiKey,model,client);
    }
    AiModelService(ObjectMapper json, String directory, String password, String previousPassword, String explicit, String base, String path, String apiKey, String model,HttpClient client) {
        this.client=client;
        this.json = json;
        this.store = new As2FileStore(Path.of(directory), json);
        String safePrimary = password == null ? "" : password;
        this.encryptionConfigured = safePrimary.length() >= 16;
        credentialCipher = new CredentialCipher("edi-ai-model", safePrimary, previousPassword);
        this.environment = new Config(0, true, "OpenAI-compatible", explicit.isBlank() ? base : explicit, explicit.isBlank() ? path : "", model, 32768, 6000, 0, 1, 60000, apiKey);
    }

    private Config saved() throws Exception {
        return store.read("ai/model.json", Config.class);
    }

    private Config effective() throws Exception {
        var c = saved();
        Config base = c == null ? environment : new Config(c.revision(), c.enabled(), c.provider(), c.baseUrl(), c.completionsPath(), c.model(), c.contextTokens(), c.maxOutputTokens(), c.temperature(), c.topP(), c.timeoutMs(), decrypt(c.apiKey()));
        if (governance != null) {
            boolean enabled = base.enabled() && governance.isEnabled();
            String url = (governance.getBaseUrl() != null && !governance.getBaseUrl().isBlank()) ? governance.getBaseUrl().strip() : base.baseUrl();
            base = new Config(base.revision(), enabled, base.provider(), url, base.completionsPath(), base.model(), base.contextTokens(), base.maxOutputTokens(), base.temperature(), base.topP(), base.timeoutMs(), base.apiKey());
        }
        return base;
    }

    public View view() throws Exception {
        var c = effective();
        return new View(c.revision(), c.enabled(), c.provider(), c.baseUrl(), c.completionsPath(), c.model(), c.contextTokens(), c.maxOutputTokens(), c.temperature(), c.topP(), c.timeoutMs(), c.apiKey() != null && !c.apiKey().isBlank(), saved() == null ? "ENVIRONMENT" : "SAVED");
    }

    public synchronized View save(Config request) throws Exception {
        validate(request);
        var old = effective();
        if (request.revision() != old.revision())
            throw new IllegalStateException("AI配置已变更，请刷新后保存");
        String target = endpoint(request);
        boolean sameEndpoint = endpoint(old).equals(target);
        String secret = request.apiKey() == null || request.apiKey().isBlank() ? sameEndpoint ? old.apiKey() : "" : request.apiKey().strip();
        if (request.enabled() && secret.isBlank() && !isLoopbackHttpUrl(target))
            throw new IllegalArgumentException("启用模型或更换接口地址时请填写API Key");
        if (secret.length() > 4096 || secret.contains("\r") || secret.contains("\n"))
            throw new IllegalArgumentException("API Key格式无效");
        if (!encryptionConfigured)
            throw new IllegalStateException("请先配置至少16位 EDI_AS2_KEYSTORE_PASSWORD");
        store.write("ai/model.json", new Config(old.revision() + 1, request.enabled(), request.provider(), request.baseUrl().strip(), request.completionsPath().strip(), request.model().strip(), request.contextTokens(), request.maxOutputTokens(), request.temperature(), request.topP(), request.timeoutMs(), secret.isBlank() ? "" : encrypt(secret)));
        return view();
    }

    public static boolean validProviderId(String id) {
        return id != null && id.matches("[a-z0-9][a-z0-9_-]{0,31}");
    }

    private Providers savedProviders() throws Exception {
        var p = store.read("ai/providers.json", Providers.class);
        return p == null ? new Providers(0, List.of()) : p;
    }

    boolean providerExists(String id) {
        try { return savedProviders().items().stream().anyMatch(p -> p.id().equals(id)); }
        catch (Exception unreadable) { return false; }
    }

    public ProvidersView providers() throws Exception {
        var p = savedProviders();
        return new ProvidersView(p.revision(), p.items().stream()
                .map(i -> new ProviderView(i.id(), i.name(), i.baseUrl(), i.completionsPath(), i.modelsPath(), i.model(), i.apiKey() != null && !i.apiKey().isBlank(), catalogModels(i)))
                .toList());
    }

    public synchronized ProvidersView saveProviders(Providers request) throws Exception {
        if (request == null || request.items().size() > MAX_PROVIDERS)
            throw new IllegalArgumentException("最多配置 " + MAX_PROVIDERS + " 个供应商");
        var old = savedProviders();
        if (request.revision() != old.revision())
            throw new IllegalStateException("供应商配置已变更，请刷新后保存");
        if (!encryptionConfigured)
            throw new IllegalStateException("请先配置至少16位 EDI_AS2_KEYSTORE_PASSWORD");
        var previous = new HashMap<String, Provider>();
        old.items().forEach(p -> previous.put(p.id(), p));
        var ids = new HashSet<String>();
        var next = new ArrayList<Provider>();
        for (var p : request.items()) {
            if (p == null || !validProviderId(p.id()) || !ids.add(p.id()))
                throw new IllegalArgumentException("供应商标识须为小写字母、数字、- 或 _，且不能重复");
            String name = Objects.toString(p.name(), "").strip();
            String model = Objects.toString(p.model(), "").strip();
            if (name.isEmpty() || name.length() > 80 || model.isEmpty() || model.length() > 128)
                throw new IllegalArgumentException("供应商「" + p.id() + "」的名称或默认模型无效");
            var normalized = new Provider(p.id(), name, Objects.toString(p.baseUrl(), "").strip(), Objects.toString(p.completionsPath(), "").strip(), Objects.toString(p.modelsPath(), "/v1/models").strip(), model, null, normalizeModels(p.models(), model));
            String target = endpoint(normalized);
            String modelsTarget = modelsEndpoint(normalized);
            OutboundUrlGuard.validateModelEndpoint(target, isLoopbackHttpUrl(target), false);
            OutboundUrlGuard.validateModelEndpoint(modelsTarget, isLoopbackHttpUrl(modelsTarget), false);
            var before = previous.get(p.id());
            String secret = Objects.toString(p.apiKey(), "").strip();
            if (secret.isEmpty() && before != null && endpoint(before).equals(target))
                secret = decrypt(before.apiKey());
            if (secret.isEmpty() && !isLoopbackHttpUrl(target))
                throw new IllegalArgumentException("新增供应商或更换接口地址时请填写「" + name + "」的 API Key");
            if (secret.length() > 4096 || secret.contains("\r") || secret.contains("\n"))
                throw new IllegalArgumentException("API Key格式无效");
            next.add(new Provider(p.id(), name, normalized.baseUrl(), normalized.completionsPath(), normalized.modelsPath(), model, secret.isEmpty() ? "" : encrypt(secret), normalized.models()));
        }
        if (modelPolicy != null)
            for (var role : modelPolicy.settings().profiles().entrySet())
                if (role.getValue().providerId() != null && !ids.contains(role.getValue().providerId()))
                    throw new IllegalArgumentException("供应商「" + role.getValue().providerId() + "」仍被模型角色 " + role.getKey() + " 使用，请先改绑");
        store.write("ai/providers.json", new Providers(old.revision() + 1, next));
        return providers();
    }

    private static String endpoint(Provider p) {
        return MappingAiController.resolveUrl(p.completionsPath() == null || p.completionsPath().isBlank() ? p.baseUrl() : "", p.baseUrl(), p.completionsPath());
    }

    private static String modelsEndpoint(Provider p) {
        return MappingAiController.resolveUrl("", p.baseUrl(), p.modelsPath());
    }

    private static List<ModelSpec> catalogModels(Provider provider) {
        if (!provider.models().isEmpty()) return provider.models();
        // 仅兼容历史上没有目录的单模型配置，新增连接的预算不依赖供应商品牌或模型名。
        String modelId = provider.model();
        if ("dsh-workbuddy-ai".equals(provider.id()) && "workbuddy-ai/deepseek-v4.1-flash".equals(modelId))
            return List.of(new ModelSpec(modelId, "Deepseek-V4.1-Flash · WorkBuddy 免费", 1_000_000, 128_000));
        return List.of(defaultModelSpec(modelId));
    }

    private static ModelSpec defaultModelSpec(String modelId) {
        return new ModelSpec(modelId, modelId, 32768, MAX_OUTPUT_AUTO);
    }

    private static List<ModelSpec> normalizeModels(List<ModelSpec> requested, String defaultModel) {
        var models = new ArrayList<ModelSpec>();
        var ids = new HashSet<String>();
        for (var item : requested == null ? List.<ModelSpec>of() : requested) {
            if (item == null || item.id() == null || !item.id().matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}")
                    || !ids.add(item.id()) || item.name() == null || item.name().isBlank() || item.name().length() > 80
                    || item.contextTokens() < 2048 || item.contextTokens() > MAX_CONTEXT_TOKENS
                    || (item.maxOutputTokens() != MAX_OUTPUT_AUTO
                        && (item.maxOutputTokens() < 128 || item.maxOutputTokens() > MAX_OUTPUT_TOKENS
                            || item.maxOutputTokens() >= item.contextTokens())))
                throw new IllegalArgumentException("供应商模型标识、名称或上下文/输出上限无效");
            models.add(item);
        }
        if (!ids.contains(defaultModel)) models.add(0, defaultModelSpec(defaultModel));
        if (models.size() > 64) throw new IllegalArgumentException("每个供应商最多配置64个模型");
        return List.copyOf(models);
    }

    public AgentModelPolicyService.Profile chatProfile(String providerId, String modelId) throws Exception {
        if (providerId == null || providerId.isBlank() || modelId == null || modelId.isBlank())
            throw new IllegalArgumentException("请选择已配置的供应商模型");
        var provider = savedProviders().items().stream().filter(p -> p.id().equals(providerId)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("所选模型供应商不存在"));
        var spec = catalogModels(provider).stream().filter(m -> m.id().equals(modelId)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("所选模型未在该供应商配置"));
        return new AgentModelPolicyService.Profile(spec.id(), spec.contextTokens(), spec.maxOutputTokens(), providerId);
    }

    private Config onProvider(Config c, Provider p, String model) throws Exception {
        return new Config(c.revision(), true, p.name(), p.baseUrl(), p.completionsPath(), model, c.contextTokens(), c.maxOutputTokens(), c.temperature(), c.topP(), c.timeoutMs(), decrypt(p.apiKey()));
    }

    private Config resolve(Config original, String phase, AgentModelPolicyService.Settings policy) throws Exception {
        var override = AgentTrace.modelOverride();
        var role = override != null ? override : policy.profiles().getOrDefault(phase, policy.profiles().get("DEFAULT"));
        var configured = savedProviders().items();
        if (configured.isEmpty()) return modelPolicy.select(original, role);
        Provider provider;
        ModelSpec spec;
        if (role != null && role.providerId() != null) {
            provider = configured.stream().filter(p -> p.id().equals(role.providerId())).findFirst()
                    .orElseThrow(() -> new IllegalStateException("模型角色 " + phase + " 引用的供应商「" + role.providerId() + "」不存在，请在模型角色中重新选择"));
            spec = catalogModels(provider).stream().filter(m -> m.id().equals(role.model())).findFirst()
                    .orElseThrow(() -> new IllegalStateException("模型「" + role.model() + "」未在供应商「" + provider.name() + "」登记"));
            return onProvider(modelPolicy.select(original, role), provider, spec.id());
        }
        var matching = role == null ? List.<Provider>of() : configured.stream()
                .filter(p -> catalogModels(p).stream().anyMatch(m -> m.id().equals(role.model()))).toList();
        provider = matching.size() == 1 ? matching.get(0) : configured.get(0);
        var available = catalogModels(provider);
        spec = available.stream().filter(m -> role != null && m.id().equals(role.model())).findFirst().orElse(null);
        if (spec == null) spec = available.stream().filter(m -> m.id().equals(provider.model())).findFirst().orElseThrow();
        var selected = new AgentModelPolicyService.Profile(spec.id(), spec.contextTokens(), spec.maxOutputTokens(), provider.id());
        return onProvider(modelPolicy.select(original, selected), provider, spec.id());
    }

    public TestResult testProvider(String id) throws Exception {
        var provider = savedProviders().items().stream().filter(p -> p.id().equals(id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("供应商不存在，请先保存"));
        var c = onProvider(effective(), provider, provider.model());
        var start = System.nanoTime();
        var reply = invoke(c, AgentModelPolicyService.Settings.EMPTY, PromptCatalog.CONNECTION_SYSTEM.text(), PromptCatalog.CONNECTION_USER.text(), 1024, Integer.MAX_VALUE, true);
        return new TestResult(c.model(), reply, Duration.ofNanos(System.nanoTime() - start).toMillis());
    }

    public ModelDiscovery discoverModels(String id, DiscoveryRequest draft) throws Exception {
        if (!validProviderId(id)) throw new IllegalArgumentException("供应商标识无效");
        var saved = savedProviders().items().stream().filter(p -> p.id().equals(id)).findFirst().orElse(null);
        String baseUrl = Objects.toString(draft == null ? null : draft.baseUrl(), saved == null ? "" : saved.baseUrl()).strip();
        String modelsPath = Objects.toString(draft == null ? null : draft.modelsPath(), saved == null ? "/v1/models" : saved.modelsPath()).strip();
        var targetProvider = new Provider(id, id, baseUrl, "/v1/chat/completions", modelsPath, "discovery", "", List.of());
        String target = modelsEndpoint(targetProvider);
        OutboundUrlGuard.validateModelEndpoint(target, isLoopbackHttpUrl(target), true);
        if (dataGovernance != null && !dataGovernance.isModelEndpointAllowed(target)) {
            throw new IllegalStateException("当前数据治理策略要求仅使用本地模型端点，已拦截外发模型请求");
        }
        boolean sameEndpoint = saved != null && modelsEndpoint(saved).equals(target);
        String secret = Objects.toString(draft == null ? null : draft.apiKey(), "").strip();
        if (secret.isEmpty() && sameEndpoint) secret = decrypt(saved.apiKey());
        if (secret.isEmpty() && !isLoopbackHttpUrl(target)) throw new IllegalArgumentException("获取模型列表需要 API Key；新供应商请先填写密钥");
        if (secret.length() > 4096 || secret.contains("\r") || secret.contains("\n"))
            throw new IllegalArgumentException("API Key格式无效");
        if (!requests.tryAcquire()) throw new IllegalStateException("AI正在处理其他请求，请稍后重试");
        try {
            var builder = HttpRequest.newBuilder(URI.create(target)).timeout(Duration.ofSeconds(20))
                    .header("Accept", "application/json");
            if (!secret.isBlank()) {
                builder.header("Authorization", "Bearer " + secret);
            }
            var request = builder.GET().build();
            var future = client.sendAsync(request, info -> new OpenObserveLogService.LimitedBody(1024 * 1024, "模型列表响应超过1MiB"));
            HttpResponse<byte[]> response;
            try {
                response = future.get(20, TimeUnit.SECONDS);
            } finally {
                if (!future.isDone()) future.cancel(true);
            }
            if (response.statusCode() < 200 || response.statusCode() >= 300)
                throw new IllegalStateException("模型列表接口HTTP " + response.statusCode() + "，请检查 API Key 和模型列表路径");
            JsonNode root = json.readTree(response.body());
            JsonNode rows = root.path("data").isArray() ? root.path("data") : root.path("models");
            if (!rows.isArray()) throw new IllegalStateException("模型列表响应缺少 data 数组");
            JsonNode capacities = localCapacitySnapshot(id, request.uri());
            var discovered = new ArrayList<DiscoveredModel>();
            var ids = new HashSet<String>();
            for (JsonNode row : rows) {
                String modelId = row.path("id").asText("").strip();
                if (!modelId.matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}") || !ids.add(modelId)) continue;
                String name = firstText(row, "name", "display_name", "displayName");
                if (name == null || name.isBlank() || name.length() > 80) name = modelId;
                Integer context = firstTokenLimit(row, 2048, MAX_CONTEXT_TOKENS,
                        "context_window", "context_length", "max_context_tokens", "contextWindow", "contextTokens");
                Integer output = firstTokenLimit(row, 128, MAX_OUTPUT_TOKENS,
                        "max_output_tokens", "output_token_limit", "max_tokens", "maxOutputTokens", "maxTokens", "maxOutput");
                if (context != null && output != null && output >= context) output = null;
                // 网关只公布模型标识时，用同一网关的快照补齐容量，避免覆盖它已经返回的有效值。
                JsonNode capacity = capacities.path(modelId);
                if (context == null) {
                    Integer cachedContext = firstTokenLimit(capacity, 2048, MAX_CONTEXT_TOKENS, "context_window");
                    if (cachedContext != null && (output == null || cachedContext > output)) context = cachedContext;
                }
                if (output == null) {
                    Integer cachedOutput = firstTokenLimit(capacity, 128, MAX_OUTPUT_TOKENS, "max_tokens");
                    if (cachedOutput != null && (context == null || cachedOutput < context)) output = cachedOutput;
                }
                discovered.add(new DiscoveredModel(modelId, name, context, output));
            }
            if (discovered.isEmpty()) throw new IllegalStateException("模型列表接口未返回可用模型");
            // 聚合网关可能返回跨渠道的大列表，优先保留已登记模型，才能刷新其容量。
            if (sameEndpoint) {
                var configuredIds = new HashSet<String>();
                for (ModelSpec model : catalogModels(saved)) configuredIds.add(model.id());
                discovered.sort(Comparator.comparing(model -> !configuredIds.contains(model.id())));
            }
            var candidates = discovered.subList(0, Math.min(64, discovered.size()));
            boolean complete = candidates.stream().allMatch(model -> model.contextTokens() != null && model.maxOutputTokens() != null);
            return new ModelDiscovery(candidates, complete);
        } catch (TimeoutException | HttpTimeoutException e) {
            throw new IllegalStateException("获取模型列表超时，请检查模型列表路径和网络");
        } catch (ExecutionException | IOException e) {
            throw new IllegalStateException(connectionFailure(e));
        } finally {
            requests.release();
        }
    }

    private JsonNode localCapacitySnapshot(String providerId, URI endpoint) {
        if (!"http".equalsIgnoreCase(endpoint.getScheme()) || !validProviderId(providerId)
                || !Set.of("127.0.0.1", "[::1]", "::1").contains(endpoint.getHost()))
            return MissingNode.getInstance();
        try {
            // 不同连接可返回同名模型，容量快照必须与连接及模型列表地址一致。旧插件仍可读取原文件。
            var snapshot = store.read("ai/model-capacities/" + providerId + ".json", JsonNode.class);
            if (snapshot == null && "/v1/models".equals(endpoint.getRawPath()))
                snapshot = store.read("ai/dsh-model-capacities.json", JsonNode.class);
            if (snapshot == null || !endpoint.toString().equals(firstText(snapshot, "endpoint")))
                return MissingNode.getInstance();
            var timestamp = snapshot.path("generatedAt");
            if (!timestamp.isIntegralNumber() || !timestamp.canConvertToLong()) return MissingNode.getInstance();
            long generatedAt = timestamp.longValue();
            long now = System.currentTimeMillis();
            if (generatedAt > now || generatedAt < now - CAPACITY_SNAPSHOT_MAX_AGE.toMillis())
                return MissingNode.getInstance();
            var models = snapshot.path("models");
            return models.isObject() ? models : MissingNode.getInstance();
        } catch (IOException | IllegalArgumentException e) {
            log.warn("读取本机模型容量快照失败，使用网关模型列表 ({})", e.getClass().getSimpleName());
            return MissingNode.getInstance();
        }
    }

    private static String firstText(JsonNode node, String... fields) {
        for (String field : fields) if (node.path(field).isTextual()) return node.path(field).asText();
        return null;
    }

    private static Integer firstTokenLimit(JsonNode node, int minimum, int maximum, String... fields) {
        for (String field : fields) {
            JsonNode value = node.path(field);
            if (!(value.isIntegralNumber() && value.canConvertToInt())
                    && !(value.isTextual() && value.asText().strip().matches("[0-9]{1,10}"))) continue;
            long parsed = value.asLong(-1);
            if (parsed >= minimum && parsed <= maximum) return (int) parsed;
        }
        return null;
    }

    static void validate(Config c) {
        if (c == null)
            throw new IllegalArgumentException("模型配置不能为空");
        String target = endpoint(c);
        OutboundUrlGuard.validateModelEndpoint(target, isLoopbackHttpUrl(target), false);
        if (c.provider() == null || c.provider().length() > 80 || c.model() == null || c.model().isBlank() || c.model().length() > 128)
            throw new IllegalArgumentException("供应商/模型名称无效");
        if (c.contextTokens() < 2048 || c.contextTokens() > MAX_CONTEXT_TOKENS)
            throw new IllegalArgumentException("上下文预算须为2,048至1,048,576 tokens；512K请填写524288，不要填写512");
        // auto（0）表示不设显式上限、由服务端默认决定，跳过区间与"小于上下文"校验。
        if (c.maxOutputTokens() != MAX_OUTPUT_AUTO && (c.maxOutputTokens() < 128 || c.maxOutputTokens() > MAX_OUTPUT_TOKENS))
            throw new IllegalArgumentException("最大输出须为128至384,000 tokens；384K请填写384000，留空(0)表示跟随模型默认");
        if (c.maxOutputTokens() != MAX_OUTPUT_AUTO && c.maxOutputTokens() >= c.contextTokens())
            throw new IllegalArgumentException("最大输出必须小于上下文预算，请检查两个字段的完整token数值");
        if (!Double.isFinite(c.temperature()) || c.temperature() < 0 || c.temperature() > 2 || !Double.isFinite(c.topP()) || c.topP() <= 0 || c.topP() > 1 || c.timeoutMs() < 5000 || c.timeoutMs() > 120000)
            throw new IllegalArgumentException("temperature、top_p或超时时间无效");
    }

    static String endpoint(Config c) {
        return MappingAiController.resolveUrl(c.completionsPath() == null || c.completionsPath().isBlank() ? c.baseUrl() : "", c.baseUrl(), c.completionsPath());
    }

    public TestResult test() throws Exception {
        var start = System.nanoTime();
        var c = view();
        var reply = complete(PromptCatalog.CONNECTION_SYSTEM.text(), PromptCatalog.CONNECTION_USER.text(), 1024);
        return new TestResult(c.model(), reply, Duration.ofNanos(System.nanoTime() - start).toMillis());
    }

    public String complete(String system, String prompt) throws Exception {
        return complete(system, prompt, null);
    }

    public String completeForHost(String system, String prompt, String allowedHost) throws Exception {
        return complete(system, prompt, null);
    }

    public String completeForHost(String system, String prompt, String allowedHost, int outputLimit) throws Exception {
        return complete(system, prompt, outputLimit);
    }

    public String completeForHost(String system, String prompt, String allowedHost, int outputLimit, int remainingMs) throws Exception {
        return complete(system, prompt, outputLimit, remainingMs);
    }

    public static int taskOutputLimit(int configured, Integer requested) {
        boolean unspecified = requested == null || requested <= 0;
        // 配置为 auto（0）时不下发 max_tokens；仅在本次调用显式要求上限时才携带。
        if (configured == MAX_OUTPUT_AUTO)
            return unspecified ? MAX_OUTPUT_AUTO : Math.max(128, requested);
        return unspecified ? configured : Math.min(configured, Math.max(128, requested));
    }

    /** A completed HTTP response whose model output was truncated before it could be parsed. */
    public static final class OutputLimitReached extends IllegalStateException {
        public OutputLimitReached(int limit) {
            super("AI输出达到本次请求的长度上限（" + limit + " tokens）；请缩短请求或检查模型输出预算");
        }
    }

    private String complete(String system, String prompt, Integer limit) throws Exception {
        return complete(system, prompt, limit, Integer.MAX_VALUE);
    }

    private String complete(String system, String prompt, Integer limit, int remainingMs) throws Exception {
        var policySnapshot=AgentTrace.modelPolicy(this,()->modelPolicy==null ? AgentModelPolicyService.Settings.EMPTY : modelPolicy.settings());
        var original=AgentTrace.modelConfig(this,this::effective);
        var c = modelPolicy==null ? original : resolve(original,AgentTrace.phase(),policySnapshot);
        return invoke(c, policySnapshot, system, prompt, limit, remainingMs, false);
    }

    private String invoke(Config c, AgentModelPolicyService.Settings policySnapshot, String system, String prompt, Integer limit, int remainingMs, boolean ignoreDisabled) throws Exception {
        int timeout = Math.max(1, Math.min(c.timeoutMs(), remainingMs));
        validate(c);
        if (!ignoreDisabled && governance != null && !governance.isEnabled())
            throw new IllegalStateException("AI 总开关已关闭（规则模式）");
        if (!ignoreDisabled && dailyBudgetExceeded != null && dailyBudgetExceeded.getAsBoolean())
            throw new IllegalStateException("已达到今日 AI Token 预算上限，已自动切换为规则模式");
        String target = endpoint(c);
        OutboundUrlGuard.validateModelEndpoint(target, isLoopbackHttpUrl(target), true);
        if (dataGovernance != null && !dataGovernance.isModelEndpointAllowed(target)) {
            throw new IllegalStateException("当前数据治理策略要求仅使用本地模型端点，已拦截外发模型请求");
        }
        String effectivePrompt = dataGovernance == null ? prompt : dataGovernance.sanitizeText(prompt);
        boolean keyMissing = c.apiKey() == null || c.apiKey().isBlank();
        if ((!ignoreDisabled && !c.enabled()) || (keyMissing && !isLoopbackHttpUrl(target)))
            throw new IllegalStateException("请在AI配置中启用并配置模型");
        // Conservative UTF-8 byte budget; intentionally avoids silently dropping uploaded source or schema.
        int output = taskOutputLimit(c.maxOutputTokens(), limit);
        long inputBytes = (system + effectivePrompt).getBytes(StandardCharsets.UTF_8).length;
        // auto（不设上限）时用保守预留参与本地预算，避免发出过长的输入而不给输出留空间。
        int reserve = output == MAX_OUTPUT_AUTO ? AUTO_OUTPUT_RESERVE : output;
        if (inputBytes + reserve + 1024 > c.contextTokens())
            throw new IllegalArgumentException("样本、目标JSON和规则超过配置的上下文预算，请减少样本或调大上下文长度");
        if (!requests.tryAcquire())
            throw new IllegalStateException("AI正在处理其他请求，请稍后重试");
        String requestId = UUID.randomUUID().toString();
        long started = System.nanoTime();
        var headersReceived = new AtomicBoolean();
        AgentTelemetry.Usage reportedUsage=new AgentTelemetry.Usage(null,null,null,null,null,"UNKNOWN");
        String reportedModel=null;
        String callStatus="ERROR";
        var sink=AgentTrace.contentSink();
        boolean streamed=sink!=null && !blockingOnly.contains(target+"|"+c.model());
        Long firstToken=null;
        log.info("AI_REQUEST_START requestId={} taskId={} host={} model={} inputBytes={} outputLimit={} timeoutMs={} stream={} activeRequests={}", requestId, MDC.get("aiTaskId"), URI.create(target).getHost(), c.model(), inputBytes, output, c.timeoutMs(), streamed, 2 - requests.availablePermits());
        try {
            Reply reply=null;
            if(streamed) {
                try { reply=streamOnce(c,system,effectivePrompt,output,timeout,requestId,started,headersReceived,sink); }
                catch(StreamUnsupported unsupported) {
                    blockingOnly.add(target+"|"+c.model()); streamed=false;
                    log.info("AI_STREAM_UNSUPPORTED requestId={} status={}; falling back to a blocking request", requestId, unsupported.status);
                }
            }
            if(reply==null) reply=blockingOnce(c,system,effectivePrompt,output,timeout,requestId,started,headersReceived);
            reportedUsage=reply.usage(); reportedModel=reply.model(); firstToken=reply.firstTokenMs();
            if ("length".equals(reply.finishReason())) {
                callStatus="OUTPUT_LIMIT";
                throw new OutputLimitReached(output);
            }
            String content = reply.content().strip();
            if (content.isBlank())
                throw new IllegalStateException("AI未返回可用内容");
            log.info("AI_REQUEST_SUCCESS requestId={} elapsedMs={} firstTokenMs={} responseChars={} finishReason={}", requestId, Duration.ofNanos(System.nanoTime() - started).toMillis(), firstToken, content.length(), reply.finishReason());
            callStatus="COMPLETED";
            return content;
        } catch (TimeoutException | HttpTimeoutException e) {
            callStatus="TIMEOUT";
            log.warn("AI_REQUEST_FAILURE requestId={} category=TIMEOUT phase={} elapsedMs={}", requestId, headersReceived.get() ? "RESPONSE_BODY" : "WAITING_HEADERS", Duration.ofNanos(System.nanoTime() - started).toMillis());
            throw new IllegalStateException("AI请求超时（" + (headersReceived.get() ? "响应正文未完成" : "未收到响应头") + "，请求编号 " + requestId + "），请检查网络或调整超时时间");
        } catch (ExecutionException | IOException e) {
            log.warn("AI_REQUEST_FAILURE requestId={} category=TRANSPORT exceptionType={} headersReceived={}", requestId, e.getClass().getSimpleName(), headersReceived.get());
            throw new IllegalStateException(connectionFailure(e));
        } catch (RuntimeException e) {
            log.warn("AI_REQUEST_FAILURE requestId={} category=PROVIDER_RESPONSE exceptionType={}", requestId, e.getClass().getSimpleName());
            throw e;
        } catch (InterruptedException e) {
            callStatus="CANCELLED";
            Thread.currentThread().interrupt();
            throw e;
        } finally {
            AgentModelPolicyService.Cost cost=null;
            try { cost=AgentModelPolicyService.price(reportedModel,reportedUsage,policySnapshot); }
            catch(RuntimeException invalidTariff) { log.warn("AI_USAGE_PRICE_UNAVAILABLE requestId={}",requestId); }
            var call=new AgentTelemetry.ModelCall(requestId,AgentTrace.phase(),c.model(),reportedModel,callStatus,
                    Duration.ofNanos(System.nanoTime()-started).toMillis(),inputBytes,output,reportedUsage,
                    cost==null?null:cost.amount(),cost==null?null:cost.currency(),cost==null?null:cost.version(),
                    firstToken,c.provider(),streamed);
            AgentTrace.record(call);
            if(directUsageSink!=null) try { directUsageSink.accept(call); }
            catch(RuntimeException unavailableBudget) { log.warn("AI_DIRECT_USAGE_RECORD_UNAVAILABLE requestId={}",requestId); }
            if(modelPolicy!=null) try { modelPolicy.recordUsage(MDC.get("aiTaskId"),call); }
            catch(RuntimeException unavailableLedger) { log.warn("AI_USAGE_PERSISTENCE_UNAVAILABLE requestId={}",requestId); }
            log.info("AI_REQUEST_END requestId={} elapsedMs={} headersReceived={}", requestId, Duration.ofNanos(System.nanoTime() - started).toMillis(), headersReceived.get());
            requests.release();
        }
    }

    record Reply(String content, String finishReason, String model, AgentTelemetry.Usage usage, Long firstTokenMs) {}

    private static final class StreamUnsupported extends Exception {
        final int status;
        StreamUnsupported(int status) { super(null, null, false, false); this.status = status; }
    }

    /** Endpoint+model pairs that rejected stream=true; they are served by blocking requests until restart. */
    private final Set<String> blockingOnly = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private final java.util.concurrent.ExecutorService streamReaders = java.util.concurrent.Executors.newCachedThreadPool(r -> {
        var thread = new Thread(r, "ai-model-stream");
        thread.setDaemon(true);
        return thread;
    });

    @Override public java.util.List<com.yt.ai.config.GracefulExecutors.Pool> managedExecutors() { return java.util.List.of(com.yt.ai.config.GracefulExecutors.primary("ai-model-streams", streamReaders)); }
    @jakarta.annotation.PreDestroy void stopStreams() { com.yt.ai.config.GracefulExecutors.shutdown(streamReaders, "ai-model-streams", 3); }

    private HttpRequest.Builder request(Config c, int timeout) {
        var builder = HttpRequest.newBuilder(URI.create(endpoint(c))).timeout(Duration.ofMillis(timeout))
                .header("Content-Type", "application/json");
        if (c.apiKey() != null && !c.apiKey().isBlank()) {
            builder.header("Authorization", "Bearer " + c.apiKey());
        }
        return builder;
    }

    private static List<Map<String, String>> messages(String system, String prompt) {
        return List.of(Map.of("role", "system", "content", system), Map.of("role", "user", "content", prompt));
    }

    private Reply blockingOnce(Config c, String system, String prompt, int output, int timeout, String requestId, long started, AtomicBoolean headersReceived) throws Exception {
        var body = new LinkedHashMap<String, Object>();
        body.put("model", c.model()); body.put("temperature", c.temperature()); body.put("top_p", c.topP());
        // auto 时不发 max_tokens，交给服务端默认输出上限。
        if (output != MAX_OUTPUT_AUTO) body.put("max_tokens", output);
        body.put("stream", false); body.put("messages", messages(system, prompt));
        var request = request(c, timeout).POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body))).build();
        int responseLimit = responseLimit(output);
        var future = client.sendAsync(request, info -> {
            headersReceived.set(true);
            log.info("AI_RESPONSE_HEADERS requestId={} status={} elapsedMs={}", requestId, info.statusCode(), Duration.ofNanos(System.nanoTime() - started).toMillis());
            return new OpenObserveLogService.LimitedBody(responseLimit, "AI响应超过大小限制，请减少最大输出长度");
        });
        HttpResponse<byte[]> response;
        try {
            response = future.get(timeout, TimeUnit.MILLISECONDS);
        } finally {
            if (!future.isDone())
                future.cancel(true);
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300)
            throw new IllegalStateException("AI服务HTTP " + response.statusCode() + "，请检查模型名称、API Key及接口地址");
        if (response.body().length > responseLimit)
            throw new IllegalStateException("AI响应超过大小限制，请减少最大输出长度");
        return blockingReply(json.readTree(response.body()));
    }

    private static Reply blockingReply(JsonNode responseJson) {
        var choice = responseJson.path("choices").path(0);
        return new Reply(choice.path("message").path("content").asText(), choice.path("finish_reason").asText(),
                reportedModel(responseJson), ProviderUsage.parse(responseJson), null);
    }

    private static String reportedModel(JsonNode node) {
        return node.path("model").isTextual() && node.path("model").asText().length() <= 128 ? AgentRuntimeService.clean(node.path("model").asText()) : null;
    }

    private Reply streamOnce(Config c, String system, String prompt, int output, int timeout, String requestId, long started,
                             AtomicBoolean headersReceived, java.util.function.Consumer<String> sink) throws Exception {
        var body = new LinkedHashMap<String, Object>();
        body.put("model", c.model()); body.put("temperature", c.temperature()); body.put("top_p", c.topP());
        // auto 时不发 max_tokens，交给服务端默认输出上限。
        if (output != MAX_OUTPUT_AUTO) body.put("max_tokens", output);
        body.put("stream", true); body.put("stream_options", Map.of("include_usage", true));
        body.put("messages", messages(system, prompt));
        var request = request(c, timeout).header("Accept", "text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body))).build();
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout);
        var future = client.sendAsync(request, info -> {
            headersReceived.set(true);
            log.info("AI_RESPONSE_HEADERS requestId={} status={} elapsedMs={} stream=true", requestId, info.statusCode(), Duration.ofNanos(System.nanoTime() - started).toMillis());
            return HttpResponse.BodySubscribers.ofLines(StandardCharsets.UTF_8);
        });
        HttpResponse<java.util.stream.Stream<String>> response;
        try {
            response = future.get(timeout, TimeUnit.MILLISECONDS);
        } finally {
            if (!future.isDone())
                future.cancel(true);
        }
        var lines = response.body();
        try {
            int status = response.statusCode();
            if (Set.of(400, 404, 405, 415, 422).contains(status)) throw new StreamUnsupported(status);
            if (status < 200 || status >= 300)
                throw new IllegalStateException("AI服务HTTP " + status + "，请检查模型名称、API Key及接口地址");
            var accumulator = new SseAccumulator(json, sink, started, responseLimit(output));
            var reading = streamReaders.submit(() -> {
                var iterator = lines.iterator();
                while (iterator.hasNext()) if (accumulator.line(iterator.next())) break;
                return accumulator.reply();
            });
            try {
                return reading.get(Math.max(1, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())), TimeUnit.MILLISECONDS);
            } catch (ExecutionException e) {
                if (e.getCause() instanceof RuntimeException runtime) throw runtime;
                throw e;
            } finally {
                reading.cancel(true);
            }
        } finally {
            lines.close();
        }
    }

    /** Folds Chat Completions SSE chunks; a provider that ignores stream=true and answers with JSON is also accepted. */
    static final class SseAccumulator {
        private final ObjectMapper json;
        private final java.util.function.Consumer<String> sink;
        private final long started;
        private final int limit;
        private final StringBuilder content = new StringBuilder();
        private final StringBuilder plain = new StringBuilder();
        private String finish = "", model;
        private AgentTelemetry.Usage usage = new AgentTelemetry.Usage(null, null, null, null, null, "UNKNOWN");
        private Long firstTokenMs;

        SseAccumulator(ObjectMapper json, java.util.function.Consumer<String> sink, long started, int limit) {
            this.json = json; this.sink = sink; this.started = started; this.limit = limit;
        }

        /** Returns true once the provider signalled the end of the stream. */
        boolean line(String line) throws IOException {
            if (line == null || line.isBlank() || line.startsWith(":") || line.startsWith("event:")) return false;
            if (!line.startsWith("data:")) {
                plain.append(line).append('\n');
                if (plain.length() > limit) throw new IllegalStateException("AI响应超过大小限制，请减少最大输出长度");
                return false;
            }
            String data = line.substring(5).strip();
            if (data.equals("[DONE]")) return true;
            var chunk = json.readTree(data);
            if (chunk.has("error")) throw new IllegalStateException("AI服务在流式响应中返回错误，请检查模型名称和配额");
            if (model == null) model = reportedModel(chunk);
            if (chunk.path("usage").isObject()) usage = ProviderUsage.parse(chunk);
            var choice = chunk.path("choices").path(0);
            String delta = choice.path("delta").path("content").asText("");
            if (!delta.isEmpty()) {
                if (firstTokenMs == null) firstTokenMs = Duration.ofNanos(System.nanoTime() - started).toMillis();
                content.append(delta);
                if (content.length() > limit) throw new IllegalStateException("AI响应超过大小限制，请减少最大输出长度");
                try { sink.accept(delta); } catch (RuntimeException ignored) { /* A preview failure must not fail the model call. */ }
            }
            if (choice.path("finish_reason").isTextual()) finish = choice.path("finish_reason").asText();
            return false;
        }

        Reply reply() throws IOException {
            if (content.isEmpty() && !plain.isEmpty()) return blockingReply(json.readTree(plain.toString()));
            return new Reply(content.toString(), finish, model, usage, firstTokenMs);
        }
    }

    static int responseLimit(int outputTokens) {
        int accounted = outputTokens == MAX_OUTPUT_AUTO ? MAX_OUTPUT_TOKENS : outputTokens;
        return Math.max(262144, accounted * 16 + 65536);
    }

    static String connectionFailure(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof HttpTimeoutException || cause instanceof TimeoutException)
                return "AI请求超时，请检查网络或调整超时时间";
            if (cause instanceof SSLException)
                return "AI连接失败：TLS证书或握手异常，请核对Java信任证书和代理";
            if (cause instanceof UnknownHostException)
                return "AI连接失败：DNS无法解析模型服务地址";
            String message = Objects.toString(cause.getMessage(), "");
            if (message.contains("GOAWAY") || message.contains("RST_STREAM"))
                return "AI连接失败：HTTP/2连接被服务端中断";
            if (message.contains("too large") || message.contains("超过64") || message.contains("响应超过"))
                return "AI响应超过大小限制，请减少最大输出长度";
            if (cause instanceof ConnectException)
                return "AI连接失败：无法建立连接，请检查代理和网络";
        }
        Throwable root = error;
        while (root.getCause() != null) root = root.getCause();
        return "AI连接失败（" + root.getClass().getSimpleName() + "），请检查接口地址和网络";
    }

    private String encrypt(String plain) throws Exception {
        return credentialCipher.encrypt(plain);
    }

    private String decrypt(String encrypted) throws Exception {
        if (encrypted == null || encrypted.isBlank())
            return "";
        if (!encrypted.startsWith(CredentialCipher.VERSION_V2 + ":")) {
            String[] parts = encrypted.split(":", -1);
            if (parts.length >= 2) {
                return credentialCipher.decrypt(parts[0], parts[1]);
            }
        }
        return credentialCipher.decrypt(encrypted);
    }
}
