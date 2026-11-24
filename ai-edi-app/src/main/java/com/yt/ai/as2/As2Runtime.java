package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.config.As2Settings;
import com.yt.ai.config.PersistenceConfiguration;
import com.yt.ai.domain.as2.adapter.repository.IAs2ExchangeRepository;
import com.yt.ai.domain.evidence.adapter.repository.IEventIndexRepository;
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
import java.time.Instant;
import java.util.*;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.LongAdder;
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

    public record Identity(String as2Id, String receiveUrl, String encryptedKeyStore) {
    }

    public record SelfView(boolean configured, boolean keyStorePasswordConfigured, String as2Id, String publicBaseUrl, String receiveUrl, String fingerprint, String expiresAt) {
    }

    public record Policy(Boolean compressBeforeSigning, Boolean sendSigned, Boolean sendEncrypted, Boolean requireSigned, Boolean requireEncrypted, String certificateFingerprint, List<String> allowedCidrs) {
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

    @Autowired(required = false)
    void attachExceptionHub(com.yt.ai.ops.ExceptionHubService hub) {
        this.exceptionHub = hub;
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

    public synchronized SelfView self() throws Exception {
        Identity value = store.read("identity.json", Identity.class);
        if (value == null)
            return new SelfView(false, password.length() >= 16, null, null, null, null, null);
        var cert = certificate(value);
        return new SelfView(true, true, value.as2Id(), value.receiveUrl().substring(0, value.receiveUrl().length() - RECEIVE_PATH.length()), value.receiveUrl(), As2FileStore.hash(cert.getEncoded()), cert.getNotAfter().toInstant().toString());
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

    public synchronized SelfView updatePublicAddress(String publicBaseUrl) throws Exception {
        String receiveUrl = receiveUrlFromPublicBase(publicBaseUrl);
        Identity current = identity();
        // Verify the existing identity can be read before writing.
        certificate(current);
        store.write("identity.json", new Identity(current.as2Id(), receiveUrl, current.encryptedKeyStore()));
        return self();
    }

    public synchronized SelfView create(String id, String publicBaseUrl, byte[] imported, String importPassword) throws Exception {
        requirePassword();
        if (store.read("identity.json", Identity.class) != null)
            throw new IllegalStateException("本方身份已存在；当前联调阶段不支持覆盖或轮换，请保留原证书");
        if (id == null || !id.matches("[!#-~]{1,128}"))
            throw new IllegalArgumentException("AS2 ID 需为不含空格、引号的 ASCII 字符");
        String receiveUrl = receiveUrlFromPublicBase(publicBaseUrl);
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
            } catch (Exception e) {
                throw new IllegalArgumentException("无法导入 PKCS12，请检查文件、密码及唯一私钥条目");
            }
        } else {
            KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
            gen.initialize(3072);
            KeyPair pair = gen.generateKeyPair();
            key = pair.getPrivate();
            // AS2 ID is not inserted into a DN: it may legally contain DN metacharacters.
            X500Name name = new X500Name("CN=AI EDI AS2 Test");
            var builder = new JcaX509v3CertificateBuilder(name, new BigInteger(128, new SecureRandom()).add(BigInteger.ONE), Date.from(Instant.now().minusSeconds(300)), Date.from(Instant.now().plusSeconds(365L * 86400)), name, pair.getPublic());
            cert = new JcaX509CertificateConverter().getCertificate(builder.build(new JcaContentSignerBuilder("SHA256withRSA").build(key)));
        }
        cert.checkValidity();
        if (!"RSA".equals(key.getAlgorithm()))
            throw new IllegalArgumentException("当前仅支持 RSA 私钥");
        Signature proof = Signature.getInstance("SHA256withRSA");
        byte[] challenge = new byte[32];
        new SecureRandom().nextBytes(challenge);
        proof.initSign(key);
        proof.update(challenge);
        byte[] signature = proof.sign();
        proof.initVerify(cert);
        proof.update(challenge);
        if (!proof.verify(signature))
            throw new IllegalArgumentException("私钥与证书不匹配");
        KeyStore output = KeyStore.getInstance("PKCS12");
        output.load(null, password.toCharArray());
        output.setKeyEntry("self", key, password.toCharArray(), new Certificate[] { cert });
        var bytes = new ByteArrayOutputStream();
        output.store(bytes, password.toCharArray());
        store.write("identity.json", new Identity(id, receiveUrl, Base64.getEncoder().encodeToString(bytes.toByteArray())));
        return self();
    }

    public byte[] publicCertificate() throws Exception {
        return ("-----BEGIN CERTIFICATE-----\n" + Base64.getMimeEncoder(64, new byte[] { 10 }).encodeToString(certificate(identity()).getEncoded()) + "\n-----END CERTIFICATE-----\n").getBytes(StandardCharsets.US_ASCII);
    }

    public synchronized Policy policy(String code) throws Exception {
        partners.get(code);
        return store.read("policies/" + code + ".json", Policy.class);
    }

    public synchronized Policy savePolicy(String code, Policy p) throws Exception {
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
        if (partners.certificates(code).stream().noneMatch(c -> c.getStatus() == EdiEnum.CertStatus.ACTIVE && Objects.equals(c.getFingerprintSha256(), p.certificateFingerprint())))
            throw new IllegalArgumentException("请选择一张 ACTIVE 伙伴公钥证书");
        store.write("policies/" + code + ".json", p);
        return p;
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

    private SynchronousAs2Channel channel(PartnerEntity partner) throws Exception {
        if (!partner.isEnabled())
            throw new IllegalStateException("请先启用伙伴配置");
        if (partner.getMdnMode() != EdiEnum.MdnMode.SYNC)
            throw new IllegalStateException("当前联调入口仅支持同步 MDN，请选择 SYNC");
        var self = identity();
        if (!self.as2Id().equals(partner.getSelfAs2Id()))
            throw new IllegalStateException("伙伴配置的本方 AS2 ID 与本方身份不一致");
        var p = policy(partner.getPartnerCode());
        if (p == null)
            throw new IllegalStateException("请先保存伙伴通信策略并选择公钥证书");
        var selected = partners.certificates(partner.getPartnerCode()).stream().filter(c -> c.getStatus() == EdiEnum.CertStatus.ACTIVE && Objects.equals(c.getFingerprintSha256(), p.certificateFingerprint())).findFirst().orElseThrow(() -> new IllegalStateException("所选伙伴证书不再处于 ACTIVE 状态"));
        var peer = (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(selected.getCertPem().getBytes(StandardCharsets.US_ASCII)));
        var keys = keys(self);
        return new SynchronousAs2Channel(new SynchronousAs2Channel.Settings(self.as2Id(), partner.getAs2Id(), (PrivateKey) keys.getKey("self", password.toCharArray()), certificate(self), peer, partner.getSignAlgorithm(), partner.getEncryptAlgorithm(), partner.isCompress(), p.compressBeforeSigning(), p.sendSigned(), p.sendEncrypted(), p.requireSigned() || !allowUnsignedInbound, p.requireEncrypted() || !allowUnencryptedInbound, partner.isMdnSigned(), partner.getConnectTimeoutMs(), partner.getReadTimeoutMs()));
    }

    public X12TestMessageGenerator.Sample testMessage(String code, X12TestMessageGenerator.Direction direction) {
        return X12TestMessageGenerator.generate(partners.get(code), direction);
    }

    public Map<String, Object> readiness(String code) {
        try {
            var partner = partners.get(code);
            channel(partner);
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

    private synchronized boolean saveReceived(String code, SynchronousAs2Channel.Received r) throws Exception {
        String key = receivedKey(code, r.messageId()), file = "inbox/" + key + ".json";
        String hash = As2FileStore.hash(r.payload());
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
        return old != null;
    }

    public SynchronousAs2Channel.HttpReply receive(Map<String, List<String>> headers, byte[] wire, String remote) throws Exception {
        if (!receiveSlots.tryAcquire()) {
            rejectedCount.increment();
            recordReceiveFailure(headers, "RECEIVE_REJECTED", "接收并发已达上限；返回HTTP 503，可稍后重试", wire.length);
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
                    recordReceiveFailure(headers, "RECEIVE_REJECTED", "相同报文正在处理；返回HTTP 503，可稍后重试", wire.length);
                    return new SynchronousAs2Channel.HttpReply(503, Map.of("Retry-After", List.of("2")), new byte[0]);
                }
            }
            synchronized (receiveLocks[Math.floorMod(key.hashCode(), receiveLocks.length)]) {
                return receiveAccepted(headers, wire, remote);
            }
        } catch (Exception e) {
            log.warn("EDI_FAILURE stage=as2-receive attempt={} evidence={}", owner, TechnicalFailure.capture(e));
            recordReceiveFailure(headers, "RECEIVE_FAILED", e instanceof SecurityException ? "来源IP未通过伙伴白名单校验" : "接收失败：身份、协议配置或持久化异常，请核对服务日志", wire.length);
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

    private SynchronousAs2Channel.HttpReply receiveAccepted(Map<String, List<String>> headers, byte[] wire, String remote) throws Exception {
        String from = singleHeader(headers, "AS2-From"), to = singleHeader(headers, "AS2-To");
        var matching = partners.list().stream().filter(p -> p.getAs2Id().equals(from) && p.getSelfAs2Id().equals(to)).toList();
        if (matching.size() != 1)
            throw new IllegalArgumentException("未知 AS2 身份组合");
        var partner = matching.get(0);
        var channel = channel(partner);
        var policy = policy(partner.getPartnerCode());
        boolean allowed = allowEmptyCidr && policy.allowedCidrs().isEmpty();
        for (String cidr : policy.allowedCidrs()) if (matchesCidr(remote, cidr))
            allowed = true;
        if (!allowed)
            throw new SecurityException("来源 IP 不在伙伴白名单中");
        var accepted = new AtomicBoolean();
        var duplicate = new AtomicBoolean();
        var reply = channel.receive(headers, wire, r -> {
            duplicate.set(saveReceived(partner.getPartnerCode(), r));
            accepted.set(true);
        });
        if (accepted.get()) {
            String file = "receipts/" + receivedKey(partner.getPartnerCode(), singleHeader(headers, "Message-ID")) + ".json";
            var old = store.read(file, StoredReceipt.class);
            String receiptEventId = receivedKey(partner.getPartnerCode(), singleHeader(headers, "Message-ID"));
            if (duplicate.get()) {
                String original = receivedKey(partner.getPartnerCode(), singleHeader(headers, "Message-ID"));
                String attempt = UUID.randomUUID().toString();
                receiptEventId = attempt;
                var payload = store.read("inbox/" + original + ".json", StoredPayload.class);
                store.write("metadata/" + attempt + ".json", classify(payload.payload()));
                event(partner.getPartnerCode(), "IN", singleHeader(headers, "Message-ID"), "DUPLICATE_RECEIVED", "重复接收：签名/解密通过；关联原报文记录 " + original + "；复用回执，不重复创建订单", payload.hash(), payload.payload().length, attempt);
            }
            if (duplicate.get() && old != null) {
                if (orderQueue != null) {
                    orderQueue.enqueue(receivedKey(partner.getPartnerCode(), singleHeader(headers, "Message-ID")), partner.getPartnerCode(), singleHeader(headers, "Message-ID"));
                    store.queued(receivedKey(partner.getPartnerCode(), singleHeader(headers, "Message-ID")));
                }
                exchanges.saveMdn(new IAs2ExchangeRepository.Mdn(receiptEventId,partner.getPartnerCode(),"OUT",Instant.now().toString(),old.status(),old.headers(),old.body()));
                if(portArchive!=null)capturePortCommunication(event(partner.getPartnerCode(),receiptEventId));
                return new SynchronousAs2Channel.HttpReply(old.status(), old.headers(), old.body());
            }
            // Persist the MDN before returning it. No positive HTTP response if this fails.
            store.write(file, new StoredReceipt(reply.status(), reply.headers(), reply.body()));
            exchanges.saveMdn(new IAs2ExchangeRepository.Mdn(receiptEventId,partner.getPartnerCode(),"OUT",Instant.now().toString(),reply.status(),reply.headers(),reply.body()));
            if(portArchive!=null)capturePortCommunication(event(partner.getPartnerCode(),receiptEventId));
            if (orderQueue != null) {
                orderQueue.enqueue(receivedKey(partner.getPartnerCode(), singleHeader(headers, "Message-ID")), partner.getPartnerCode(), singleHeader(headers, "Message-ID"));
                store.queued(receivedKey(partner.getPartnerCode(), singleHeader(headers, "Message-ID")));
            }
        } else {
            var failure = event(partner.getPartnerCode(), "IN", singleHeader(headers, "Message-ID"), "MDN_NEGATIVE", "验签、解密、安全策略或文件落盘失败；返回否定MDN", As2FileStore.hash(wire), wire.length, null);
            exchanges.saveMdn(new IAs2ExchangeRepository.Mdn(failure.id(),partner.getPartnerCode(),"OUT",Instant.now().toString(),reply.status(),reply.headers(),reply.body()));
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

    public Event sendFunctionalAck(String code, byte[] payload, String sourceEventId) throws Exception {
        if (!As2Runtime.classify(payload).docTypes().equals(List.of("997"))) throw new IllegalArgumentException("功能回执必须为997");
        return dispatch(code,payload,true,false,sourceEventId);
    }
    /** Large, already validated 846 file; original is durably retained by the inventory repository. */
    public Event sendInventoryFile(String code,String id,Path file,String hash,X12Interchange envelope) throws Exception {
        var partner=partners.get(code);int size=Math.toIntExact(Files.size(file));
        try { OutboundDocumentPolicy.requireEnvelopeMatches(envelope, partner); }
        catch (IllegalArgumentException mismatch) {
            return event(code,"OUT",null,"SEND_FAILED","X12冻结身份已改变，未发送库存报文",hash,size,id);
        }
        store.write("metadata/"+id+".json",new MessageMetadata(List.of("846"),List.of()));
        event(code,"OUT",null,"SENDING","正在发送完整846库存文件",hash,size,id);
        final SynchronousAs2Channel channel;
        try {channel=channel(partner);x12.outgoingEnvelope(code,id,envelope);}catch(Exception e){logFailure("as2-inventory-config",code,id,e);return event(code,"OUT",null,"SEND_FAILED","AS2或997配置检查失败，未发送",hash,size,id);}
        var messageId=new AtomicReference<String>();
        try {
            var result=channel.sendFile(URI.create(partner.getAs2Url()),file,new SynchronousAs2Channel.ExchangeObserver(){
                public void request(String value){messageId.set(value);try{event(code,"OUT",value,"SENDING","完整846已进入AS2发送",hash,size,id);}catch(Exception e){throw new IllegalStateException(e);}}
                public void mdn(String value,SynchronousAs2Channel.HttpReply reply){try{exchanges.saveMdn(new IAs2ExchangeRepository.Mdn(id,code,"IN",Instant.now().toString(),reply.status(),reply.headers(),reply.body()));}catch(Exception e){throw new IllegalStateException("MDN原文保存失败",e);}}
            });
            return event(code,"OUT",result.messageId(),"MDN_VERIFIED","完整846已发送，MDN签名、MIC及processed通过；997状态独立跟踪",hash,size,id);
        }catch(Exception e){logFailure("as2-inventory-send",code,id,e);return event(code,"OUT",messageId.get(),"UNCONFIRMED","未取得有效MDN；送达情况待核对，禁止自动重发",hash,size,id);}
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
        // Durable send intent first. Failure never triggers an automatic resend.
        store.write("metadata/" + id + ".json", classify(payload));
        event(code, "OUT", null, "SENDING", "正在向已配置伙伴地址发送", hash, payload.length, id);
        final SynchronousAs2Channel channel;
        try {
            channel = channel(partner);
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
            var result = channel.send(URI.create(partner.getAs2Url()), payload, new SynchronousAs2Channel.ExchangeObserver() {
                public void request(String value) {
                    messageId.set(value);
                    try { exchanges.saveOutbound(new IAs2ExchangeRepository.Outbound(id,code,sourceEventId,value,Instant.now().toString(),payload)); }
                    catch (Exception e) { throw new IllegalStateException("发送原文存档失败",e); }
                }
                public void mdn(String value, SynchronousAs2Channel.HttpReply reply) {
                    try { exchanges.saveMdn(new IAs2ExchangeRepository.Mdn(id,code,"IN",Instant.now().toString(),reply.status(),reply.headers(),reply.body())); }
                    catch (Exception e) { throw new IllegalStateException("MDN原文存档失败",e); }
                }
            });
            return event(code, "OUT", result.messageId(), "MDN_VERIFIED", "签名/Original-Message-ID/MIC及processed回执通过；不代表997或业务接收", hash, payload.length, id);
        } catch (Exception e) {
            logFailure("as2-send-mdn", code, id, e);
            return event(code, "OUT", messageId.get(), "UNCONFIRMED", "未取得有效成功MDN，送达情况待核对；请勿自动重发", hash, payload.length, id);
        }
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
                if(original!=null)for(String flow:classify(original.payload()).docTypes())if(Set.of("850","855","856","846").contains(flow)) {
                    linkPortCommunication(value.partnerCode(),flow,value.id(),sent.sourceEventId());
                    capturePortCommunication(value.partnerCode(),flow,value.id());
                }
            }
        }
        for(String flow:metadata.docTypes()) if(Set.of("850","855","856","846").contains(flow)) capturePortCommunication(value.partnerCode(),flow,value.id());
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

    private synchronized Event event(String code, String direction, String msg, String status, String detail, String hash, int bytes, String id) throws Exception {
        Event value = new Event(id == null ? UUID.randomUUID().toString() : id, code, direction, msg, status, Instant.now().toString(), detail, hash, bytes);
        store.write("events/" + value.id() + ".json", value);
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
    public synchronized List<Event> events(String code) throws Exception {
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
