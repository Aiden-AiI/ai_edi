package com.yt.ai.as2;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.config.As2Settings;
import com.yt.ai.config.PersistenceConfiguration;
import com.yt.ai.domain.as2.adapter.repository.IAs2AsyncMdnRepository;
import com.yt.ai.domain.as2.adapter.repository.IAs2ExchangeRepository;
import com.yt.ai.domain.as2.model.As2AsyncMdnModels.AsyncMdnStatus;
import com.yt.ai.domain.as2.model.As2AsyncMdnModels.MdnOutboxStatus;
import com.yt.ai.domain.as2.model.As2AsyncMdnModels.MdnOutboxTask;
import com.yt.ai.domain.as2.model.As2AsyncMdnModels.PendingAsyncMdn;
import com.yt.ai.domain.as2.service.As2CallbackUrlPolicy;
import com.yt.ai.domain.evidence.adapter.repository.IEventIndexRepository;
import com.yt.ai.domain.governance.model.RbacModels;
import com.yt.ai.domain.inventory846.adapter.repository.IInventory846Repository;
import com.yt.ai.domain.order855.adapter.repository.IOrder855Repository;
import com.yt.ai.domain.order856.adapter.repository.IOrder856Repository;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.domain.translation.model.valobj.X12Interchange;
import com.yt.ai.domain.translation.service.OutboundDocumentPolicy;
import com.yt.ai.domain.translation.service.X12TestMessageGenerator;
import com.yt.ai.infrastructure.transport.as2.*;
import com.yt.ai.types.enums.EdiEnum;
import com.yt.ai.types.observability.TechnicalFailure;
import com.yt.ai.workflow.WorkflowPortArchive;
import java.io.*;
import java.math.BigInteger;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.security.cert.*;
import java.security.cert.Certificate;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import lombok.extern.slf4j.Slf4j;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.jcajce.*;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.DependsOn;
import org.springframework.stereotype.Service;

/**
 * Application composition for one self identity and synchronous, small-file AS2 interoperability.
 */
@Slf4j
@Service
@DependsOn("configurationWriterLease")
public class As2Runtime {

    public static final String RECEIVE_PATH = "/api/as2/receive";
    public static final String MDN_PATH = "/api/as2/mdn";
    private static final String ALIAS_SELF_ACTIVE = "self";
    private static final String ALIAS_SELF_NEXT = "self-next";
    private static final String ALIAS_SELF_PREVIOUS = "self-previous";
    private static final Set<String> TRACKED_WORKFLOW_DOC_TYPES = Set.of("850", "855", "856", "846", "810");

    public interface AsyncMdnUpstreamListener {
        void onAsyncMdnFinalized(String partnerCode, String eventId, boolean verified, String targetJobStatus, String detail);
    }

    public record Identity(String as2Id, String receiveUrl, String encryptedKeyStore) {
    }

    public record SelfView(boolean configured, boolean keyStorePasswordConfigured, String as2Id, String publicBaseUrl, String receiveUrl, String fingerprint, String expiresAt) {
    }

    public record SelfCertSlot(String slot, String algorithm, String fingerprint, String expiresAt, boolean valid) {
    }

    public record SelfCertificatesView(SelfView active, SelfCertSlot next, SelfCertSlot previous) {
    }

    public record HttpAuth(String type, String username, String secret) {
        public HttpAuth normalized() {
            String t = type == null || type.isBlank() ? "NONE" : type.trim().toUpperCase(Locale.ROOT);
            return new HttpAuth(t, username == null ? "" : username.trim(), secret == null ? "" : secret);
        }
        public HttpAuth redacted() {
            return new HttpAuth(type == null ? "NONE" : type, username == null ? "" : username,
                    secret != null && !secret.isBlank() ? "[REDACTED]" : "");
        }
    }

    public record Policy(
            Boolean compressBeforeSigning,
            Boolean sendSigned,
            Boolean sendEncrypted,
            Boolean requireSigned,
            Boolean requireEncrypted,
            String certificateFingerprint,
            List<String> allowedCidrs,
            List<String> allowedAsyncMdnUrls,
            Long maxInboundBytes,
            HttpAuth outboundHttpAuth,
            HttpAuth inboundHttpAuth) {
        @JsonCreator
        public Policy(
                @JsonProperty("compressBeforeSigning") Boolean compressBeforeSigning,
                @JsonProperty("sendSigned") Boolean sendSigned,
                @JsonProperty("sendEncrypted") Boolean sendEncrypted,
                @JsonProperty("requireSigned") Boolean requireSigned,
                @JsonProperty("requireEncrypted") Boolean requireEncrypted,
                @JsonProperty("certificateFingerprint") String certificateFingerprint,
                @JsonProperty("allowedCidrs") List<String> allowedCidrs,
                @JsonProperty("allowedAsyncMdnUrls") List<String> allowedAsyncMdnUrls,
                @JsonProperty("maxInboundBytes") Long maxInboundBytes,
                @JsonProperty("outboundHttpAuth") HttpAuth outboundHttpAuth,
                @JsonProperty("inboundHttpAuth") HttpAuth inboundHttpAuth) {
            this.compressBeforeSigning = compressBeforeSigning;
            this.sendSigned = sendSigned;
            this.sendEncrypted = sendEncrypted;
            this.requireSigned = requireSigned;
            this.requireEncrypted = requireEncrypted;
            this.certificateFingerprint = certificateFingerprint;
            this.allowedCidrs = allowedCidrs;
            this.allowedAsyncMdnUrls = allowedAsyncMdnUrls == null ? List.of() : List.copyOf(allowedAsyncMdnUrls);
            this.maxInboundBytes = maxInboundBytes;
            this.outboundHttpAuth = outboundHttpAuth == null ? new HttpAuth("NONE", "", "") : outboundHttpAuth.normalized();
            this.inboundHttpAuth = inboundHttpAuth == null ? new HttpAuth("NONE", "", "") : inboundHttpAuth.normalized();
        }

        public Policy(
                Boolean compressBeforeSigning,
                Boolean sendSigned,
                Boolean sendEncrypted,
                Boolean requireSigned,
                Boolean requireEncrypted,
                String certificateFingerprint,
                List<String> allowedCidrs,
                List<String> allowedAsyncMdnUrls,
                Long maxInboundBytes) {
            this(compressBeforeSigning, sendSigned, sendEncrypted, requireSigned, requireEncrypted,
                    certificateFingerprint, allowedCidrs, allowedAsyncMdnUrls, maxInboundBytes, null, null);
        }

        public Policy(
                Boolean compressBeforeSigning,
                Boolean sendSigned,
                Boolean sendEncrypted,
                Boolean requireSigned,
                Boolean requireEncrypted,
                String certificateFingerprint,
                List<String> allowedCidrs) {
            this(compressBeforeSigning, sendSigned, sendEncrypted, requireSigned, requireEncrypted,
                    certificateFingerprint, allowedCidrs, List.of(), null, null, null);
        }
    }

    public record Event(String id, String partnerCode, String direction, String messageId, String status, String timestamp, String detail, String payloadHash, int bytes) {
    }

    public record StoredPayload(String messageId, String hash, byte[] payload, boolean signed, boolean encrypted) {
    }

    public record StoredReceipt(int status, Map<String, List<String>> headers, byte[] body) {
    }

    private final PartnerConfigurationService partners;

    private final As2FileStore store;

    private final String password;

    private Order850Database orderQueue;

    private X12ProtocolStore x12;
    private WorkflowPortArchive portArchive;
    @Autowired
    void attachPortArchive(WorkflowPortArchive archive) { this.portArchive=archive; }
    private IAs2ExchangeRepository exchanges;
    @Autowired
    void attachExchanges(IAs2ExchangeRepository repository) { this.exchanges = repository; }

    private AiEvidenceRepository aiEvidence;

    private AiSecretVault vault;

    @Autowired(required = false)
    void attachVault(AiSecretVault vault) {
        this.vault = vault;
    }

    @Autowired
    void attachEvidence(AiEvidenceRepository evidence) {
        this.aiEvidence = evidence;
    }

    @Autowired
    void attachX12(X12ProtocolStore runtime) {
        this.x12 = runtime;
    }

    @Autowired
    void attachQueue(Order850Database queue) {
        this.orderQueue = queue;
    }

    private volatile com.yt.ai.ops.ExceptionHubService exceptionHub;
    private volatile IAs2AsyncMdnRepository asyncMdnRepo;
    private volatile IInventory846Repository inventoryRepo;
    private volatile IOrder855Repository order855Repo;
    private volatile IOrder856Repository order856Repo;
    private final List<AsyncMdnUpstreamListener> upstreamListeners = new java.util.concurrent.CopyOnWriteArrayList<>();
    private volatile int asyncMdnTimeoutMinutes = 30;
    private volatile long defaultMaxInboundBytes = SynchronousAs2Channel.MAX_BYTES;
    private volatile long maxDecompressedBytes = 512L * 1024 * 1024;

    @Autowired(required = false)
    void attachExceptionHub(com.yt.ai.ops.ExceptionHubService hub) {
        this.exceptionHub = hub;
    }

    @Autowired(required = false)
    public void attachAsyncMdnRepository(IAs2AsyncMdnRepository repo) {
        this.asyncMdnRepo = repo;
    }

    @Autowired(required = false)
    void attachUpstreamRepositories(
            @Autowired(required = false) IInventory846Repository inv,
            @Autowired(required = false) IOrder855Repository o855,
            @Autowired(required = false) IOrder856Repository o856) {
        this.inventoryRepo = inv;
        this.order855Repo = o855;
        this.order856Repo = o856;
    }

    public void registerUpstreamListener(AsyncMdnUpstreamListener listener) {
        if (listener != null) {
            upstreamListeners.add(listener);
        }
    }

    private void reportAs2Failure(String partner, String direction, String eventId, String status, String detail) {
        var hub = this.exceptionHub;
        if (hub == null) return;
        try {
            var meta = store.read("metadata/" + eventId + ".json", MessageMetadata.class);
            String docType = (meta == null || meta.docTypes().isEmpty()) ? "AS2" : meta.docTypes().get(0);
            String orderNumber = (meta == null || meta.orderNumbers().isEmpty()) ? "" : meta.orderNumbers().get(0);
            String stage = "IN".equals(direction) ? "AS2_RX" : "AS2_TX";
            hub.recordFailure(partner, docType, stage, eventId, orderNumber, status, detail);
        } catch (Exception ignored) {}
    }

    private final Object[] receiveLocks = IntStream.range(0, 256).mapToObj(i -> new Object()).toArray();

    private Semaphore receiveSlots = new Semaphore(8);

    private final boolean allowEmptyCidr;

    private final boolean allowUnsignedInbound;

    private final boolean allowUnencryptedInbound;

    private final LongAdder receivedCount = new LongAdder(), receiveNanos = new LongAdder(), rejectedCount = new LongAdder();

    private final AtomicLong maxReceiveNanos = new AtomicLong();

    void configureReceiveLimit(int limit) {
        if (limit < 1 || limit > 64)
            throw new IllegalArgumentException("AS2接收并发须为1至64");
        receiveSlots = new Semaphore(limit);
    }

    public Map<String, Object> metrics() {
        long count = receivedCount.sum();
        return Map.of("as2.receiveCount", count, "as2.receiveRejected", rejectedCount.sum(), "as2.receiveAvgMs", count == 0 ? 0 : receiveNanos.sum() / count / 1000000.0, "as2.receiveMaxMs", maxReceiveNanos.get() / 1000000.0);
    }

    @Autowired
    public As2Runtime(PartnerConfigurationService partners, ObjectMapper json, As2Settings settings) {
        this(partners, json, settings.getDataDir(), settings.getKeystorePassword(), settings.isAllowEmptyCidr(), settings.isAllowUnsignedInbound(), settings.isAllowUnencryptedInbound());
        configureReceiveLimit(settings.getReceiveConcurrency());
        this.asyncMdnTimeoutMinutes = settings.getAsyncMdnTimeoutMinutes();
        this.defaultMaxInboundBytes = settings.getMaxInboundBytes();
        this.maxDecompressedBytes = settings.getMaxDecompressedBytes();
    }

    public As2Runtime(PartnerConfigurationService partners, ObjectMapper json, String directory, String password) {
        this(partners, json, directory, password, false, false, false);
    }

    As2Runtime(PartnerConfigurationService partners, ObjectMapper json, String directory, String password, boolean allowEmptyCidr, boolean allowUnsignedInbound, boolean allowUnencryptedInbound) {
        this.partners = partners;
        this.store = new As2FileStore(Path.of(directory), json);
        this.password = password;
        this.exchanges = PersistenceConfiguration.standaloneAs2ExchangeRepository(directory, json);
        this.allowEmptyCidr = allowEmptyCidr;
        this.allowUnsignedInbound = allowUnsignedInbound;
        this.allowUnencryptedInbound = allowUnencryptedInbound;
    }

