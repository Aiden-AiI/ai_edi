package com.yt.ai.ops;

import com.yt.ai.as2.As2Runtime;
import com.yt.ai.config.OpsSettings;
import com.yt.ai.domain.alert.model.AlertModels.AlertCategory;
import com.yt.ai.domain.alert.model.AlertModels.AlertMessage;
import com.yt.ai.domain.alert.model.AlertModels.AlertSeverity;
import com.yt.ai.domain.alert.model.AlertModels.CertificateExpiryItem;
import com.yt.ai.domain.alert.service.AlertDedupPolicy;
import com.yt.ai.domain.partner.model.entity.CertificateEntity;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.types.enums.EdiEnum;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** 证书到期巡检服务：扫描本方 AS2 PKCS12 身份与全部交易伙伴 X.509 公钥，按 30/7/1 天/已过期档位预警。 */
@Slf4j
@Service
public class CertificateExpiryScanner {

    public record ScanResult(
            long scannedAt,
            int totalCertificates,
            int expiredCount,
            int within1dCount,
            int within7dCount,
            int within30dCount,
            int alertsTriggered,
            List<CertificateExpiryItem> items) {}

    private final As2Runtime as2;
    private final PartnerConfigurationService partners;
    private final AlertDispatchService alerts;
    private final OpsSettings settings;
    private final Clock clock;
    private final String instanceOwner = "ops-cert-" + java.util.UUID.randomUUID();
    private volatile com.yt.ai.as2.Order850Database orderQueue;

    @Autowired(required = false)
    void attachOrderQueue(com.yt.ai.as2.Order850Database orderQueue) {
        this.orderQueue = orderQueue;
    }

    @Autowired
    public CertificateExpiryScanner(
            As2Runtime as2,
            PartnerConfigurationService partners,
            AlertDispatchService alerts,
            OpsSettings settings) {
        this(as2, partners, alerts, settings, Clock.systemUTC());
    }

    public CertificateExpiryScanner(
            As2Runtime as2,
            PartnerConfigurationService partners,
            AlertDispatchService alerts,
            OpsSettings settings,
            Clock clock) {
        this.as2 = as2;
        this.partners = partners;
        this.alerts = alerts;
        this.settings = settings;
        this.clock = clock;
    }

    @Scheduled(cron = "${edi.ops.cert-scan-cron:0 0 8 * * ?}")
    public void scheduledScan() {
        var queue = this.orderQueue;
        if (queue != null && !queue.acquireReceive("ops:cert-scan", instanceOwner, 120_000L)) {
            return;
        }
        try {
            ScanResult result = scan(true);
            log.info(
                    "证书到期巡检完成 total={} expired={} <=1d={} <=7d={} <=30d={} triggered={}",
                    result.totalCertificates(),
                    result.expiredCount(),
                    result.within1dCount(),
                    result.within7dCount(),
                    result.within30dCount(),
                    result.alertsTriggered());
        } catch (Exception ex) {
            log.warn("定时证书巡检失败: {}", ex.getMessage());
        } finally {
            if (queue != null) queue.releaseSlots(instanceOwner);
        }
    }

    public ScanResult scan(boolean emitAlerts) {
        Instant now = clock.instant();
        var items = new ArrayList<CertificateExpiryItem>();

        collectSelfCert(now, items);
        collectPartnerCerts(now, items);

        items.sort(Comparator.comparingLong(CertificateExpiryItem::daysRemaining)
                .thenComparing(CertificateExpiryItem::partnerCode));

        int expired = 0;
        int d1 = 0;
        int d7 = 0;
        int d30 = 0;
        int triggered = 0;
        int warnDays = Math.max(1, settings.getCertWarnDays());

        for (CertificateExpiryItem item : items) {
            switch (item.alertBucket()) {
                case "EXPIRED" -> expired++;
                case "1D" -> d1++;
                case "7D" -> d7++;
                case "30D" -> d30++;
                default -> {}
            }
            if (emitAlerts && !"OK".equals(item.alertBucket()) && item.daysRemaining() <= warnDays) {
                AlertSeverity severity = ("EXPIRED".equals(item.alertBucket()) || "1D".equals(item.alertBucket()))
                        ? AlertSeverity.CRITICAL
                        : AlertSeverity.WARN;
                String dedupKey = "CERT:" + item.subjectId() + ":" + item.alertBucket();
                String title = "EXPIRED".equals(item.alertBucket())
                        ? "AS2 证书已过期：" + item.partnerCode()
                        : "AS2 证书即将到期（" + item.alertBucket() + "）：" + item.partnerCode();
                String body = "主体类型：" + ("SELF".equals(item.ownerType()) ? "本方 AS2 私钥" : "伙伴公钥")
                        + "\n交易伙伴：" + item.partnerCode()
                        + "\n证书主体：" + item.subjectName()
                        + "\n指纹：" + item.fingerprintSha256()
                        + "\n过期时间：" + item.expiresAt()
                        + "\n剩余天数：" + item.daysRemaining();
                alerts.dispatch(new AlertMessage(
                        AlertCategory.CERT_EXPIRY,
                        severity,
                        item.partnerCode(),
                        "CERT",
                        "CERT_" + item.alertBucket(),
                        title,
                        body,
                        dedupKey,
                        "#/alerts"));
                triggered++;
            }
        }

        return new ScanResult(
                now.toEpochMilli(),
                items.size(),
                expired,
                d1,
                d7,
                d30,
                triggered,
                List.copyOf(items));
    }

