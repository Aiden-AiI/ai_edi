package com.yt.ai.domain.partner.service;

import com.yt.ai.domain.partner.adapter.repository.IPartnerRepository;
import com.yt.ai.domain.partner.model.entity.*;
import com.yt.ai.types.enums.EdiEnum;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.cert.*;
import java.security.cert.Certificate;
import java.time.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class PartnerConfigurationService {

    private static final long LIST_CACHE_TTL_NANOS = 5_000_000_000L;
    private static final long MISS_REFRESH_COOLDOWN_NANOS = 1_000_000_000L;

    private record CachedPartnerList(List<PartnerEntity> items, long loadedAtNanos) {}

    private final IPartnerRepository repository;

    private final java.util.concurrent.atomic.AtomicLong cacheEpoch = new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicLong lastMissRefreshNanos =
            new java.util.concurrent.atomic.AtomicLong(System.nanoTime() - MISS_REFRESH_COOLDOWN_NANOS);
    // 仅串行化慢速回源加载，不阻塞 create/update 失效缓存，避免冷却期未满或冷启动并发击穿 DB
    private final Object listLoadLock = new Object();

    private volatile CachedPartnerList listCache;

    public List<PartnerEntity> list() {
        CachedPartnerList cached = this.listCache;
        long now = System.nanoTime();
        if (cached != null && (now - cached.loadedAtNanos()) < LIST_CACHE_TTL_NANOS) {
            return cached.items();
        }
        return reloadList(false);
    }

    /** 入站按 AS2 身份未命中本地缓存时受冷却期保护地回源刷新，兼顾多实例实时性与防未知身份扫描穿透 DB。 */
    public List<PartnerEntity> refreshListOnMiss() {
        long now = System.nanoTime();
        long prev = lastMissRefreshNanos.get();
        // 无论缓存当前是否已填充，冷却期内一律不重置代际或清空缓存，防止并发未知身份造成缓存回填活锁
        if ((now - prev) >= MISS_REFRESH_COOLDOWN_NANOS
                && lastMissRefreshNanos.compareAndSet(prev, now)) {
            return reloadList(true);
        }
        return list();
    }

    private List<PartnerEntity> reloadList(boolean forceRefresh) {
        synchronized (listLoadLock) {
            CachedPartnerList current = this.listCache;
            long now = System.nanoTime();
            if (!forceRefresh && current != null && (now - current.loadedAtNanos()) < LIST_CACHE_TTL_NANOS) {
                return current.items();
            }
            // 记录读取前的代际号，若并发发生 create/update 则放弃回填旧快照，防止读-失效竞态污染缓存
            long epoch = cacheEpoch.get();
            List<PartnerEntity> fresh = List.copyOf(repository.listAll());
            if (cacheEpoch.get() == epoch) {
                this.listCache = new CachedPartnerList(fresh, now);
            }
            return fresh;
        }
    }

    public PartnerEntity get(String code) {
        return repository.findByCode(code).orElseThrow(() -> new NoSuchElementException("伙伴不存在"));
    }

    public PartnerEntity create(PartnerEntity entity) {
        validate(entity);
        repository.create(entity);
        cacheEpoch.incrementAndGet();
        this.listCache = null;
        return get(entity.getPartnerCode());
    }

    public PartnerEntity update(String code, PartnerEntity entity) {
        if (!code.equals(entity.getPartnerCode()))
            throw new IllegalArgumentException("伙伴编码不可修改");
        validate(entity);
        if (!repository.update(entity))
            throw new NoSuchElementException("伙伴不存在");
        cacheEpoch.incrementAndGet();
        this.listCache = null;
        return get(code);
    }

    private void required(String value, String label, int max) {
        if (value == null || value.isBlank() || value.length() > max)
            throw new IllegalArgumentException(label + "不能为空且不能超过 " + max + " 个字符");
    }

    private void validate(PartnerEntity p) {
        required(p.getPartnerCode(), "伙伴编码", 32);
        if (!p.getPartnerCode().matches("[A-Za-z0-9_-]+"))
            throw new IllegalArgumentException("伙伴编码只允许字母、数字、下划线和短横线");
        required(p.getPartnerName(), "伙伴名称", 128);
        required(p.getAs2Id(), "伙伴 AS2 ID", 128);
        required(p.getSelfAs2Id(), "本方 AS2 ID", 128);
        if (!p.getAs2Id().matches("[!-~]+") || !p.getSelfAs2Id().matches("[!-~]+"))
            throw new IllegalArgumentException("AS2 ID 必须为无空格 ASCII 字符");
        required(p.getAs2Url(), "伙伴接收地址", 512);
        URI uri;
        try {
            uri = URI.create(p.getAs2Url());
        } catch (Exception e) {
            throw new IllegalArgumentException("伙伴接收地址无效");
        }
        if (!List.of("http", "https").contains(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null || uri.getFragment() != null)
            throw new IllegalArgumentException("伙伴接收地址必须为不含密码或片段的 HTTP / HTTPS 地址");
        com.yt.ai.domain.security.OutboundUrlGuard.validateAtSave(p.getAs2Url(), true);
        if (p.getStatus() == null || p.getMode() == null || p.getMdnMode() == null)
            throw new IllegalArgumentException("状态、模式与 MDN 必须明确选择");
        if (!Set.of("SHA-256", "SHA-384", "SHA-512").contains(Objects.toString(p.getSignAlgorithm(), "")))
            throw new IllegalArgumentException("签名算法不受支持");
        if (!Set.of("AES128_CBC", "AES256_CBC").contains(Objects.toString(p.getEncryptAlgorithm(), "")))
            throw new IllegalArgumentException("加密算法不受支持");
        if (p.getConnectTimeoutMs() < 1000 || p.getConnectTimeoutMs() > 600000 || p.getReadTimeoutMs() < 1000 || p.getReadTimeoutMs() > 3600000)
            throw new IllegalArgumentException("连接超时需为 1000～600000ms，响应超时需为 1000～3600000ms");
        // AS2 interoperability can be configured before the X12 implementation guide is available.
        p.setIsaQualifier(Objects.toString(p.getIsaQualifier(), ""));
        p.setSelfIsaQualifier(Objects.toString(p.getSelfIsaQualifier(), ""));
        p.setIsaId(Objects.toString(p.getIsaId(), ""));
        p.setSelfIsaId(Objects.toString(p.getSelfIsaId(), ""));
        p.setGsId(Objects.toString(p.getGsId(), ""));
        p.setSelfGsId(Objects.toString(p.getSelfGsId(), ""));
        List<String> x12Ids = List.of(p.getIsaId(), p.getSelfIsaId(), p.getGsId(), p.getSelfGsId());
        if (x12Ids.stream().anyMatch(id -> !id.isBlank())) {
            required(p.getIsaQualifier(), "伙伴 ISA 限定符", 2);
            required(p.getSelfIsaQualifier(), "本方 ISA 限定符", 2);
            if (p.getIsaQualifier().length() != 2 || p.getSelfIsaQualifier().length() != 2)
                throw new IllegalArgumentException("ISA 限定符必须为 2 位");
            for (String id : x12Ids) {
                required(id, "ISA / GS ID", 15);
                if (!id.matches("[!-~]+"))
                    throw new IllegalArgumentException("ISA / GS ID 必须为无空格 ASCII 字符");
            }
        } else {
            if (!p.getIsaQualifier().isEmpty() && p.getIsaQualifier().length() != 2 || !p.getSelfIsaQualifier().isEmpty() && p.getSelfIsaQualifier().length() != 2)
                throw new IllegalArgumentException("ISA 限定符留空或填写2位");
            if (x12Ids.stream().anyMatch(id -> !id.isEmpty()))
                throw new IllegalArgumentException("未配置 X12 时 ISA / GS ID 请留空，不能填空格");
        }
        if (!"00401".equals(p.getX12Version()) || !"004010".equals(p.getGsVersion()))
            throw new IllegalArgumentException("当前仅支持 X12 004010（ISA12 为 00401）");
        if (!Set.of("T", "P").contains(Objects.toString(p.getUsageIndicator(), "")))
            throw new IllegalArgumentException("X12 标识必须为 T 或 P");
        char[] ds = { p.getElementSeparator(), p.getSegmentTerminator(), p.getComponentSeparator() };
        if (ds[0] == ds[1] || ds[0] == ds[2] || ds[1] == ds[2])
            throw new IllegalArgumentException("三个分隔符必须不同");
        for (char d : ds) if (d < 33 || d > 126 || Character.isLetterOrDigit(d))
            throw new IllegalArgumentException("分隔符必须为可打印 ASCII 标点");
        if (p.getPlatformChannel() != null && p.getPlatformChannel().length() > 64)
            throw new IllegalArgumentException("渠道编码不能超过64位");
    }

    public List<CertificateEntity> certificates(String code) {
        get(code);
        return repository.listCertificates(code);
    }

    public CertificateEntity uploadCertificate(String code, byte[] data, EdiEnum.CertStatus status) {
        get(code);
        if (status != EdiEnum.CertStatus.ACTIVE && status != EdiEnum.CertStatus.PARALLEL)
            throw new IllegalArgumentException("新证书状态需为 ACTIVE 或 PARALLEL");
        if (data.length == 0 || data.length > 65536)
            throw new IllegalArgumentException("公钥证书大小须为 1～65536 字节");
        if (new String(data, StandardCharsets.US_ASCII).contains("PRIVATE KEY"))
            throw new IllegalArgumentException("此入口仅接受公钥证书，不能上传私钥");
        CertificateEntity result;
        try {
            Collection<? extends Certificate> parsed = CertificateFactory.getInstance("X.509").generateCertificates(new ByteArrayInputStream(data));
            if (parsed.size() != 1)
                throw new IllegalArgumentException("每次只能上传一张 X.509 公钥证书");
            X509Certificate cert = (X509Certificate) parsed.iterator().next();
            cert.checkValidity();
            byte[] encoded = cert.getEncoded();
            CertificateEntity c = CertificateEntity.builder().partnerCode(code).usage(EdiEnum.CertUsage.PARTNER_PUBLIC).status(status).subjectDn(cert.getSubjectX500Principal().getName()).issuerDn(cert.getIssuerX500Principal().getName()).serialNumber(cert.getSerialNumber().toString(16)).fingerprintSha256(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(encoded))).notBefore(LocalDateTime.ofInstant(cert.getNotBefore().toInstant(), ZoneOffset.UTC)).notAfter(LocalDateTime.ofInstant(cert.getNotAfter().toInstant(), ZoneOffset.UTC)).certPem("-----BEGIN CERTIFICATE-----\n" + Base64.getMimeEncoder(64, new byte[] { 10 }).encodeToString(encoded) + "\n-----END CERTIFICATE-----\n").build();
            result = c;
        } catch (CertificateExpiredException e) {
            throw new IllegalArgumentException("证书已过期");
        } catch (CertificateNotYetValidException e) {
            throw new IllegalArgumentException("证书尚未生效");
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("无法解析 X.509 公钥证书，请上传 PEM / DER / CER 文件");
        }
        repository.saveCertificate(result);
        return result;
    }

    public List<PartnerRule> rules(String code) {
        get(code);
        return repository.listRules(code);
    }

    public PartnerRule saveRule(String code, PartnerRule rule) {
        get(code);
        if (rule.getDocType() == null || !Set.of("850", "855", "856", "846", "810", "997").contains(rule.getDocType()))
            throw new IllegalArgumentException("单据类型无效");
        required(rule.getRuleKey(), "规则键", 64);
        required(rule.getRuleValue(), "规则值", 512);
        if (!rule.getRuleKey().matches("[A-Z][A-Z0-9_]*"))
            throw new IllegalArgumentException("规则键须为大写字母、数字和下划线");
        if (rule.getRemark() != null && rule.getRemark().length() > 256)
            throw new IllegalArgumentException("备注不能超过256位");
        repository.saveRule(code, rule);
        return rule;
    }
}
