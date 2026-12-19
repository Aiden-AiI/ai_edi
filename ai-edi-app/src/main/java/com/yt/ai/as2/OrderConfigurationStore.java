package com.yt.ai.as2;
import com.fasterxml.jackson.databind.*;
import com.yt.ai.domain.mapping.adapter.repository.IWorkflowMappingRepository;
import com.yt.ai.domain.mapping.service.OrderMappingEngine;
import com.yt.ai.domain.order.model.Order850Models.*;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.domain.translation.service.Order850Translator;
import com.yt.ai.infrastructure.security.CredentialCipher;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import com.yt.ai.types.observability.TechnicalFailure;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;

import static com.yt.ai.as2.Order850Runtime.BATCH_TEST_ENDPOINT;
import static com.yt.ai.as2.Order850Runtime.TEST_ENDPOINT;

/**
 * Partner mapping, workflow and HTTP policy persistence; no queue execution or network calls.
 */
final class OrderConfigurationStore {

    private final As2FileStore store;

    private final PartnerConfigurationService partners;

    private final Order850Database database;
    private final IWorkflowMappingRepository mappings;

    private final CredentialCipher credentialCipher;

    private final boolean encryptionConfigured;

    private static final List<String> NODES = List.of("AS2", "X12", "MAP", "REST");

    OrderConfigurationStore(As2FileStore store, PartnerConfigurationService partners, Order850Database database, String password, IWorkflowMappingRepository mappings) {
        this(store, partners, database, password, "", mappings);
    }

    OrderConfigurationStore(As2FileStore store, PartnerConfigurationService partners, Order850Database database, String password, String previousPassword, IWorkflowMappingRepository mappings) {
        this.store = store;
        this.partners = partners;
        this.database = database;
        this.mappings = mappings;
        String safePrimary = password == null ? "" : password;
        encryptionConfigured = safePrimary.length() >= 16;
        credentialCipher = new CredentialCipher("order850-token", safePrimary, previousPassword);
    }

    HttpNode savedHttpNode(String code) throws Exception {
        return store.read("order850/http/" + code + ".json", HttpNode.class);
    }

    HttpNode httpNode(String code, Configuration c) throws Exception {
        var node = savedHttpNode(code);
        if (node != null)
            return node;
        return new HttpNode(c.enabled(), automatic(c), c.forceBatch() ? batchEndpoint(c.endpoint()) : c.endpoint(), "POST", c.forceBatch() ? "ARRAY" : "OBJECT", "HEADER", "token", "", c.token(), Map.of(), Order850DispatchTiming.DEFAULT_HTTP_TIMEOUT_MS, "JSON_FIELDS");
    }

    public HttpNodeView httpConfiguration(String code) throws Exception {
        partners.get(code);
        var c = stored(code);
        if (c == null)
            c = new Configuration(false, TEST_ENDPOINT, "", "A-Premium", "US", "STANDARD SHIPPING", "", false, null);
        var n = httpNode(code, c);
        return new HttpNodeView(n.enabled(), n.autoPush(), n.url(), n.method(), n.bodyMode(), n.authType(), n.authHeader(), n.username(), n.secret() != null && !n.secret().isBlank(), n.headers(), n.timeoutMs(), n.successMode(), savedHttpNode(code) == null);
    }

    public synchronized HttpNodeView configureHttp(String code, HttpNode n) throws Exception {
        partners.get(code);
        validateHttp(n);
        var c = stored(code);
        var old = c == null ? savedHttpNode(code) : httpNode(code, c);
        boolean same = old != null && sameOrigin(old.url(), n.url()) && Objects.equals(old.authType(), n.authType()) && Objects.equals(old.authHeader(), n.authHeader()) && Objects.equals(old.username(), n.username());
        String secret = "NONE".equals(n.authType()) ? null
                : n.secret() == null || n.secret().isBlank() ? (same ? reencryptIfNeeded(old.secret()) : null) : encrypt(n.secret());
        if (!"NONE".equals(n.authType()) && (secret == null || secret.isBlank()))
            throw new IllegalArgumentException("请选择鉴权并填写凭证；更换Origin、鉴权方式或账号后请重新填写");
        store.write("order850/http/" + code + ".json", new HttpNode(n.enabled(), n.autoPush(), n.url(), n.method(), n.bodyMode(), n.authType(), n.authHeader(), n.username(), secret, n.headers() == null ? Map.of() : Map.copyOf(n.headers()), n.timeoutMs(), n.successMode()));
        database.wake(code);
        return httpConfiguration(code);
    }