    private void requirePassword() {
        if (password.length() < 16)
            throw new IllegalStateException("请先设置至少16位的 EDI_AS2_KEYSTORE_PASSWORD，并重启后端");
    }

    private Identity identity() throws Exception {
        Identity value = store.read("identity.json", Identity.class);
        if (value == null)
            throw new IllegalStateException("请先创建本方 AS2 身份和证书");
        return value;
    }

    private KeyStore keys(Identity identity) throws Exception {
        requirePassword();
        KeyStore ks = KeyStore.getInstance("PKCS12");
        ks.load(new ByteArrayInputStream(Base64.getDecoder().decode(identity.encryptedKeyStore())), password.toCharArray());
        return ks;
    }

    private X509Certificate certificate(Identity identity) throws Exception {
        return (X509Certificate) keys(identity).getCertificate("self");
    }

    private final ReentrantReadWriteLock policyLock = new ReentrantReadWriteLock();
    private final Object[] eventLocks = IntStream.range(0, 16).mapToObj(i -> new Object()).toArray();

    private static final class ConcurrentInboundException extends RuntimeException {
        ConcurrentInboundException(String message) { super(message); }
    }

    public SelfView self() throws Exception {
        policyLock.readLock().lock();
        try {
            Identity value = store.read("identity.json", Identity.class);
            if (value == null)
                return new SelfView(false, password.length() >= 16, null, null, null, null, null);
            var cert = certificate(value);
            return new SelfView(true, true, value.as2Id(), value.receiveUrl().substring(0, value.receiveUrl().length() - RECEIVE_PATH.length()), value.receiveUrl(), As2FileStore.hash(cert.getEncoded()), cert.getNotAfter().toInstant().toString());
        } finally {
            policyLock.readLock().unlock();
        }
    }

    public static String receiveUrlFromPublicBase(String publicBaseUrl) {
        URI uri;
        try {
            uri = URI.create(Objects.toString(publicBaseUrl, "").trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("对外访问地址无效，请填写 http(s)://域名或IP，可包含端口");
        }
        if (!Set.of("http", "https").contains(Objects.toString(uri.getScheme(), "").toLowerCase(Locale.ROOT)) || uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null || !(uri.getRawPath().isEmpty() || uri.getRawPath().equals("/")) || uri.getPort() == 0 || uri.getPort() > 65535 || uri.getRawAuthority().endsWith(":"))
            throw new IllegalArgumentException("对外访问地址只填写 http(s)://域名或IP及可选端口，不包含接口路径、账号、查询参数或片段");
        return uri.getScheme().toLowerCase(Locale.ROOT) + "://" + uri.getRawAuthority() + RECEIVE_PATH;
    }

    public SelfView updatePublicAddress(String publicBaseUrl) throws Exception {
        policyLock.writeLock().lock();
        try {
            String receiveUrl = receiveUrlFromPublicBase(publicBaseUrl);
            Identity current = identity();
            // Verify the existing identity can be read before writing.
            certificate(current);
            store.write("identity.json", new Identity(current.as2Id(), receiveUrl, current.encryptedKeyStore()));
            return self();
        } finally {
            policyLock.writeLock().unlock();
        }
    }

    public SelfView create(String id, String publicBaseUrl, byte[] imported, String importPassword) throws Exception {
        return create(id, publicBaseUrl, imported, importPassword, "RSA");
    }

    public SelfView create(String id, String publicBaseUrl, byte[] imported, String importPassword, String algorithm) throws Exception {
        policyLock.writeLock().lock();
        try {
            requirePassword();
            if (store.read("identity.json", Identity.class) != null)
                throw new IllegalStateException("本方身份已存在；如需更换证书请使用 /api/admin/as2/self/certificate/stage 零停机轮换流程");
            if (id == null || !id.matches("[!#-~]{1,128}"))
                throw new IllegalArgumentException("AS2 ID 需为不含空格、引号的 ASCII 字符");
            String receiveUrl = receiveUrlFromPublicBase(publicBaseUrl);
            StreamingAs2Channel.SelfKeyPair pair = parseOrGenerateSelfKeyPair(imported, importPassword, algorithm);
            KeyStore output = KeyStore.getInstance("PKCS12");
            output.load(null, password.toCharArray());
            output.setKeyEntry(ALIAS_SELF_ACTIVE, pair.privateKey(), password.toCharArray(), new Certificate[] { pair.certificate() });
            store.write("identity.json", new Identity(id, receiveUrl, encodeKeyStore(output)));
            return self();
        } finally {
            policyLock.writeLock().unlock();
        }
    }

    /**
     * 查询本方证书三槽位视图（ACTIVE / NEXT / PREVIOUS），供零停机轮换观测使用。
     */
    public SelfCertificatesView selfCertificates() throws Exception {
        policyLock.readLock().lock();
        try {
            SelfView active = self();
            Identity value = store.read("identity.json", Identity.class);
            if (value == null) {
                return new SelfCertificatesView(active, null, null);
            }
            KeyStore ks = keys(value);
            return new SelfCertificatesView(
                    active,
                    readCertSlot(ks, ALIAS_SELF_NEXT, "NEXT"),
                    readCertSlot(ks, ALIAS_SELF_PREVIOUS, "PREVIOUS"));
        } finally {
            policyLock.readLock().unlock();
        }
    }

    /**
     * 预置本方下一张证书（NEXT 槽位）。
     *
     * <p>预置后立即可作为入站解密回退密钥生效，便于先向交易伙伴下发新公钥，待伙伴切换后再激活。
     */
    public SelfCertificatesView stageSelfCertificate(byte[] imported, String importPassword, String algorithm) throws Exception {
        policyLock.writeLock().lock();
        try {
            Identity current = identity();
            KeyStore ks = keys(current);
            X509Certificate activeCert = (X509Certificate) ks.getCertificate(ALIAS_SELF_ACTIVE);
            StreamingAs2Channel.SelfKeyPair nextPair = parseOrGenerateSelfKeyPair(imported, importPassword, algorithm);
            String activeFp = activeCert == null ? "" : As2FileStore.hash(activeCert.getEncoded());
            String nextFp = As2FileStore.hash(nextPair.certificate().getEncoded());
            if (activeFp.equals(nextFp)) {
                throw new IllegalArgumentException("预置的新证书与当前 ACTIVE 证书指纹相同，无需重复轮换");
            }
            ks.setKeyEntry(ALIAS_SELF_NEXT, nextPair.privateKey(), password.toCharArray(), new Certificate[] { nextPair.certificate() });
            store.write("identity.json", new Identity(current.as2Id(), current.receiveUrl(), encodeKeyStore(ks)));
            log.info("Staged NEXT self AS2 certificate algorithm={} fingerprint={}", nextPair.privateKey().getAlgorithm(), nextFp);
            return selfCertificates();
        } finally {
            policyLock.writeLock().unlock();
        }
    }

    /**
     * 激活已预置的 NEXT 证书为 ACTIVE，并将原 ACTIVE 平滑降级至 PREVIOUS（保留入站解密兼容）。
     */
    public SelfCertificatesView activateStagedSelfCertificate() throws Exception {
        policyLock.writeLock().lock();
        try {
            Identity current = identity();
            KeyStore ks = keys(current);
            if (!ks.isKeyEntry(ALIAS_SELF_NEXT)) {
                throw new IllegalStateException("尚未预置 NEXT 证书，请先调用 stage 接口预置新证书");
            }
            PrivateKey nextKey = (PrivateKey) ks.getKey(ALIAS_SELF_NEXT, password.toCharArray());
            X509Certificate nextCert = (X509Certificate) ks.getCertificate(ALIAS_SELF_NEXT);
            if (nextKey == null || nextCert == null) {
                throw new IllegalStateException("NEXT 证书槽位损坏");
            }
            nextCert.checkValidity();
            verifySelfKeyPair(nextKey, nextCert);

            PrivateKey oldKey = (PrivateKey) ks.getKey(ALIAS_SELF_ACTIVE, password.toCharArray());
            X509Certificate oldCert = (X509Certificate) ks.getCertificate(ALIAS_SELF_ACTIVE);
            if (oldKey != null && oldCert != null) {
                ks.setKeyEntry(ALIAS_SELF_PREVIOUS, oldKey, password.toCharArray(), new Certificate[] { oldCert });
            }
            ks.setKeyEntry(ALIAS_SELF_ACTIVE, nextKey, password.toCharArray(), new Certificate[] { nextCert });
            ks.deleteEntry(ALIAS_SELF_NEXT);
            store.write("identity.json", new Identity(current.as2Id(), current.receiveUrl(), encodeKeyStore(ks)));
            log.info("Activated self AS2 certificate fingerprint={} (previous retained for inbound fallback)",
                    As2FileStore.hash(nextCert.getEncoded()));
            return selfCertificates();
        } finally {
            policyLock.writeLock().unlock();
        }
    }

    /**
     * 退役 PREVIOUS 槽位证书，确认全部交易伙伴已完成切换后收回旧私钥解密权限。
     */
    public SelfCertificatesView retirePreviousSelfCertificate() throws Exception {
        policyLock.writeLock().lock();
        try {
            Identity current = identity();
            KeyStore ks = keys(current);
            if (ks.containsAlias(ALIAS_SELF_PREVIOUS)) {
                ks.deleteEntry(ALIAS_SELF_PREVIOUS);
                store.write("identity.json", new Identity(current.as2Id(), current.receiveUrl(), encodeKeyStore(ks)));
                log.info("Retired PREVIOUS self AS2 certificate slot");
            }
            return selfCertificates();
        } finally {
            policyLock.writeLock().unlock();
        }
    }

    public byte[] publicCertificate() throws Exception {
        return publicCertificate("active");
    }

    public byte[] publicCertificate(String slot) throws Exception {
        policyLock.readLock().lock();
        try {
            String normalized = Objects.toString(slot, "active").trim().toLowerCase(Locale.ROOT);
            String alias = switch (normalized) {
                case "active", "self" -> ALIAS_SELF_ACTIVE;
                case "next" -> ALIAS_SELF_NEXT;
                case "previous" -> ALIAS_SELF_PREVIOUS;
                default -> throw new IllegalArgumentException("不支持的证书槽位: " + slot);
            };
            X509Certificate cert = (X509Certificate) keys(identity()).getCertificate(alias);
            if (cert == null) {
                throw new IllegalStateException("本方证书槽位 " + normalized.toUpperCase(Locale.ROOT) + " 尚未配置");
            }
            return ("-----BEGIN CERTIFICATE-----\n"
                    + Base64.getMimeEncoder(64, new byte[] { 10 }).encodeToString(cert.getEncoded())
                    + "\n-----END CERTIFICATE-----\n").getBytes(StandardCharsets.US_ASCII);
        } finally {
            policyLock.readLock().unlock();
        }
    }

    private StreamingAs2Channel.SelfKeyPair parseOrGenerateSelfKeyPair(byte[] imported, String importPassword, String algorithm)
            throws Exception {
        PrivateKey key;
        X509Certificate cert;
        if (imported != null && imported.length > 0) {
            if (imported.length > 65536)
                throw new IllegalArgumentException("PKCS12 文件不能超过64KB");
            try {
                KeyStore input = KeyStore.getInstance("PKCS12");
                char[] unlock = Objects.toString(importPassword, "").toCharArray();
                input.load(new ByteArrayInputStream(imported), unlock);
                List<String> aliases = Collections.list(input.aliases()).stream().filter(a -> {
                    try {
                        return input.isKeyEntry(a);
                    } catch (Exception e) {
                        return false;
                    }
                }).toList();
                if (aliases.size() != 1)
                    throw new IllegalArgumentException("PKCS12 必须包含唯一的私钥和对应证书");
                key = (PrivateKey) input.getKey(aliases.get(0), unlock);
                cert = (X509Certificate) input.getCertificate(aliases.get(0));
            } catch (IllegalArgumentException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalArgumentException("无法导入 PKCS12，请检查文件、密码及唯一私钥条目");
            }
        } else {
            String normalizedAlg = (algorithm == null || algorithm.isBlank())
                    ? "RSA"
                    : algorithm.trim().toUpperCase(Locale.ROOT);
            if (!"RSA".equals(normalizedAlg)) {
                // Fail-Closed：phase2-lib 6.2.0 签名算法枚举固定为 SHA*WITHRSA 且 CMS 加密/解密仅支持 RSA KeyTrans
                throw new IllegalArgumentException("当前 AS2 单证书传输实现（phase2-lib 6.2）仅支持 RSA（自动生成 RSA-3072），暂不支持 " + normalizedAlg);
            }
            KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
            gen.initialize(3072);
            KeyPair pair = gen.generateKeyPair();
            key = pair.getPrivate();
            // AS2 ID 不写入 DN，避免合法 AS2 ID 中的 DN 元字符破坏证书签发。
            X500Name name = new X500Name("CN=AI EDI AS2 Self");
            var builder = new JcaX509v3CertificateBuilder(
                    name,
                    new BigInteger(128, new SecureRandom()).add(BigInteger.ONE),
                    Date.from(Instant.now().minusSeconds(300)),
                    Date.from(Instant.now().plusSeconds(365L * 86400)),
                    name,
                    pair.getPublic());
            cert = new JcaX509CertificateConverter()
                    .getCertificate(builder.build(new JcaContentSignerBuilder("SHA256withRSA").build(key)));
        }
        if (key == null || cert == null) {
            throw new IllegalArgumentException("缺少有效的私钥或 X.509 证书");
        }
        cert.checkValidity();
        verifySelfKeyPair(key, cert);
        return new StreamingAs2Channel.SelfKeyPair(key, cert);
    }

    private static void verifySelfKeyPair(PrivateKey key, X509Certificate cert) throws GeneralSecurityException {
        if (!"RSA".equalsIgnoreCase(key.getAlgorithm())) {
            throw new IllegalArgumentException("当前 AS2 单证书传输实现（phase2-lib 6.2）仅支持 RSA 私钥（>=2048位）");
        }
        if (!(cert.getPublicKey() instanceof RSAPublicKey rsa) || rsa.getModulus().bitLength() < 2048) {
            throw new IllegalArgumentException("本方 RSA 证书密钥长度不能低于 2048 位");
        }
        String sigAlgUpper = Objects.toString(cert.getSigAlgName(), "").toUpperCase(Locale.ROOT);
        if (sigAlgUpper.contains("MD2") || sigAlgUpper.contains("MD5")
                || sigAlgUpper.contains("SHA1") || sigAlgUpper.contains("SHA-1")) {
            throw new IllegalArgumentException("拒绝导入弱摘要算法（MD2/MD5/SHA-1）签发的证书: " + cert.getSigAlgName());
        }
        Signature proof = Signature.getInstance("SHA256withRSA");
        byte[] challenge = new byte[32];
        new SecureRandom().nextBytes(challenge);
        proof.initSign(key);
        proof.update(challenge);
        byte[] signature = proof.sign();
        proof.initVerify(cert);
        proof.update(challenge);
        if (!proof.verify(signature)) {
            throw new IllegalArgumentException("私钥与证书不匹配");
        }
    }

    private String encodeKeyStore(KeyStore ks) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ks.store(bytes, password.toCharArray());
        return Base64.getEncoder().encodeToString(bytes.toByteArray());
    }