    private void collectSelfCert(Instant now, List<CertificateExpiryItem> items) {
        try {
            As2Runtime.SelfCertificatesView certs = as2.selfCertificates();
            As2Runtime.SelfView self = certs != null && certs.active() != null ? certs.active() : as2.self();
            if (self == null || !self.configured() || self.expiresAt() == null || self.expiresAt().isBlank()) {
                return;
            }
            Instant expiresAt = Instant.parse(self.expiresAt());
            long days = daysBetweenSigned(now, expiresAt);
            String as2Id = safeText(self.as2Id(), "SELF");
            items.add(new CertificateExpiryItem(
                    "SELF:" + as2Id,
                    "SELF",
                    "SELF",
                    as2Id,
                    safeText(self.fingerprint(), ""),
                    "ACTIVE",
                    expiresAt,
                    days,
                    AlertDedupPolicy.certBucket(days)));
            if (certs != null) {
                addSelfSlot(now, as2Id, certs.next(), items);
                addSelfSlot(now, as2Id, certs.previous(), items);
            }
        } catch (Exception ex) {
            log.warn("读取本方 AS2 证书到期时间失败: {}", ex.getMessage());
        }
    }

    private void addSelfSlot(Instant now, String as2Id, As2Runtime.SelfCertSlot slot, List<CertificateExpiryItem> items) {
        if (slot == null || slot.expiresAt() == null || slot.expiresAt().isBlank()) {
            return;
        }
        Instant expiresAt = Instant.parse(slot.expiresAt());
        long days = daysBetweenSigned(now, expiresAt);
        items.add(new CertificateExpiryItem(
                "SELF:" + as2Id + ":" + slot.slot(),
                "SELF",
                "SELF",
                as2Id + " (" + slot.slot() + ")",
                safeText(slot.fingerprint(), ""),
                slot.slot(),
                expiresAt,
                days,
                AlertDedupPolicy.certBucket(days)));
    }

    private void collectPartnerCerts(Instant now, List<CertificateExpiryItem> items) {
        List<PartnerEntity> allPartners = partners.list();
        if (allPartners == null) {
            return;
        }
        for (PartnerEntity partner : allPartners) {
            String code = partner.getPartnerCode();
            List<CertificateEntity> certs = partners.certificates(code);
            if (certs == null) {
                continue;
            }
            for (CertificateEntity cert : certs) {
                if (cert.getNotAfter() == null || cert.getStatus() == EdiEnum.CertStatus.RETIRED) {
                    continue;
                }
                LocalDateTime notAfter = cert.getNotAfter();
                Instant expiresAt = notAfter.toInstant(ZoneOffset.UTC);
                long days = daysBetweenSigned(now, expiresAt);
                String certId = cert.getId() == null ? safeText(cert.getFingerprintSha256(), "unknown") : String.valueOf(cert.getId());
                items.add(new CertificateExpiryItem(
                        "PARTNER:" + code + ":" + certId,
                        "PARTNER",
                        code,
                        safeText(cert.getSubjectDn(), partner.getPartnerName()),
                        safeText(cert.getFingerprintSha256(), ""),
                        cert.getStatus() == null ? "UNKNOWN" : cert.getStatus().name(),
                        expiresAt,
                        days,
                        AlertDedupPolicy.certBucket(days)));
            }
        }
    }

    static long daysBetweenSigned(Instant now, Instant expiresAt) {
        Duration d = Duration.between(now, expiresAt);
        if (d.isNegative()) {
            return Math.min(-1L, d.toDays());
        }
        return d.toDays();
    }

    private static String safeText(String val, String fallback) {
        return val == null || val.isBlank() ? Objects.toString(fallback, "") : val.trim();
    }
}