    static void validateHttp(HttpNode n) {
        if (n == null)
            throw new IllegalArgumentException("HTTP节点配置不能为空");
        URI u;
        try {
            u = URI.create(n.url());
        } catch (Exception e) {
            throw new IllegalArgumentException("接口URL无效");
        }
        if (u.getScheme() == null || !Set.of("http", "https").contains(u.getScheme().toLowerCase(Locale.ROOT)) || u.getHost() == null || u.getUserInfo() != null || u.getFragment() != null || n.url().length() > 2048)
            throw new IllegalArgumentException("请填写完整HTTP或HTTPS地址，不包含账号和片段");
        com.yt.ai.domain.security.OutboundUrlGuard.validateAtSave(n.url(), true);
        if (n.method() == null || n.bodyMode() == null || n.authType() == null || n.successMode() == null || !Set.of("POST", "PUT", "PATCH").contains(n.method()) || !Set.of("OBJECT", "ARRAY").contains(n.bodyMode()) || !Set.of("NONE", "HEADER", "BEARER", "BASIC").contains(n.authType()) || !Set.of("JSON_FIELDS", "HTTP_STATUS").contains(n.successMode()))
            throw new IllegalArgumentException("HTTP方法、请求格式、鉴权或成功规则无效");
        if (u.getPort() < -1 || u.getPort() == 0 || u.getPort() > 65535)
            throw new IllegalArgumentException("接口端口无效");
        if (!"NONE".equals(n.authType()) && !secureCredentialTarget(u))
            throw new IllegalArgumentException("鉴权请求须使用HTTPS；HTTP仅允许显式配置的本机测试地址");
        if (n.timeoutMs() < 1000 || n.timeoutMs() > 120000)
            throw new IllegalArgumentException("请求超时须为1000至120000毫秒");
        if ("HEADER".equals(n.authType()) && !validHeader(n.authHeader()))
            throw new IllegalArgumentException("鉴权请求头名称无效");
        if ("HEADER".equals(n.authType()) && Set.of("host", "connection", "content-length", "content-type", "idempotency-key", "cookie").contains(n.authHeader().toLowerCase(Locale.ROOT)))
            throw new IllegalArgumentException("该请求头不能用于鉴权");
        if ("BASIC".equals(n.authType()) && (n.username() == null || n.username().isBlank() || n.username().contains(":") || n.username().contains("\r") || n.username().contains("\n")))
            throw new IllegalArgumentException("Basic账号无效");
        if (n.headers() != null) {
            if (n.headers().size() > 20)
                throw new IllegalArgumentException("自定义请求头最多20个");
            var names = new HashSet<String>();
            for (var h : n.headers().entrySet()) {
                if (!validHeader(h.getKey()))
                    throw new IllegalArgumentException("请求头名称无效");
                String name = h.getKey().toLowerCase(Locale.ROOT);
                if (!validHeader(h.getKey()) || !names.add(name) || Set.of("host", "connection", "content-length", "content-type", "authorization", "proxy-authorization", "cookie", "token", "x-api-key", "idempotency-key").contains(name) || name.equals(Objects.toString(n.authHeader(), "").toLowerCase(Locale.ROOT)))
                    throw new IllegalArgumentException("请求头名称重复或为保留/鉴权字段，请使用鉴权设置");
                if (h.getValue() == null || h.getValue().length() > 1024 || h.getValue().contains("\r") || h.getValue().contains("\n"))
                    throw new IllegalArgumentException("请求头值无效");
            }
        }
    }

    static boolean sameOrigin(String first, String second) {
        try {
            URI a = URI.create(first), b = URI.create(second);
            return a.getScheme().equalsIgnoreCase(b.getScheme()) && a.getHost().equalsIgnoreCase(b.getHost())
                    && effectivePort(a) == effectivePort(b);
        } catch (RuntimeException invalid) { return false; }
    }