    private SelfCertSlot readCertSlot(KeyStore ks, String alias, String slotLabel) throws Exception {
        if (!ks.containsAlias(alias) || !ks.isKeyEntry(alias)) {
            return null;
        }
        PrivateKey key = (PrivateKey) ks.getKey(alias, password.toCharArray());
        X509Certificate cert = (X509Certificate) ks.getCertificate(alias);
        if (key == null || cert == null) {
            return null;
        }
        boolean valid = true;
        try {
            cert.checkValidity();
        } catch (Exception ex) {
            valid = false;
        }
        return new SelfCertSlot(
                slotLabel,
                key.getAlgorithm(),
                As2FileStore.hash(cert.getEncoded()),
                cert.getNotAfter().toInstant().toString(),
                valid);
    }

    private List<StreamingAs2Channel.SelfKeyPair> fallbackSelfKeyPairs(KeyStore ks) {
        List<StreamingAs2Channel.SelfKeyPair> fallbacks = new ArrayList<>();
        for (String alias : List.of(ALIAS_SELF_NEXT, ALIAS_SELF_PREVIOUS)) {
            try {
                if (!ks.containsAlias(alias) || !ks.isKeyEntry(alias)) {
                    continue;
                }
                PrivateKey key = (PrivateKey) ks.getKey(alias, password.toCharArray());
                X509Certificate cert = (X509Certificate) ks.getCertificate(alias);
                if (key == null || cert == null) {
                    continue;
                }
                cert.checkValidity();
                fallbacks.add(new StreamingAs2Channel.SelfKeyPair(key, cert));
            } catch (Exception ex) {
                // 已过期或损坏的历史槽位证书不阻断当前 ACTIVE 通道运行，仅跳过回退解密
                log.debug("Skipping fallback self certificate slot {}: {}", alias, ex.getMessage());
            }
        }
        return fallbacks;
    }

    private Policy rawPolicy(String code) throws Exception {
        partners.get(code);
        policyLock.readLock().lock();
        try {
            return store.read("policies/" + code + ".json", Policy.class);
        } finally {
            policyLock.readLock().unlock();
        }
    }

    public Policy policy(String code) throws Exception {
        Policy p = rawPolicy(code);
        if (p == null) return null;
        return new Policy(
                p.compressBeforeSigning(), p.sendSigned(), p.sendEncrypted(),
                p.requireSigned(), p.requireEncrypted(), p.certificateFingerprint(),
                p.allowedCidrs(), p.allowedAsyncMdnUrls(), p.maxInboundBytes(),
                p.outboundHttpAuth() == null ? null : p.outboundHttpAuth().redacted(),
                p.inboundHttpAuth() == null ? null : p.inboundHttpAuth().redacted());
    }

    private static final Set<String> ALLOWED_HTTP_AUTH_TYPES = Set.of("NONE", "BASIC", "BEARER");
    private static final Set<String> SENSITIVE_ARCHIVE_HEADERS = Set.of("authorization", "proxy-authorization", "cookie", "set-cookie");

    private static Map<String, List<String>> sanitizeArchiveHeaders(Map<String, List<String>> headers) {
        if (headers == null || headers.isEmpty()) {
            return Map.of();
        }
        Map<String, List<String>> cleaned = new LinkedHashMap<>();
        headers.forEach((k, v) -> {
            if (k != null && !SENSITIVE_ARCHIVE_HEADERS.contains(k.toLowerCase(Locale.ROOT))) {
                cleaned.put(k, v == null ? List.of() : List.copyOf(v));
            }
        });
        return cleaned;
    }

    private HttpAuth protectAuth(HttpAuth incoming, HttpAuth existing) {
        HttpAuth norm = incoming == null ? new HttpAuth("NONE", "", "") : incoming.normalized();
        if (!ALLOWED_HTTP_AUTH_TYPES.contains(norm.type())) {
            throw new IllegalArgumentException("不支持的 HTTP 鉴权类型: " + norm.type());
        }
        if ("NONE".equals(norm.type())) {
            return new HttpAuth("NONE", "", "");
        }
        String raw = norm.secret();
        if ((raw == null || raw.isBlank() || "[REDACTED]".equals(raw))) {
            if (existing != null && existing.secret() != null && !existing.secret().isBlank()) {
                String kept = vault == null ? existing.secret() : vault.reencryptIfNeeded(existing.secret());
                return new HttpAuth(norm.type(), norm.username(), kept);
            }
            throw new IllegalArgumentException("启用 HTTP 鉴权时必须填写有效凭据");
        }
        if (vault == null) {
            throw new IllegalStateException("未配置主密钥（EDI_CREDENTIAL_MASTER_KEY 或 EDI_AS2_KEYSTORE_PASSWORD），禁止明文保存 HTTP 凭据");
        }
        return new HttpAuth(norm.type(), norm.username(), vault.seal(raw));
    }

    private String unprotectSecret(String stored) {
        if (stored == null || stored.isBlank()) return "";
        if (vault == null) {
            throw new IllegalStateException("未配置密钥库密码，无法解密伙伴 HTTP 凭据");
        }
        return vault.open(stored);
    }

    private void verifyInboundHttpAuth(Policy p, Map<String, List<String>> headers) {
        if (p == null || p.inboundHttpAuth() == null || "NONE".equals(p.inboundHttpAuth().type())) return;
        HttpAuth auth = p.inboundHttpAuth();
        String expectedSecret = unprotectSecret(auth.secret());
        // Fail-Closed：启用入站 HTTP 鉴权但密文为空时拒绝放行
        if (expectedSecret.isBlank()) {
            throw new SecurityException("入站 HTTP 鉴权未通过");
        }
        String headerVal = headers.entrySet().stream()
                .filter(e -> e.getKey().equalsIgnoreCase("Authorization"))
                .flatMap(e -> e.getValue().stream())
                .findFirst().orElse("");
        String expectedHeader = switch (auth.type()) {
            case "BEARER" -> "Bearer " + expectedSecret;
            case "BASIC" -> "Basic " + Base64.getEncoder().encodeToString(
                    (auth.username() + ":" + expectedSecret).getBytes(StandardCharsets.UTF_8));
            default -> "";
        };
        if (expectedHeader.isEmpty() || !java.security.MessageDigest.isEqual(
                headerVal.getBytes(StandardCharsets.UTF_8),
                expectedHeader.getBytes(StandardCharsets.UTF_8))) {
            throw new SecurityException("入站 HTTP 鉴权未通过");
        }
    }

    private String outboundAuthorizationHeader(Policy p) {
        if (p == null || p.outboundHttpAuth() == null || "NONE".equals(p.outboundHttpAuth().type())) return null;
        HttpAuth auth = p.outboundHttpAuth();
        String secret = unprotectSecret(auth.secret());
        if (secret.isBlank()) return null;
        return switch (auth.type()) {
            case "BEARER" -> "Bearer " + secret;
            case "BASIC" -> "Basic " + Base64.getEncoder().encodeToString(
                    (auth.username() + ":" + secret).getBytes(StandardCharsets.UTF_8));
            default -> null;
        };
    }

    public Policy savePolicy(String code, Policy p) throws Exception {
        partners.get(code);
        if (p == null || p.compressBeforeSigning() == null || p.sendSigned() == null || p.sendEncrypted() == null || p.requireSigned() == null || p.requireEncrypted() == null || p.allowedCidrs() == null)
            throw new IllegalArgumentException("压缩顺序、收发安全策略和白名单必须明确提供");
        if (p.allowedCidrs().size() > 64)
            throw new IllegalArgumentException("白名单最多64条");
        if (!allowEmptyCidr && p.allowedCidrs().isEmpty())
            throw new IllegalArgumentException("接收白名单不能为空，请填写伙伴来源 IP 或 CIDR");
        if (!allowUnsignedInbound && !p.requireSigned())
            throw new IllegalArgumentException("当前安全策略禁止关闭入站验签");
        if (!allowUnencryptedInbound && !p.requireEncrypted())
            throw new IllegalArgumentException("当前安全策略禁止关闭入站解密");
        for (String cidr : p.allowedCidrs()) matchesCidr("127.0.0.1", cidr);
        As2CallbackUrlPolicy.validateAllowlistEntries(p.allowedAsyncMdnUrls());
        if (p.maxInboundBytes() != null && (p.maxInboundBytes() < 1024 || p.maxInboundBytes() > 2L * 1024 * 1024 * 1024))
            throw new IllegalArgumentException("伙伴入站字节上限须在 1KiB 至 2GiB 之间");
        if (partners.certificates(code).stream().noneMatch(c -> c.getStatus() == EdiEnum.CertStatus.ACTIVE && Objects.equals(c.getFingerprintSha256(), p.certificateFingerprint())))
            throw new IllegalArgumentException("请选择一张 ACTIVE 伙伴公钥证书");
        policyLock.writeLock().lock();
        try {
            Policy prev = store.read("policies/" + code + ".json", Policy.class);
            Policy toStore = new Policy(
                    p.compressBeforeSigning(), p.sendSigned(), p.sendEncrypted(),
                    p.requireSigned(), p.requireEncrypted(), p.certificateFingerprint(),
                    p.allowedCidrs(), p.allowedAsyncMdnUrls(), p.maxInboundBytes(),
                    protectAuth(p.outboundHttpAuth(), prev == null ? null : prev.outboundHttpAuth()),
                    protectAuth(p.inboundHttpAuth(), prev == null ? null : prev.inboundHttpAuth()));
            store.write("policies/" + code + ".json", toStore);
            return policy(code);
        } finally {
            policyLock.writeLock().unlock();
        }
    }

    static boolean matchesCidr(String address, String cidr) throws Exception {
        String[] parts = Objects.toString(cidr, "").split("/", -1);
        if (parts.length > 2 || !(parts[0].contains(":") ? parts[0].matches("[0-9a-fA-F:]+") : parts[0].matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")) || (parts.length == 2 && !parts[1].matches("[0-9]{1,3}")))
            throw new IllegalArgumentException("白名单须为 IP 地址或 CIDR，不能填写域名");
        byte[] network = InetAddress.getByName(parts[0]).getAddress(), ip = InetAddress.getByName(address).getAddress();
        int bits = parts.length == 1 ? network.length * 8 : Integer.parseInt(parts[1]);
        if (bits < 0 || bits > network.length * 8)
            throw new IllegalArgumentException("CIDR 掩码无效");
        if (network.length != ip.length)
            return false;
        for (int i = 0; i < bits; i++) if (((network[i / 8] ^ ip[i / 8]) & (1 << (7 - i % 8))) != 0)
            return false;
        return true;
    }

    private StreamingAs2Channel streamingChannel(PartnerEntity partner) throws Exception {
        return streamingChannel(partner, true);
    }

    private StreamingAs2Channel streamingChannel(PartnerEntity partner, boolean includeOutboundAuth) throws Exception {
        if (!partner.isEnabled())
            throw new IllegalStateException("请先启用伙伴配置");
        EdiEnum.MdnMode mdnMode = partner.getMdnMode() == null ? EdiEnum.MdnMode.SYNC : partner.getMdnMode();
        var self = identity();
        if (!self.as2Id().equals(partner.getSelfAs2Id()))
            throw new IllegalStateException("伙伴配置的本方 AS2 ID 与本方身份不一致");
        // 运行时通道必须读取未脱敏策略，避免 outboundHttpAuth 的 [REDACTED] 触发凭据解密失败
        var p = rawPolicy(partner.getPartnerCode());
        if (p == null)
            throw new IllegalStateException("请先保存伙伴通信策略并选择公钥证书");
        var certs = partners.certificates(partner.getPartnerCode());
        var selected = certs.stream()
                .filter(c -> c.getStatus() == EdiEnum.CertStatus.ACTIVE && Objects.equals(c.getFingerprintSha256(), p.certificateFingerprint()))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("所选伙伴证书不再处于 ACTIVE 状态"));
        var cf = CertificateFactory.getInstance("X.509");
        var peer = (X509Certificate) cf.generateCertificate(new ByteArrayInputStream(selected.getCertPem().getBytes(StandardCharsets.US_ASCII)));
        List<X509Certificate> verifyCerts = new ArrayList<>();
        verifyCerts.add(peer);
        for (var c : certs) {
            if ((c.getStatus() == EdiEnum.CertStatus.ACTIVE || c.getStatus() == EdiEnum.CertStatus.PARALLEL)
                    && c.getCertPem() != null && !c.getCertPem().isBlank()) {
                try {
                    X509Certificate parsed = (X509Certificate) cf.generateCertificate(
                            new ByteArrayInputStream(c.getCertPem().getBytes(StandardCharsets.US_ASCII)));
                    parsed.checkValidity();
                    if (!verifyCerts.contains(parsed)) {
                        verifyCerts.add(parsed);
                    }
                } catch (Exception ignored) {
                }
            }
        }
        String publicBase = self.receiveUrl().endsWith(RECEIVE_PATH)
                ? self.receiveUrl().substring(0, self.receiveUrl().length() - RECEIVE_PATH.length())
                : "";
        String asyncMdnCallbackUrl = mdnMode == EdiEnum.MdnMode.ASYNC
                ? (publicBase.isBlank() ? "" : publicBase + MDN_PATH)
                : null;
        if (mdnMode == EdiEnum.MdnMode.ASYNC && asyncMdnRepo == null) {
            throw new IllegalStateException("异步MDN仓储未挂载，禁止发起异步MDN发送");
        }
        long inboundCap = effectiveMaxInboundBytes(p);
        var keys = keys(self);
        List<StreamingAs2Channel.SelfKeyPair> fallbackSelfKeys = fallbackSelfKeyPairs(keys);
        return new StreamingAs2Channel(new StreamingAs2Channel.Settings(
                self.as2Id(),
                partner.getAs2Id(),
                (PrivateKey) keys.getKey(ALIAS_SELF_ACTIVE, password.toCharArray()),
                (X509Certificate) keys.getCertificate(ALIAS_SELF_ACTIVE),
                peer,
                verifyCerts,
                partner.getSignAlgorithm(),
                partner.getEncryptAlgorithm(),
                partner.isCompress(),
                p.compressBeforeSigning(),
                p.sendSigned(),
                p.sendEncrypted(),
                p.requireSigned() || !allowUnsignedInbound,
                p.requireEncrypted() || !allowUnencryptedInbound,
                mdnMode,
                partner.isMdnSigned(),
                asyncMdnCallbackUrl,
                partner.getConnectTimeoutMs(),
                partner.getReadTimeoutMs(),
                inboundCap,
                maxDecompressedBytes,
                includeOutboundAuth ? outboundAuthorizationHeader(p) : null,
                fallbackSelfKeys));
    }

    private long effectiveMaxInboundBytes(Policy p) {
        if (p != null && p.maxInboundBytes() != null && p.maxInboundBytes() > 0) {
            return p.maxInboundBytes();
        }
        return defaultMaxInboundBytes;
    }

    public long resolveMaxInboundBytes(Map<String, List<String>> headers) {
        try {
            String from = singleHeader(headers, "AS2-From");
            String to = singleHeader(headers, "AS2-To");
            PartnerEntity matched = resolveFreshPartnerByAs2Ids(from, to, false);
            if (matched != null) {
                return effectiveMaxInboundBytes(rawPolicy(matched.getPartnerCode()));
            }
        } catch (Exception ignored) {
        }
        return defaultMaxInboundBytes;
    }

    public long maxDecompressedBytes() {
        return maxDecompressedBytes;
    }

    public X12TestMessageGenerator.Sample testMessage(String code, X12TestMessageGenerator.Direction direction) {
        return X12TestMessageGenerator.generate(partners.get(code), direction);
    }

    public Map<String, Object> readiness(String code) {
        try {
            var partner = partners.get(code);
            streamingChannel(partner);
            return Map.of("ready", true, "message", "本地配置检查通过；需交换证书并双向发送文件验证通信", "as2Url", partner.getAs2Url());
        } catch (Exception e) {
            return Map.of("ready", false, "message", safeMessage(e));
        }
    }

    private String safeMessage(Exception e) {
        return e instanceof IllegalArgumentException || e instanceof IllegalStateException ? Objects.toString(e.getMessage(), "配置无效") : "证书、密钥或存储检查失败，请检查后端配置";
    }

    private String receivedKey(String code, String messageId) {
        return As2FileStore.hash((code + "\n" + messageId).getBytes(StandardCharsets.UTF_8));
    }

    private volatile com.yt.ai.domain.platform.adapter.repository.IP1PlatformRepository platformRepo;

    @Autowired(required = false)
    public void attachPlatformRepository(
            com.yt.ai.domain.platform.adapter.repository.IP1PlatformRepository platformRepo) {
        this.platformRepo = platformRepo;
    }

    private boolean checkAndAcquireInboundDedup(String code, String messageId, String key, String hash) {
        var repo = this.platformRepo;
        if (repo == null) return false;
        long now = System.currentTimeMillis();
        var existing = repo.findAs2Inbound(code, messageId);
        if (existing.isPresent()) {
            return handleExistingDedup(existing.get(), hash, now);
        }
        if (!repo.tryAcquireAs2Inbound(new com.yt.ai.domain.platform.adapter.repository.IP1PlatformRepository.As2DedupRecord(
                code, messageId, key, hash, "PROCESSING", "", now, now))) {
            var raced = repo.findAs2Inbound(code, messageId);
            if (raced.isPresent()) {
                return handleExistingDedup(raced.get(), hash, now);
            }
        }
        return false;
    }

    private boolean handleExistingDedup(
            com.yt.ai.domain.platform.adapter.repository.IP1PlatformRepository.As2DedupRecord rec,
            String hash,
            long now) {
        if (!rec.payloadHash().equals(hash)) {
            throw new IllegalArgumentException("相同 Message-ID 的内容不同");
        }
        if ("COMPLETED".equals(rec.status())) {
            return true;
        }
        if ("PROCESSING".equals(rec.status()) && now - rec.updatedAt() < 120_000L) {
            throw new ConcurrentInboundException("相同报文正由其他节点处理；返回HTTP 503，可稍后重试");
        }
        return false;
    }

    private void completeInboundDedup(String code, String messageId, String blobKey) {
        var repo = this.platformRepo;
        if (repo != null) {
            repo.completeAs2Inbound(code, messageId, "COMPLETED", blobKey, System.currentTimeMillis());
        }
    }

    private boolean saveReceived(String code, SynchronousAs2Channel.Received r) throws Exception {
        String key = receivedKey(code, r.messageId()), file = "inbox/" + key + ".json";
        String hash = As2FileStore.hash(r.payload());
        if (checkAndAcquireInboundDedup(code, r.messageId(), key, hash)) {
            return true;
        }
        var old = store.read(file, StoredPayload.class);
        if (old != null && !old.hash().equals(hash))
            throw new IllegalArgumentException("相同 Message-ID 的内容不同");
        if (old == null)
            store.write(file, new StoredPayload(r.messageId(), hash, r.payload(), r.signed(), r.encrypted()));
        store.write("metadata/" + key + ".json", classify(r.payload()));
        // Deterministic event identity also repairs a crash between payload and event writes.
        if (store.read("events/" + key + ".json", Event.class) == null)
            event(code, "IN", r.messageId(), "RECEIVED", "已验证签名/解密并持久化；850由订单队列处理，997按X12配置处理", hash, r.payload().length, key);
        if (x12 != null)
            x12.inbound(code, key, r.payload());
        completeInboundDedup(code, r.messageId(), file);
        return old != null;
    }

    public SynchronousAs2Channel.HttpReply receive(Map<String, List<String>> headers, byte[] wire, String remote) throws Exception {
        Path temp = Files.createTempFile("as2-inline-", ".wire");
        try {
            Files.write(temp, wire == null ? new byte[0] : wire);
            return receiveStream(headers, temp, remote);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    public SynchronousAs2Channel.HttpReply receiveStream(Map<String, List<String>> headers, Path wireFile, String remote) throws Exception {
        int wireBytes = (int) Math.min(Integer.MAX_VALUE, Files.exists(wireFile) ? Files.size(wireFile) : 0L);
        if (!receiveSlots.tryAcquire()) {
            rejectedCount.increment();
            recordReceiveFailure(headers, "RECEIVE_REJECTED", "接收并发已达上限；返回HTTP 503，可稍后重试", wireBytes);
            return new SynchronousAs2Channel.HttpReply(503, Map.of("Retry-After", List.of("2")), new byte[0]);
        }
        String owner = UUID.randomUUID().toString();
        boolean claimed = false;
        long start = System.nanoTime();
        try {
            String key = singleHeader(headers, "AS2-From") + "\n" + singleHeader(headers, "Message-ID");
            if (orderQueue != null) {
                claimed = orderQueue.acquireReceive(As2FileStore.hash(key.getBytes(StandardCharsets.UTF_8)), owner, 120000);
                if (!claimed) {
                    rejectedCount.increment();
                    recordReceiveFailure(headers, "RECEIVE_REJECTED", "相同报文正在处理；返回HTTP 503，可稍后重试", wireBytes);
                    return new SynchronousAs2Channel.HttpReply(503, Map.of("Retry-After", List.of("2")), new byte[0]);
                }
            }
            synchronized (receiveLocks[Math.floorMod(key.hashCode(), receiveLocks.length)]) {
                return receiveAcceptedStream(headers, wireFile, wireBytes, remote);
            }
        } catch (ConcurrentInboundException busy) {
            rejectedCount.increment();
            recordReceiveFailure(headers, "RECEIVE_REJECTED", busy.getMessage(), wireBytes);
            return new SynchronousAs2Channel.HttpReply(503, Map.of("Retry-After", List.of("2")), new byte[0]);
        } catch (BoundedInputStream.PayloadTooLargeException tooLarge) {
            rejectedCount.increment();
            recordReceiveFailure(headers, "RECEIVE_REJECTED", "AS2报文或解压后内容超出安全大小上限；已流式熔断拦截", wireBytes);
            if (exceptionHub != null) {
                try {
                    String partnerCode = resolvePartnerCode(headers);
                    exceptionHub.recordFailure(partnerCode, "AS2", "AS2_RX", UUID.randomUUID().toString(), "", "AS2_PAYLOAD_TOO_LARGE", tooLarge.getMessage());
                } catch (Exception ignored) {}
            }
            return new SynchronousAs2Channel.HttpReply(413, Map.of(), new byte[0]);
        } catch (Exception e) {
            log.warn("EDI_FAILURE stage=as2-receive attempt={} evidence={}", owner, TechnicalFailure.capture(e));
            recordReceiveFailure(headers, "RECEIVE_FAILED", e instanceof SecurityException ? "来源IP或回调地址未通过安全白名单校验" : "接收失败：身份、协议配置或持久化异常，请核对服务日志", wireBytes);
            throw e;
        } finally {
            try {
                long elapsed = System.nanoTime() - start;
                receivedCount.increment();
                receiveNanos.add(elapsed);
                maxReceiveNanos.accumulateAndGet(elapsed, Math::max);
                if (claimed)
                    orderQueue.releaseSlots(owner);
            } finally {
                // Local admission must recover even when database cleanup fails.
                receiveSlots.release();
            }
        }
    }

    private boolean saveReceivedStream(String code, StreamingAs2Channel.StreamReceived r) throws Exception {
        if (r.payloadBytes() <= SynchronousAs2Channel.MAX_BYTES) {
            byte[] payload = Files.readAllBytes(r.payloadFile());
            return saveReceived(code, new SynchronousAs2Channel.Received(r.messageId(), payload, r.signed(), r.encrypted()));
        }
        String key = receivedKey(code, r.messageId());
        String file = "inbox/" + key + ".json";
        String hash = sha256File(r.payloadFile());
        if (checkAndAcquireInboundDedup(code, r.messageId(), key, hash)) {
            return true;
        }
        var old = store.read(file, StoredPayload.class);
        if (old != null && !old.hash().equals(hash)) {
            throw new IllegalArgumentException("相同 Message-ID 的内容不同");
        }
        byte[] headSample;
        try (InputStream in = Files.newInputStream(r.payloadFile())) {
            headSample = in.readNBytes(65536);
        }
        if (old == null) {
            store.writeLargeInbound(key, r.payloadFile());
            store.write(file, new StoredPayload(r.messageId(), hash, new byte[0], r.signed(), r.encrypted()));
        }
        if (x12 != null) {
            // 置于 old==null 之外，确保写入 inbox 后崩溃重试时仍能幂等补登 997 任务；大文件仅传 64KiB 头部样本
            x12.inbound(code, key, headSample);
        }
        store.write("metadata/" + key + ".json", classify(headSample));
        int reportedBytes = (int) Math.min(Integer.MAX_VALUE, r.payloadBytes());
        if (store.read("events/" + key + ".json", Event.class) == null) {
            event(code, "IN", r.messageId(), "RECEIVED", "大文件流式验签/解密并落盘完成（" + r.payloadBytes() + " bytes）", hash, reportedBytes, key);
        }
        completeInboundDedup(code, r.messageId(), file);
        return old != null;
    }

    private static String sha256File(Path path) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[8192];
        try (InputStream in = Files.newInputStream(path)) {
            int n;
            while ((n = in.read(buf)) > 0) {
                digest.update(buf, 0, n);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private String resolvePartnerCode(Map<String, List<String>> headers) {
        try {
            String from = singleHeader(headers, "AS2-From");
            String to = singleHeader(headers, "AS2-To");
            var m = partners.list().stream()
                    .filter(p -> Objects.equals(p.getAs2Id(), from) && Objects.equals(p.getSelfAs2Id(), to))
                    .toList();
            return m.size() == 1 ? m.get(0).getPartnerCode() : "_UNMATCHED";
        } catch (Exception ignored) {
            return "_UNMATCHED";
        }
    }

    private static List<PartnerEntity> filterByAs2Ids(List<PartnerEntity> list, String from, String to) {
        if (list == null || list.isEmpty()) {
            return List.of();
        }
        return list.stream()
                .filter(p -> Objects.equals(p.getAs2Id(), from) && Objects.equals(p.getSelfAs2Id(), to))
                .toList();
    }

    private PartnerEntity resolveFreshPartnerByAs2Ids(String from, String to, boolean strict) {
        var matching = filterByAs2Ids(partners.list(), from, to);
        if (matching.size() != 1) {
            List<PartnerEntity> refreshed = partners.refreshListOnMiss();
            if (refreshed != null && !refreshed.isEmpty()) {
                matching = filterByAs2Ids(refreshed, from, to);
            }
        }
        if (matching.size() != 1) {
            if (strict) {
                throw new IllegalArgumentException("未知 AS2 身份组合");
            }
            return null;
        }
        try {
            PartnerEntity fresh = partners.get(matching.get(0).getPartnerCode());
            if (fresh == null || !Objects.equals(fresh.getAs2Id(), from) || !Objects.equals(fresh.getSelfAs2Id(), to)) {
                if (strict) {
                    throw new IllegalArgumentException("未知 AS2 身份组合");
                }
                return null;
            }
            return fresh;
        } catch (NoSuchElementException missing) {
            if (strict) {
                throw new IllegalArgumentException("未知 AS2 身份组合");
            }
            return null;
        }
    }

    private record InboundAuthResult(PartnerEntity partner, Policy policy, SynchronousAs2Channel.HttpReply rejection) {}

    private boolean isCidrAllowed(Policy policy, String remote) throws Exception {
        if (allowEmptyCidr && policy.allowedCidrs().isEmpty()) {
            return true;
        }
        for (String cidr : policy.allowedCidrs()) {
            if (matchesCidr(remote, cidr)) {
                return true;
            }
        }
        return false;
    }

    private InboundAuthResult authorizeInbound(
            boolean strictIdentity, String labelPrefix, Map<String, List<String>> headers, int wireLength, String remote) throws Exception {
        String from;
        String to;
        try {
            from = singleHeader(headers, "AS2-From");
            to = singleHeader(headers, "AS2-To");
        } catch (IllegalArgumentException missingHeaders) {
            if (strictIdentity) {
                throw missingHeaders;
            }
            recordReceiveFailure(headers, "RECEIVE_REJECTED", labelPrefix + "请求头缺失AS2身份", wireLength);
            return new InboundAuthResult(null, null, new SynchronousAs2Channel.HttpReply(400, Map.of(), new byte[0]));
        }
        var partner = resolveFreshPartnerByAs2Ids(from, to, strictIdentity);
        if (partner == null) {
            recordReceiveFailure(headers, "RECEIVE_REJECTED", labelPrefix + "身份组合未知", wireLength);
            return new InboundAuthResult(null, null, new SynchronousAs2Channel.HttpReply(403, Map.of(), new byte[0]));
        }
        if (!partner.isEnabled()) {
            return new InboundAuthResult(null, null, new SynchronousAs2Channel.HttpReply(403, Map.of(), new byte[0]));
        }
        String code = partner.getPartnerCode();
        Policy policy = rawPolicy(code);
        if (policy == null) {
            return new InboundAuthResult(null, null, new SynchronousAs2Channel.HttpReply(403, Map.of(), new byte[0]));
        }
        if (!isCidrAllowed(policy, remote)) {
            recordReceiveFailure(headers, "RECEIVE_REJECTED", labelPrefix + "来源IP不在伙伴白名单中", wireLength);
            if (exceptionHub != null) {
                exceptionHub.recordFailure(code, "AS2", "AS2_RX", UUID.randomUUID().toString(), "", "AS2_IP_DENIED", labelPrefix + "来源IP未命中白名单: " + remote);
            }
            return new InboundAuthResult(null, null, new SynchronousAs2Channel.HttpReply(403, Map.of(), new byte[0]));
        }
        try {
            verifyInboundHttpAuth(policy, headers);
        } catch (SecurityException authFailed) {
            recordReceiveFailure(headers, "RECEIVE_REJECTED", authFailed.getMessage(), wireLength);
            if (exceptionHub != null) {
                exceptionHub.recordFailure(code, "AS2", "AS2_RX", UUID.randomUUID().toString(), "", "AS2_AUTH_FAILED", authFailed.getMessage());
            }
            return new InboundAuthResult(null, null, new SynchronousAs2Channel.HttpReply(401, Map.of(), new byte[0]));
        } catch (IllegalStateException vaultError) {
            // 凭据解密或密钥库配置异常时 Fail-Closed 并记录审计，对外返回不透传内部信息的 503
            recordReceiveFailure(headers, "RECEIVE_FAILED", labelPrefix + "入站鉴权配置异常", wireLength);
            if (exceptionHub != null) {
                exceptionHub.recordFailure(code, "AS2", "AS2_RX", UUID.randomUUID().toString(), "", "AS2_AUTH_CONFIG_ERROR", vaultError.getMessage());
            }
            return new InboundAuthResult(null, null, new SynchronousAs2Channel.HttpReply(503, Map.of(), new byte[0]));
        }
        return new InboundAuthResult(partner, policy, null);
    }

    private SynchronousAs2Channel.HttpReply receiveAcceptedStream(
            Map<String, List<String>> headers, Path wireFile, int wireLength, String remote) throws Exception {
        InboundAuthResult auth = authorizeInbound(true, "AS2入站", headers, wireLength, remote);
        if (auth.rejection() != null) {
            return auth.rejection();
        }
        var partner = auth.partner();
        var policy = auth.policy();
        final StreamingAs2Channel channel;
        try {
            // 入站接收不解密出站 HTTP 凭据，防止出站凭据故障误伤入站接收；且必须在 CIDR 与入站 HTTP 鉴权后构建通道
            channel = streamingChannel(partner, false);
        } catch (IllegalStateException | IllegalArgumentException configError) {
            log.warn("EDI_FAILURE stage=as2-receive-channel partner={} evidence={}", partner.getPartnerCode(), TechnicalFailure.capture(configError));
            recordReceiveFailure(headers, "RECEIVE_FAILED", "AS2接收通道配置或密钥库异常，已拒绝接收", wireLength);
            return new SynchronousAs2Channel.HttpReply(503, Map.of(), new byte[0]);
        }

        String asyncDeliveryUrl = StreamingAs2Channel.optionalHeader(headers, "Receipt-Delivery-Option");
        if (asyncDeliveryUrl != null) {
            try {
                As2CallbackUrlPolicy.validateAllowedCallback(asyncDeliveryUrl, policy.allowedAsyncMdnUrls());
            } catch (RuntimeException ssrfBlocked) {
                rejectedCount.increment();
                recordReceiveFailure(headers, "RECEIVE_REJECTED", "异步MDN回调地址未通过防SSRF白名单校验：" + ssrfBlocked.getMessage(), wireLength);
                if (exceptionHub != null) {
                    try {
                        exceptionHub.recordFailure(partner.getPartnerCode(), "AS2", "AS2_RX", UUID.randomUUID().toString(), "", "AS2_SSRF_BLOCKED", ssrfBlocked.getMessage());
                    } catch (Exception ignored) {}
                }
                return new SynchronousAs2Channel.HttpReply(403, Map.of(), new byte[0]);
            }
            if (asyncMdnRepo == null) {
                recordReceiveFailure(headers, "RECEIVE_REJECTED", "异步MDN回推队列未初始化，拒绝接收异步MDN请求", wireLength);
                return new SynchronousAs2Channel.HttpReply(503, Map.of(), new byte[0]);
            }
        }

        String msgId = singleHeader(headers, "Message-ID");
        String eventKey = receivedKey(partner.getPartnerCode(), msgId);
        var accepted = new AtomicBoolean();
        var duplicate = new AtomicBoolean();
        var pendingAsyncOutbox = new AtomicReference<MdnOutboxTask>();

        var reply = channel.receiveStream(headers, wireFile, r -> {
            duplicate.set(saveReceivedStream(partner.getPartnerCode(), r));
            accepted.set(true);
        }, (callbackUrl, mdnHeaders, mdnBody) -> {
            // 仅暂存待发送异步 MDN，严禁在业务入队事务提交前提前入 Outbox，防止入队失败仍发出正面回执
            long now = System.currentTimeMillis();
            String outboxEventId = accepted.get() ? eventKey : UUID.randomUUID().toString();
            pendingAsyncOutbox.set(new MdnOutboxTask(
                    UUID.randomUUID().toString(),
                    RbacModels.DEFAULT_ORG_ID,
                    partner.getPartnerCode(),
                    outboxEventId,
                    msgId,
                    callbackUrl,
                    mdnHeaders,
                    mdnBody,
                    MdnOutboxStatus.PENDING,
                    0,
                    5,
                    now,
                    null,
                    "",
                    now,
                    now));
        });

        if (accepted.get()) {
            String file = "receipts/" + eventKey + ".json";
            var old = store.read(file, StoredReceipt.class);
            String receiptEventId = eventKey;
            if (duplicate.get()) {
                String attempt = UUID.randomUUID().toString();
                receiptEventId = attempt;
                var payload = store.read("inbox/" + eventKey + ".json", StoredPayload.class);
                var meta = store.read("metadata/" + eventKey + ".json", MessageMetadata.class);
                if (meta != null) {
                    store.write("metadata/" + attempt + ".json", meta);
                }
                int len = payload != null && payload.payload() != null ? payload.payload().length : wireLength;
                event(partner.getPartnerCode(), "IN", msgId, "DUPLICATE_RECEIVED", "重复接收：签名/解密通过；关联原报文记录 " + eventKey + "；复用回执，不重复创建订单", payload == null ? "" : payload.hash(), len, attempt);
            }
            MdnOutboxTask outboxTask = pendingAsyncOutbox.get();
            if (asyncDeliveryUrl != null && outboxTask != null) {
                if (orderQueue != null) {
                    // 业务入队与正面异步 MDN Outbox 在同一数据库事务内原子提交
                    orderQueue.transaction(() -> {
                        orderQueue.enqueue(eventKey, partner.getPartnerCode(), msgId);
                        asyncMdnRepo.enqueueOutbox(outboxTask);
                        return null;
                    });
                    store.queued(eventKey);
                } else {
                    asyncMdnRepo.enqueueOutbox(outboxTask);
                }
                if (portArchive != null) capturePortCommunication(event(partner.getPartnerCode(), receiptEventId));
                return reply;
            }
            if (duplicate.get() && old != null) {
                if (orderQueue != null) {
                    orderQueue.enqueue(eventKey, partner.getPartnerCode(), msgId);
                    store.queued(eventKey);
                }
                exchanges.saveMdn(new IAs2ExchangeRepository.Mdn(receiptEventId, partner.getPartnerCode(), "OUT", Instant.now().toString(), old.status(), old.headers(), old.body()));
                if (portArchive != null) capturePortCommunication(event(partner.getPartnerCode(), receiptEventId));
                return new SynchronousAs2Channel.HttpReply(old.status(), old.headers(), old.body());
            }
            // Persist the MDN before returning it. No positive HTTP response if this fails.
            store.write(file, new StoredReceipt(reply.status(), reply.headers(), reply.body()));
            exchanges.saveMdn(new IAs2ExchangeRepository.Mdn(receiptEventId, partner.getPartnerCode(), "OUT", Instant.now().toString(), reply.status(), reply.headers(), reply.body()));
            if (portArchive != null) capturePortCommunication(event(partner.getPartnerCode(), receiptEventId));
            if (orderQueue != null) {
                orderQueue.enqueue(eventKey, partner.getPartnerCode(), msgId);
                store.queued(eventKey);
            }
        } else {
            MdnOutboxTask negativeOutbox = pendingAsyncOutbox.get();
            if (asyncDeliveryUrl != null && negativeOutbox != null) {
                asyncMdnRepo.enqueueOutbox(negativeOutbox);
            }
            String wireHash = sha256File(wireFile);
            var failure = event(partner.getPartnerCode(), "IN", msgId, "MDN_NEGATIVE", "验签、解密、安全策略或文件落盘失败；返回否定MDN", wireHash, wireLength, null);
            exchanges.saveMdn(new IAs2ExchangeRepository.Mdn(failure.id(), partner.getPartnerCode(), "OUT", Instant.now().toString(), reply.status(), reply.headers(), reply.body()));
        }
        return reply;
    }

    // Record failures before decoding a payload, without storing untrusted header values in paths.
    void recordReceiveFailure(Map<String, List<String>> headers, String status, String detail, int bytes) throws Exception {
        String from = null, to = null, message = null;
        try {
            from = singleHeader(headers, "AS2-From");
            to = singleHeader(headers, "AS2-To");
            message = singleHeader(headers, "Message-ID");
        } catch (IllegalArgumentException ignored) {
        }
        String sender = from, recipient = to;
        var matching = partners.list().stream().filter(p -> Objects.equals(p.getAs2Id(), sender) && Objects.equals(p.getSelfAs2Id(), recipient)).toList();
        String code = matching.size() == 1 ? matching.get(0).getPartnerCode() : "_UNMATCHED";
        event(code, "IN", message == null ? null : message.substring(0, Math.min(message.length(), 512)), status, detail, null, Math.max(0, bytes), null);
    }

    private String singleHeader(Map<String, List<String>> headers, String key) {
        var values = headers.entrySet().stream().filter(e -> e.getKey().equalsIgnoreCase(key)).flatMap(e -> e.getValue().stream()).toList();
        if (values.size() != 1)
            throw new IllegalArgumentException("AS2 身份请求头缺失或重复");
        String id = values.get(0);
        return id.startsWith("\"") && id.endsWith("\"") ? id.substring(1, id.length() - 1) : id;
    }

    public Event send(String code, byte[] payload, boolean confirmed) throws Exception {
        if (!confirmed)
            throw new IllegalArgumentException("必须明确确认发送测试文件");
        if (payload.length == 0 || payload.length > SynchronousAs2Channel.MAX_BYTES)
            throw new IllegalArgumentException("测试文件需为1字节至8MiB");
        return dispatch(code, payload, false, false);
    }

    /** 生产/测试通用人工安全重放发送入口：支持 usageIndicator=P 伙伴并关联原事件 ID。 */
    public Event replayOutbound(String code, byte[] payload, String originalEventId, boolean confirmed) throws Exception {
        if (!confirmed) {
            throw new IllegalArgumentException("必须明确确认执行 AS2 重放发送");
        }
        if (payload == null || payload.length == 0 || payload.length > SynchronousAs2Channel.MAX_BYTES) {
            throw new IllegalArgumentException("重放报文需为1字节至8MiB");
        }
        return dispatch(code, payload, false, true, originalEventId);
    }

    Event sendFunctionalAck(String code, byte[] payload) throws Exception {
        if (!classify(payload).docTypes().equals(List.of("997")))
            throw new IllegalArgumentException("Functional reply must be 997");
        return dispatch(code, payload, true, false);
    }

    /** Durable 855 worker entry point; unlike test uploads, supports configured production partners. */
    public Event sendOrderConfirmation(String code, byte[] payload) throws Exception {
        if (payload.length == 0 || payload.length > SynchronousAs2Channel.MAX_BYTES
                || !classify(payload).docTypes().equals(List.of("855")))
            throw new IllegalArgumentException("订单确认发送仅支持有效855报文");
        return dispatch(code, payload, false, true);
    }

    /** Durable856 worker uses the same signature, encryption and receipt pipeline. */
    public Event sendShipNotice(String code, byte[] payload) throws Exception {
        if (payload.length == 0 || payload.length > SynchronousAs2Channel.MAX_BYTES || !classify(payload).docTypes().equals(List.of("856"))) throw new IllegalArgumentException("发货通知发送仅支持有效856报文");
        return dispatch(code, payload, false, true);
    }

    /** Durable 810 invoice worker entry point using the shared AS2 + 997 tracking pipeline. */
    public Event sendInvoice(String code, byte[] payload) throws Exception {
        if (payload.length == 0 || payload.length > SynchronousAs2Channel.MAX_BYTES || !classify(payload).docTypes().equals(List.of("810")))
            throw new IllegalArgumentException("发票发送仅支持有效810报文");
        return dispatch(code, payload, false, true);
    }

    public Event sendFunctionalAck(String code, byte[] payload, String sourceEventId) throws Exception {
        if (!As2Runtime.classify(payload).docTypes().equals(List.of("997"))) throw new IllegalArgumentException("功能回执必须为997");
        return dispatch(code,payload,true,false,sourceEventId);
    }
    /** Large, already validated 846 file; original is durably retained by the inventory repository. */
    public Event sendInventoryFile(String code,String id,Path file,String hash,X12Interchange envelope) throws Exception {
        var partner=partners.get(code);int size=(int)Math.min(Integer.MAX_VALUE, Files.size(file));
        try { OutboundDocumentPolicy.requireEnvelopeMatches(envelope, partner); }
        catch (IllegalArgumentException mismatch) {
            return event(code,"OUT",null,"SEND_FAILED","X12冻结身份已改变，未发送库存报文",hash,size,id);
        }
        store.write("metadata/"+id+".json",new MessageMetadata(List.of("846"),List.of()));
        event(code,"OUT",null,"SENDING","正在发送完整846库存文件",hash,size,id);
        final StreamingAs2Channel channel;
        try {channel=streamingChannel(partner);if(x12!=null)x12.outgoingEnvelope(code,id,envelope);}catch(Exception e){logFailure("as2-inventory-config",code,id,e);return event(code,"OUT",null,"SEND_FAILED","AS2或997配置检查失败，未发送",hash,size,id);}
        var messageId=new AtomicReference<String>();
        try {
            var result=channel.sendFile(URI.create(partner.getAs2Url()),file,new StreamingAs2Channel.AsyncExchangeObserver(){
                @Override public void request(String value){messageId.set(value);try{event(code,"OUT",value,"SENDING","完整846已进入AS2发送",hash,size,id);}catch(Exception e){throw new IllegalStateException(e);}}
                @Override public void pendingAsyncMdn(String value, String expectedMic) {
                    registerPendingAsyncMdn(code, id, "846", value, expectedMic, partner.isMdnSigned());
                }
                @Override public void mdn(String value,SynchronousAs2Channel.HttpReply reply){try{exchanges.saveMdn(new IAs2ExchangeRepository.Mdn(id,code,"IN",Instant.now().toString(),reply.status(),reply.headers(),reply.body()));}catch(Exception e){throw new IllegalStateException("MDN原文保存失败",e);}}
            });
            if (result.asyncPending()) {
                Event already = alreadyFinalizedAsyncEvent(code, id);
                if (already != null) {
                    return already;
                }
                return event(code,"OUT",result.messageId(),"WAITING_MDN","完整846已发送并请求异步MDN回执，等待伙伴回调 /api/as2/mdn；禁止自动重发",hash,size,id);
            }
            if (partner.getMdnMode() == EdiEnum.MdnMode.NONE) {
                return event(code,"OUT",result.messageId(),"SENT_NO_MDN","完整846已发送（伙伴不要求MDN）",hash,size,id);
            }
            return event(code,"OUT",result.messageId(),"MDN_VERIFIED","完整846已发送，MDN签名、MIC及processed通过；997状态独立跟踪",hash,size,id);
        }catch(Exception e){
            cancelPendingAsyncMdnIfWaiting(id, e.getMessage());
            logFailure("as2-inventory-send",code,id,e);return event(code,"OUT",messageId.get(),"UNCONFIRMED","未取得有效MDN；送达情况待核对，禁止自动重发",hash,size,id);
        }
    }
    private Event dispatch(String code, byte[] payload, boolean ack, boolean business) throws Exception {
        return dispatch(code,payload,ack,business,null);
    }
    private Event dispatch(String code, byte[] payload, boolean ack, boolean business, String sourceEventId) throws Exception {
        var partner = partners.get(code);
        if (!ack && !business && !"T".equals(partner.getUsageIndicator()))
            throw new IllegalStateException("测试发送仅允许伙伴 X12 使用标识为 T");
        String hash = As2FileStore.hash(payload);
        String id = UUID.randomUUID().toString();
        exchanges.saveOutbound(new IAs2ExchangeRepository.Outbound(id,code,sourceEventId,null,Instant.now().toString(),payload));
        var messageId = new AtomicReference<String>();
        var metadata = classify(payload);
        String docType = metadata.docTypes().isEmpty() ? "AS2" : metadata.docTypes().get(0);
        // Durable send intent first. Failure never triggers an automatic resend.
        store.write("metadata/" + id + ".json", metadata);
        event(code, "OUT", null, "SENDING", "正在向已配置伙伴地址发送", hash, payload.length, id);
        final StreamingAs2Channel channel;
        try {
            channel = streamingChannel(partner);
        } catch (Exception e) {
            logFailure("as2-channel", code, id, e);
            return event(code, "OUT", null, "SEND_FAILED", "AS2协议或证书配置检查失败，未发送", hash, payload.length, id);
        }
        if (x12 != null) {
            try {
                x12.outgoing(code, id, payload);
            } catch (Exception e) {
                logFailure("x12-outgoing-registration", code, id, e);
                return event(code, "OUT", null, "SEND_FAILED", "X12回执跟踪配置或报文校验失败，未发送", hash, payload.length, id);
            }
        }
        try {
            var result = channel.sendBytes(URI.create(partner.getAs2Url()), payload, new StreamingAs2Channel.AsyncExchangeObserver() {
                @Override
                public void request(String value) {
                    messageId.set(value);
                    try { exchanges.saveOutbound(new IAs2ExchangeRepository.Outbound(id,code,sourceEventId,value,Instant.now().toString(),payload)); }
                    catch (Exception e) { throw new IllegalStateException("发送原文存档失败",e); }
                }
                @Override
                public void pendingAsyncMdn(String value, String expectedMic) {
                    registerPendingAsyncMdn(code, id, docType, value, expectedMic, partner.isMdnSigned());
                }
                @Override
                public void mdn(String value, SynchronousAs2Channel.HttpReply reply) {
                    try { exchanges.saveMdn(new IAs2ExchangeRepository.Mdn(id,code,"IN",Instant.now().toString(),reply.status(),reply.headers(),reply.body())); }
                    catch (Exception e) { throw new IllegalStateException("MDN原文存档失败",e); }
                }
            });
            if (result.asyncPending()) {
                Event already = alreadyFinalizedAsyncEvent(code, id);
                if (already != null) {
                    return already;
                }
                return event(code, "OUT", result.messageId(), "WAITING_MDN", "已向伙伴发送AS2报文并请求异步MDN回执，等待伙伴回调 /api/as2/mdn；请勿自动重发", hash, payload.length, id);
            }
            if (partner.getMdnMode() == EdiEnum.MdnMode.NONE) {
                return event(code, "OUT", result.messageId(), "SENT_NO_MDN", "已向伙伴发送AS2报文（伙伴配置不要求MDN）", hash, payload.length, id);
            }
            return event(code, "OUT", result.messageId(), "MDN_VERIFIED", "签名/Original-Message-ID/MIC及processed回执通过；不代表997或业务接收", hash, payload.length, id);
        } catch (Exception e) {
            cancelPendingAsyncMdnIfWaiting(id, e.getMessage());
            logFailure("as2-send-mdn", code, id, e);
            return event(code, "OUT", messageId.get(), "UNCONFIRMED", "未取得有效成功MDN，送达情况待核对；请勿自动重发", hash, payload.length, id);
        }
    }

    private void registerPendingAsyncMdn(
            String partnerCode,
            String eventId,
            String docType,
            String messageId,
            String expectedMic,
            boolean requireSignedMdn) {
        var repo = this.asyncMdnRepo;
        if (repo == null) {
            throw new IllegalStateException("异步MDN仓储未启用");
        }
        long now = System.currentTimeMillis();
        long dueAt = now + Math.max(1, asyncMdnTimeoutMinutes) * 60_000L;
        repo.upsertWaiting(new PendingAsyncMdn(
                UUID.randomUUID().toString(),
                RbacModels.DEFAULT_ORG_ID,
                partnerCode,
                eventId,
                docType,
                "",
                messageId,
                Objects.toString(expectedMic, ""),
                requireSignedMdn,
                dueAt,
                AsyncMdnStatus.WAITING_MDN,
                null,
                "",
                "等待伙伴异步MDN回执",
                now,
                now));
    }

    /**
     * 接收伙伴异步回推的 MDN（POST /api/as2/mdn），完成来源 IP 校验、签名校核、Original-Message-ID 关联、
     * MIC 比对、幂等去重与上游业务任务状态推进。
     */
    public SynchronousAs2Channel.HttpReply receiveAsyncMdn(
            Map<String, List<String>> headers, byte[] wire, String remote) throws Exception {
        if (asyncMdnRepo == null) {
            return new SynchronousAs2Channel.HttpReply(503, Map.of(), new byte[0]);
        }
        InboundAuthResult auth = authorizeInbound(false, "异步MDN", headers, wire == null ? 0 : wire.length, remote);
        if (auth.rejection() != null) {
            return auth.rejection();
        }
        var partner = auth.partner();
        String code = partner.getPartnerCode();

        List<X509Certificate> verifyCerts = loadPartnerVerifyCertificates(code);
        StreamingAs2Channel.VerifiedAsyncMdn verified;
        try {
            verified = StreamingAs2Channel.verifyIncomingAsyncMdn(
                    partner.getAs2Id(),
                    partner.getSelfAs2Id(),
                    headers,
                    wire,
                    partner.isMdnSigned(),
                    verifyCerts);
        } catch (StreamingAs2Channel.MdnVerificationException mve) {
            recordReceiveFailure(headers, "RECEIVE_REJECTED", mve.getMessage(), wire == null ? 0 : wire.length);
            if (exceptionHub != null) {
                exceptionHub.recordFailure(code, "AS2", "AS2_RX", UUID.randomUUID().toString(), "", mve.errorCode(), mve.getMessage());
            }
            return new SynchronousAs2Channel.HttpReply(400, Map.of(), new byte[0]);
        }

        var pendingOpt = asyncMdnRepo.findByPartnerAndMessageId(code, verified.originalMessageId());
        if (pendingOpt.isEmpty()) {
            recordReceiveFailure(headers, "RECEIVE_REJECTED", "异步MDN Original-Message-ID 未匹配任何待回执记录: " + verified.originalMessageId(), wire.length);
            if (exceptionHub != null) {
                exceptionHub.recordFailure(code, "AS2", "AS2_RX", UUID.randomUUID().toString(), "", "AS2_MDN_REJECTED", "未知或伪造的 Original-Message-ID: " + verified.originalMessageId());
            }
            return new SynchronousAs2Channel.HttpReply(400, Map.of(), new byte[0]);
        }
        PendingAsyncMdn pending = pendingOpt.get();
        if (pending.requireSignedMdn() && !verified.signed()) {
            recordReceiveFailure(headers, "RECEIVE_REJECTED", "该笔出站要求签名MDN，拒绝未签名异步MDN", wire.length);
            return new SynchronousAs2Channel.HttpReply(400, Map.of(), new byte[0]);
        }
        // Idempotent replay of an already verified async MDN returns 200 OK without re-mutating upstream jobs.
        if (pending.status() == AsyncMdnStatus.MDN_VERIFIED) {
            return new SynchronousAs2Channel.HttpReply(200, Map.of(), new byte[0]);
        }
        if (pending.status() != AsyncMdnStatus.WAITING_MDN) {
            return new SynchronousAs2Channel.HttpReply(200, Map.of(), new byte[0]);
        }

        long now = System.currentTimeMillis();
        var existingEvent = store.read("events/" + pending.eventId() + ".json", Event.class);
        String payloadHash = existingEvent == null ? "" : existingEvent.payloadHash();
        int payloadBytes = existingEvent == null ? 0 : existingEvent.bytes();

        Map<String, List<String>> safeArchiveHeaders = sanitizeArchiveHeaders(headers);

        if (!StreamingAs2Channel.micMatches(pending.expectedMic(), verified.receivedMic())) {
            String detail = "异步MDN摘要（MIC）不匹配：expected=" + pending.expectedMic() + ", received=" + verified.receivedMic();
            if (asyncMdnRepo.transitionStatus(
                    pending.id(), AsyncMdnStatus.WAITING_MDN, AsyncMdnStatus.MDN_NEGATIVE, pending.eventId(), verified.disposition(), detail, now)) {
                exchanges.saveMdn(new IAs2ExchangeRepository.Mdn(pending.eventId(), code, "IN", Instant.now().toString(), 200, safeArchiveHeaders, wire));
                event(code, "OUT", pending.messageId(), "MDN_NEGATIVE", detail, payloadHash, payloadBytes, pending.eventId());
                propagateAsyncMdnToUpstream(code, pending.eventId(), false, "UNCONFIRMED", detail);
                if (exceptionHub != null) {
                    exceptionHub.recordFailure(code, pending.docType(), "AS2_TX", pending.eventId(), "", "AS2_MIC_MISMATCH", detail);
                }
            }
            return new SynchronousAs2Channel.HttpReply(200, Map.of(), new byte[0]);
        }

        if (!verified.disposition().matches("(?i).*;\\s*processed\\s*")) {
            String detail = "伙伴异步MDN返回否定或带错回执：" + verified.disposition();
            if (asyncMdnRepo.transitionStatus(
                    pending.id(), AsyncMdnStatus.WAITING_MDN, AsyncMdnStatus.MDN_NEGATIVE, pending.eventId(), verified.disposition(), detail, now)) {
                exchanges.saveMdn(new IAs2ExchangeRepository.Mdn(pending.eventId(), code, "IN", Instant.now().toString(), 200, safeArchiveHeaders, wire));
                event(code, "OUT", pending.messageId(), "MDN_NEGATIVE", detail, payloadHash, payloadBytes, pending.eventId());
                propagateAsyncMdnToUpstream(code, pending.eventId(), false, "UNCONFIRMED", detail);
                if (exceptionHub != null) {
                    exceptionHub.recordFailure(code, pending.docType(), "AS2_TX", pending.eventId(), "", "AS2_MDN_REJECTED", detail);
                }
            }
            return new SynchronousAs2Channel.HttpReply(200, Map.of(), new byte[0]);
        }

        String okDetail = "异步MDN签名、Original-Message-ID、MIC及processed校验通过；997状态独立跟踪";
        if (asyncMdnRepo.transitionStatus(
                pending.id(), AsyncMdnStatus.WAITING_MDN, AsyncMdnStatus.MDN_VERIFIED, pending.eventId(), verified.disposition(), okDetail, now)) {
            exchanges.saveMdn(new IAs2ExchangeRepository.Mdn(pending.eventId(), code, "IN", Instant.now().toString(), 200, safeArchiveHeaders, wire));
            event(code, "OUT", pending.messageId(), "MDN_VERIFIED", okDetail, payloadHash, payloadBytes, pending.eventId());
            propagateAsyncMdnToUpstream(code, pending.eventId(), true, "SENT", okDetail);
        }
        return new SynchronousAs2Channel.HttpReply(200, Map.of(), new byte[0]);
    }

    public boolean isRemoteAddressAllowed(Map<String, List<String>> headers, String remote) {
        try {
            String from = singleHeader(headers, "AS2-From");
            String to = singleHeader(headers, "AS2-To");
            var partner = resolveFreshPartnerByAs2Ids(from, to, false);
            if (partner == null || !partner.isEnabled()) {
                return false;
            }
            var policy = rawPolicy(partner.getPartnerCode());
            if (policy == null) {
                return false;
            }
            return isCidrAllowed(policy, remote);
        } catch (Exception ex) {
            return false;
        }
    }

    public void reconcileAsyncMdnIfFinalized(String partnerCode, String eventId) {
        if (asyncMdnRepo == null || eventId == null || eventId.isBlank()) {
            return;
        }
        asyncMdnRepo.findByEventId(eventId).ifPresent(pending -> {
            if (!Objects.equals(pending.partnerCode(), partnerCode)) {
                return;
            }
            if (pending.status() == AsyncMdnStatus.MDN_VERIFIED) {
                propagateAsyncMdnToUpstream(partnerCode, eventId, true, "SENT", pending.detail());
            } else if (pending.status() == AsyncMdnStatus.MDN_NEGATIVE || pending.status() == AsyncMdnStatus.MDN_TIMEOUT) {
                propagateAsyncMdnToUpstream(partnerCode, eventId, false, "UNCONFIRMED", pending.detail());
            }
        });
    }

    private Event alreadyFinalizedAsyncEvent(String partnerCode, String eventId) {
        if (asyncMdnRepo == null) {
            return null;
        }
        var opt = asyncMdnRepo.findByEventId(eventId);
        if (opt.isPresent()
                && Objects.equals(opt.get().partnerCode(), partnerCode)
                && opt.get().status() != AsyncMdnStatus.WAITING_MDN) {
            try {
                return event(partnerCode, eventId);
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private void cancelPendingAsyncMdnIfWaiting(String eventId, String reason) {
        if (asyncMdnRepo == null) {
            return;
        }
        try {
            asyncMdnRepo.findByEventId(eventId).ifPresent(pending -> {
                if (pending.status() == AsyncMdnStatus.WAITING_MDN) {
                    asyncMdnRepo.transitionStatus(
                            pending.id(),
                            AsyncMdnStatus.WAITING_MDN,
                            AsyncMdnStatus.MDN_NEGATIVE,
                            eventId,
                            "",
                            "发送异常中断，取消异步MDN等待：" + Objects.toString(reason, ""),
                            System.currentTimeMillis());
                }
            });
        } catch (Exception ignored) {
        }
    }

    public boolean expireWaitingAsyncMdn(PendingAsyncMdn pending, long now) {
        if (asyncMdnRepo == null || pending == null) {
            return false;
        }
        String detail = "等待伙伴异步MDN回执超时（Message-ID=" + pending.messageId() + "），送达状态不明；严禁自动重发";
        if (!asyncMdnRepo.transitionStatus(
                pending.id(), AsyncMdnStatus.WAITING_MDN, AsyncMdnStatus.MDN_TIMEOUT, null, "", detail, now)) {
            return false;
        }
        try {
            var existingEvent = store.read("events/" + pending.eventId() + ".json", Event.class);
            String payloadHash = existingEvent == null ? "" : existingEvent.payloadHash();
            int payloadBytes = existingEvent == null ? 0 : existingEvent.bytes();
            event(pending.partnerCode(), "OUT", pending.messageId(), "UNCONFIRMED", detail, payloadHash, payloadBytes, pending.eventId());
        } catch (Exception ex) {
            logFailure("as2-async-mdn-timeout", pending.partnerCode(), pending.eventId(), ex);
        }
        propagateAsyncMdnToUpstream(pending.partnerCode(), pending.eventId(), false, "UNCONFIRMED", detail);
        if (exceptionHub != null) {
            try {
                exceptionHub.recordFailure(
                        pending.partnerCode(),
                        pending.docType(),
                        "AS2_TX",
                        pending.eventId(),
                        "",
                        "AS2_ASYNC_MDN_TIMEOUT",
                        detail);
            } catch (Exception ignored) {
            }
        }
        return true;
    }

    public void recordDeliveredOutboundAsyncMdn(MdnOutboxTask task, int httpStatus) {
        try {
            exchanges.saveMdn(new IAs2ExchangeRepository.Mdn(
                    task.eventId(),
                    task.partnerCode(),
                    "OUT",
                    Instant.now().toString(),
                    httpStatus,
                    task.headers(),
                    task.body()));
            String file = "receipts/" + task.eventId() + ".json";
            store.write(file, new StoredReceipt(httpStatus, task.headers(), task.body()));
            if (portArchive != null) {
                capturePortCommunication(event(task.partnerCode(), task.eventId()));
            }
        } catch (Exception ignored) {
        }
    }

    private void propagateAsyncMdnToUpstream(
            String partnerCode, String eventId, boolean verified, String targetStatus, String detail) {
        var hub = this.exceptionHub;
        if (inventoryRepo != null) {
            try {
                var invJob = inventoryRepo.forEvent(partnerCode, eventId);
                if (invJob != null && "WAITING_MDN".equals(invJob.status())) {
                    if (inventoryRepo.completeAsyncMdn(partnerCode, eventId, targetStatus, detail)
                            && hub != null) {
                        hub.recordReplayDeliveryOutcome(partnerCode, "INVENTORY_846", invJob.id(), verified, detail);
                    }
                }
            } catch (Exception ex) {
                log.warn("更新846异步MDN状态失败 partner={} event={}: {}", partnerCode, eventId, ex.getMessage());
            }
        }
        if (order855Repo != null) {
            try {
                if (order855Repo.completeAsyncMdn(partnerCode, eventId, targetStatus, detail) && hub != null) {
                    order855Repo.findJobIdByEvent(partnerCode, eventId)
                            .ifPresent(jobId -> hub.recordReplayDeliveryOutcome(partnerCode, "ORDER_855", jobId, verified, detail));
                }
            } catch (Exception ex) {
                log.warn("更新855异步MDN状态失败 partner={} event={}: {}", partnerCode, eventId, ex.getMessage());
            }
        }
        if (order856Repo != null) {
            try {
                if (order856Repo.completeAsyncMdn(partnerCode, eventId, targetStatus, detail) && hub != null) {
                    order856Repo.findJobIdByEvent(partnerCode, eventId)
                            .ifPresent(jobId -> hub.recordReplayDeliveryOutcome(partnerCode, "ORDER_856", jobId, verified, detail));
                }
            } catch (Exception ex) {
                log.warn("更新856异步MDN状态失败 partner={} event={}: {}", partnerCode, eventId, ex.getMessage());
            }
        }
        if (hub != null) {
            try {
                // 异步 MDN 失败/超时回调显式带入 targetStatus(UNCONFIRMED)，确保后续 AS2_TX 重放守卫可靠识别并阻断重复外发
                String as2ReplayDetail = verified
                        ? Objects.toString(detail, "")
                        : targetStatus + " · " + Objects.toString(detail, "");
                hub.recordReplayDeliveryOutcome(partnerCode, "AS2_TX", eventId, verified, as2ReplayDetail);
                var outbound = exchanges.outbound(eventId);
                if (outbound != null
                        && Objects.equals(outbound.partner(), partnerCode)
                        && outbound.sourceEventId() != null
                        && !outbound.sourceEventId().isBlank()) {
                    hub.recordReplayDeliveryOutcome(partnerCode, "AS2_TX", outbound.sourceEventId(), verified, as2ReplayDetail);
                }
            } catch (Exception ex) {
                log.warn("回调AS2安全重放异步MDN终态失败 partner={} event={}: {}", partnerCode, eventId, ex.getMessage());
            }
        }
        for (AsyncMdnUpstreamListener listener : upstreamListeners) {
            try {
                listener.onAsyncMdnFinalized(partnerCode, eventId, verified, targetStatus, detail);
            } catch (Exception ex) {
                log.warn("通知上游异步MDN监听器失败 partner={} event={}: {}", partnerCode, eventId, ex.getMessage());
            }
        }
    }

    private List<X509Certificate> loadPartnerVerifyCertificates(String partnerCode) throws Exception {
        var cf = CertificateFactory.getInstance("X.509");
        List<X509Certificate> certs = new ArrayList<>();
        for (var c : partners.certificates(partnerCode)) {
            if ((c.getStatus() == EdiEnum.CertStatus.ACTIVE || c.getStatus() == EdiEnum.CertStatus.PARALLEL)
                    && c.getCertPem() != null && !c.getCertPem().isBlank()) {
                try {
                    X509Certificate parsed = (X509Certificate) cf.generateCertificate(
                            new ByteArrayInputStream(c.getCertPem().getBytes(StandardCharsets.US_ASCII)));
                    parsed.checkValidity();
                    certs.add(parsed);
                } catch (Exception ignored) {
                }
            }
        }
        return certs;
    }

    private void capturePortCommunication(Event value) throws Exception {
        var metadata=store.read("metadata/"+value.id()+".json",MessageMetadata.class);
        if(metadata==null)return;
        if(metadata.docTypes().contains("997") && "IN".equals(value.direction()))
            for(String flow:portArchive.communicationWorkflows(value.partnerCode(),value.id()))capturePortCommunication(value.partnerCode(),flow,value.id());
        if(metadata.docTypes().contains("997") && "OUT".equals(value.direction())) {
            var sent=exchanges.outbound(value.id());
            if(sent!=null && sent.sourceEventId()!=null) {
                var original=exchanges.incoming(sent.sourceEventId());
                if(original!=null)for(String flow:classify(original.payload()).docTypes())if(TRACKED_WORKFLOW_DOC_TYPES.contains(flow)) {
                    linkPortCommunication(value.partnerCode(),flow,value.id(),sent.sourceEventId());
                    capturePortCommunication(value.partnerCode(),flow,value.id());
                }
            }
        }
        for(String flow:metadata.docTypes()) if(TRACKED_WORKFLOW_DOC_TYPES.contains(flow)) capturePortCommunication(value.partnerCode(),flow,value.id());
    }
    public void capturePortCommunication(String code,String workflow,String eventId) throws Exception {
        if(portArchive==null)return;
        var value=event(code,eventId);
        var meta=store.read("metadata/"+eventId+".json",MessageMetadata.class);
        String reference=(meta==null || meta.orderNumbers().isEmpty()?"":String.join(",",meta.orderNumbers())+" · ")+Objects.toString(value.messageId(),"");
        var context=portArchive.context(code,workflow,eventId,reference);
        String types=meta==null?"":String.join(",",meta.docTypes())+" · ";
        if("IN".equals(value.direction())) {
            var payload=exchanges.incoming(eventId);
            if(payload!=null)portArchive.captureBytes(context,"AS2","INPUT","payload","X12",value.status(),payload.payload(),types+"实际接收并验签解密的X12原文；"+value.detail());
        } else {
            var payload=exchanges.outbound(eventId);
            if(payload!=null)portArchive.captureBytes(context,"AS2","OUTPUT","payload","X12",value.status(),payload.payload(),types+"实际AS2发送输入快照；"+value.detail());
        }
        var mdn=exchanges.mdn(eventId);
        if(mdn!=null)portArchive.captureBytes(context,"AS2",mdn.direction().equals("IN")?"INPUT":"OUTPUT","mdn","MDN",value.status(),mdn.body(),"HTTP "+mdn.httpStatus()+"；实际MDN响应原文");
    }
    public void linkPortCommunication(String code,String workflow,String eventId,String originalEventId) {
        if(portArchive!=null)portArchive.linkExecutions(code,workflow,eventId,originalEventId);
    }
    private void logFailure(String stage, String partner, String event, Exception failure) {
        log.warn("EDI_FAILURE stage={} partner={} event={} evidence={}", stage, partner, event, TechnicalFailure.capture(failure));
    }

    private Event event(String code, String direction, String msg, String status, String detail, String hash, int bytes, String id) throws Exception {
        String eventId = id == null ? UUID.randomUUID().toString() : id;
        Event value = new Event(eventId, code, direction, msg, status, Instant.now().toString(), detail, hash, bytes);
        synchronized (eventLocks[Math.floorMod(eventId.hashCode(), eventLocks.length)]) {
            store.write("events/" + value.id() + ".json", value);
        }
        if(portArchive!=null && !"SENDING".equals(status)) capturePortCommunication(value);
        if (aiEvidence != null)
            try {
                aiEvidence.index(value, store.read("metadata/" + value.id() + ".json", MessageMetadata.class));
            } catch (Exception e) {
                logFailure("event-index", code, value.id(), e);
                aiEvidence.indexFailed();
            }
        if (Set.of("SEND_FAILED", "UNCONFIRMED", "MDN_NEGATIVE", "RECEIVE_FAILED", "RECEIVE_REJECTED").contains(status)) {
            reportAs2Failure(code, direction, value.id(), status, detail);
        }
        return value;
    }

    public Event event(String code, String id) throws Exception {
        partners.get(code);
        if (id == null || !id.matches("[a-zA-Z0-9-]{1,64}")) throw new IllegalArgumentException("通信ID无效");
        var value = store.read("events/" + id + ".json", Event.class);
        if (value == null || !code.equals(value.partnerCode())) throw new NoSuchElementException("通信记录不存在");
        return value;
    }

    public Event eventById(String id) throws Exception {
        if (id == null || !id.matches("[a-zA-Z0-9-]{1,64}")) throw new IllegalArgumentException("通信ID无效");
        var value = store.read("events/" + id + ".json", Event.class);
        if (value == null) throw new NoSuchElementException("通信记录不存在");
        return value;
    }
    public List<Event> events(String code) throws Exception {
        if (aiEvidence != null)
            return eventsPage(code, null, null, null, null, 1, 100).items().stream().map(EventView::event).toList();
        return allEvents(code).stream().limit(100).toList();
    }

    private List<Event> allEvents(String code) throws Exception {
        partners.get(code);
        Path dir = store.root().resolve("events");
        if (!Files.isDirectory(dir))
            return List.of();
        List<Event> result = new ArrayList<>();
        try (var files = store.files("events")) {
            for (Path file : files.filter(p -> p.getFileName().toString().matches("[a-zA-Z0-9_-]+\\.json")).toList()) {
                Event e = store.read("events/" + file.getFileName(), Event.class);
                if (e.partnerCode().equals(code))
                    result.add(e);
            }
        }
        return result.stream().sorted(Comparator.comparing(Event::timestamp).reversed()).toList();
    }

    public record MessageMetadata(List<String> docTypes, List<String> orderNumbers) {
    }

    public record EventView(Event event, MessageMetadata metadata) {
    }

    public record EventCursorPage(List<EventView> items,String nextCursor,boolean hasMore,long since,long until) {}
    public EventCursorPage eventsCursor(IEventIndexRepository.CursorQuery query) {
        partners.get(query.partner()); if(aiEvidence==null)throw new IllegalStateException("事件数据库索引未配置"); return aiEvidence.eventsCursor(query);
    }
    public record EventPage(List<EventView> items, long total, int page, int size) {
    }

    static MessageMetadata classify(byte[] payload) {
        String text = new String(payload, StandardCharsets.UTF_8);
        if (text.length() < 106 || !text.startsWith("ISA"))
            return new MessageMetadata(List.of(), List.of());
        String element = Pattern.quote(String.valueOf(text.charAt(3)));
        String segment = Pattern.quote(String.valueOf(text.charAt(105)));
        var types = new LinkedHashSet<String>();
        var orders = new LinkedHashSet<String>();
        var st = Pattern.compile("(?:^|" + segment + ")\\s*ST" + element + "([0-9]{3})" + element).matcher(text);
        while (st.find()) types.add(st.group(1));
        char delimiter = text.charAt(3), terminator = text.charAt(105);
        String excluded = Pattern.quote(String.valueOf(delimiter) + terminator);
        var beg = Pattern.compile("(?:^|" + segment + ")\\s*(?:BEG|BAK)" + element + "[^" + excluded + "]*" + element + "[^" + excluded + "]*" + element + "([^" + excluded + "]+)").matcher(text);
        while (beg.find()) orders.add(beg.group(1));
        var prf = Pattern.compile("(?:^|" + segment + ")\\s*PRF" + element + "([^" + excluded + "]+)").matcher(text);
        while (prf.find()) orders.add(prf.group(1));
        var big = Pattern.compile("(?:^|" + segment + ")\\s*BIG" + element + "[^" + excluded + "]*" + element + "([^" + excluded + "]+)(?:" + element + "[^" + excluded + "]*" + element + "([^" + excluded + "]+))?").matcher(text);
        while (big.find()) {
            if (big.group(2) != null && !big.group(2).isBlank()) orders.add(big.group(2));
            else if (big.group(1) != null && !big.group(1).isBlank()) orders.add(big.group(1));
        }
        return new MessageMetadata(List.copyOf(types), List.copyOf(orders));
    }

    public EventPage eventsPage(String code, String direction, String docType, String query, String status, int page, int size) throws Exception {
        partners.get(code);
        if (page < 1 || page > 1000000 || size < 1 || size > 100)
            throw new IllegalArgumentException("分页参数无效");
        if (direction != null && !Set.of("IN", "OUT").contains(direction))
            throw new IllegalArgumentException("方向须为IN或OUT");
        if (docType != null && !docType.matches("[0-9]{3}"))
            throw new IllegalArgumentException("报文类型须为三位数字");
        if (query != null && query.length() > 256 || status != null && status.length() > 64)
            throw new IllegalArgumentException("筛选内容过长");
        if (aiEvidence == null)
            throw new IllegalStateException("事件数据库索引未配置");
        return aiEvidence.eventsPage(code, direction, docType, query, status, page, size);
    }
}