    private static int effectivePort(URI uri) {
        return uri.getPort() == -1 ? "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80 : uri.getPort();
    }

    static boolean secureCredentialTarget(URI uri) {
        return "https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme())
                && Set.of("127.0.0.1", "localhost", "[::1]").contains(Objects.toString(uri.getHost(), "").toLowerCase(Locale.ROOT));
    }

    private static boolean validHeader(String name) {
        return name != null && name.matches("[A-Za-z][A-Za-z0-9-]{0,63}");
    }

    public Workflow workflow(String code) throws Exception {
        partners.get(code);
        var w = store.read("order850/workflows/" + code + ".json", Workflow.class);
        return w == null ? new Workflow(code, true, 1, NODES) : new Workflow(code, w.enabled(), w.revision(), NODES);
    }

    public synchronized Workflow configureWorkflow(String code, boolean enabled, int revision) throws Exception {
        var old = workflow(code);
        if (old.revision() != revision)
            throw new IllegalStateException("工作流已变更，请刷新后保存");
        var w = new Workflow(code, enabled, revision + 1, NODES);
        store.write("order850/workflows/" + code + ".json", w);
        database.wake(code);
        return w;
    }

    Configuration stored(String code) throws Exception {
        partners.get(code);
        var c = store.read("order850/config/" + code + ".json", Configuration.class);
        return c != null && BATCH_TEST_ENDPOINT.equals(c.endpoint()) ? new Configuration(c.enabled(), TEST_ENDPOINT, c.distributorId(), c.supplierId(), c.country(), c.shipVia(), c.storeName(), false, c.token(), true, c.autoPush()) : c;
    }

    private boolean automatic(Configuration c) {
        return Boolean.TRUE.equals(c.autoPush());
    }

    private ConfigurationView view(String code, Configuration c) throws Exception {
        var n = savedHttpNode(code);
        return new ConfigurationView(n == null ? c.enabled() : n.enabled(), c.endpoint(), c.distributorId(), c.supplierId(), c.country(), c.shipVia(), c.storeName(), c.detailArray(), c.token() != null && !c.token().isBlank(), c.forceBatch(), n == null ? automatic(c) : n.autoPush());
    }

    public ConfigurationView configuration(String code) throws Exception {
        var c = stored(code);
        return view(code, c == null ? new Configuration(false, TEST_ENDPOINT, "", "A-Premium", "US", "STANDARD SHIPPING", "", false, null) : c);
    }

    public synchronized ConfigurationView configure(String code, Configuration c) throws Exception {
        var old = stored(code);
        if (c == null)
            throw new IllegalArgumentException("850配置不能为空");
        URI uri;
        try {
            uri = URI.create(c.endpoint());
        } catch (Exception ex) {
            throw new IllegalArgumentException("内部接口URL无效");
        }
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null || uri.getFragment() != null)
            throw new IllegalArgumentException("内部接口须为不含账号或片段的HTTPS地址");
        com.yt.ai.domain.security.OutboundUrlGuard.validateAtSave(c.endpoint(), false);
        if (c.distributorId() == null || c.distributorId().isBlank() || c.distributorId().length() > 64)
            throw new IllegalArgumentException("请填写内部系统分销商编码（最多64位）");
        for (String field : new String[] { c.supplierId(), c.country(), c.shipVia(), c.storeName() }) if (field != null && field.length() > 256)
            throw new IllegalArgumentException("映射默认值不能超过256位");
        if ((c.token() == null || c.token().isBlank()) && old != null && old.token() != null && !old.token().isBlank() && !sameOrigin(old.endpoint(), c.endpoint()))
            throw new IllegalArgumentException("更换接口Origin后请重新填写凭据");
        String token = c.token() == null || c.token().isBlank()
                ? (old == null ? null : reencryptIfNeeded(old.token()))
                : encrypt(c.token());
        if (savedHttpNode(code) == null && c.enabled() && (token == null || token.isBlank()))
            throw new IllegalArgumentException("启用推送前请配置接口token");
        boolean forceBatch = c.forceBatch() || BATCH_TEST_ENDPOINT.equals(c.endpoint());
        String endpoint = BATCH_TEST_ENDPOINT.equals(c.endpoint()) ? TEST_ENDPOINT : c.endpoint();
        if (forceBatch)
            batchEndpoint(endpoint);
        var saved = new Configuration(c.enabled(), endpoint, c.distributorId(), c.supplierId(), c.country(), c.shipVia(), c.storeName(), c.detailArray(), token, forceBatch, c.autoPush() == null && old != null ? old.autoPush() : c.autoPush());
        store.write("order850/config/" + code + ".json", saved);
        database.wake(code);
        return view(code, saved);
    }

    String encrypt(String token) throws Exception {
        if (!encryptionConfigured)
            throw new IllegalStateException("请先设置至少16位主密钥（EDI_CREDENTIAL_MASTER_KEY 或 EDI_AS2_KEYSTORE_PASSWORD）");
        if (token.length() > 4096 || token.contains("\r") || token.contains("\n"))
            throw new IllegalArgumentException("token格式无效");
        return credentialCipher.encrypt(token);
    }

    String decrypt(String token) throws Exception {
        if (!encryptionConfigured)
            throw new IllegalStateException("请先设置至少16位主密钥（EDI_CREDENTIAL_MASTER_KEY 或 EDI_AS2_KEYSTORE_PASSWORD）");
        if (token != null && !token.startsWith(CredentialCipher.VERSION_V2 + ":")) {
            String[] parts = token.split(":", -1);
            if (parts.length >= 2) {
                return credentialCipher.decrypt(parts[0], parts[1]);
            }
        }
        return credentialCipher.decrypt(token);
    }

    private String reencryptIfNeeded(String existing) throws Exception {
        if (existing == null || existing.isBlank() || !encryptionConfigured || !credentialCipher.needsReencrypt(existing)) {
            return existing;
        }
        return encrypt(decrypt(existing));
    }

    public OrderMappingEngine.Config mapConfiguration(String code) throws Exception {
        partners.get(code);
        var saved = mappings.get(code, "850");
        if (saved != null) return saved;
        var legacy = store.read("order850/mapping/" + code + ".json", OrderMappingEngine.Config.class);
        if (legacy == null) return OrderMappingEngine.defaults();
        OrderMappingEngine.validate(legacy);
        return mappings.initialize(code, "850", legacy);
    }

    void migrateMaps() throws Exception {
        for (var partner : partners.list()) {
            String code = partner.getPartnerCode();
            if (mappings.get(code, "850") == null && store.read("order850/mapping/" + code + ".json", OrderMappingEngine.Config.class) != null) mapConfiguration(code);
        }
    }

    public synchronized OrderMappingEngine.Config configureMap(String code, OrderMappingEngine.Config c) throws Exception {
        var old = mapConfiguration(code);
        OrderMappingEngine.validate(c);
        if(c.loops()!=null && !c.loops().isEmpty()) throw new IllegalArgumentException("850当前使用单商品循环，嵌套循环用于856");
        if ("X12".equals(c.outputFormat())) throw new IllegalArgumentException("850接收工作流需输出JSON/XML业务结构给REST端口");
        if (c.revision() != old.revision())
            throw new IllegalStateException("映射已被修改，请刷新后重试");
        if (!mappings.save(code, "850", c)) throw new IllegalStateException("映射已被修改，请刷新后重试");
        return mappings.get(code, "850");
    }

    static Order850Translator.Mapping mapping(Configuration c) {
        return new Order850Translator.Mapping(c.distributorId(), c.supplierId(), c.country(), c.shipVia(), c.storeName(), c.detailArray());
    }

    static String batchEndpoint(String singleEndpoint) {
        URI uri = URI.create(singleEndpoint);
        String path = uri.getPath();
        String suffix = "/order/sync";
        if (!path.endsWith(suffix))
            throw new IllegalArgumentException("单条接口路径须以/order/sync结尾，才能生成批量接口地址");
        return uri.resolve(path.substring(0, path.length() - suffix.length()) + "/order/inner/orderSyncToOms").toString();
    }
}
