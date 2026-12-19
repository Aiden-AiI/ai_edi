package com.yt.ai.inventory846;

import com.yt.ai.as2.Order850Database;
import com.yt.ai.config.As2Settings;
import com.yt.ai.domain.alert.model.AlertModels.AlertCategory;
import com.yt.ai.domain.alert.model.AlertModels.AlertMessage;
import com.yt.ai.domain.alert.model.AlertModels.AlertSeverity;
import com.yt.ai.domain.governance.model.RbacModels;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.inventory846.adapter.repository.IInventory846ImapRepository;
import com.yt.ai.domain.inventory846.model.Inventory846ImapModels.*;
import com.yt.ai.domain.inventory846.port.ImapMailClient;
import com.yt.ai.domain.inventory846.port.ImapMailClient.*;
import com.yt.ai.domain.inventory846.service.Inventory846ImapRouter;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.infrastructure.security.CredentialCipher;
import com.yt.ai.infrastructure.transport.as2.BoundedInputStream;
import com.yt.ai.ops.AlertDispatchService;
import com.yt.ai.ops.ExceptionHubService;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.util.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** 846 邮箱附件（IMAP）轮询接入、主题路由、隔离区人工分派与安全游标服务。 */
@Slf4j
@Service
public class Inventory846ImapService {

    public record ChannelView(
            String id,
            String name,
            String host,
            int port,
            String sslMode,
            String username,
            boolean passwordConfigured,
            String folder,
            int pollIntervalSeconds,
            List<String> allowedSenders,
            List<String> allowedExtensions,
            long maxAttachmentBytes,
            List<SubjectRouteRule> subjectRules,
            boolean enabled,
            String updatedBy,
            long updatedAt,
            Long uidValidity,
            Long lastUid,
            Long cursorUpdatedAt) {}

    public record ChannelRequest(
            String id,
            String name,
            String host,
            Integer port,
            SslMode sslMode,
            String username,
            String password,
            String folder,
            Integer pollIntervalSeconds,
            List<String> allowedSenders,
            List<String> allowedExtensions,
            Long maxAttachmentBytes,
            List<SubjectRouteRule> subjectRules,
            boolean enabled) {}

    public record TestResult(boolean success, String detail) {}

    public record PollSummary(String channelId, int processedMails, int ingestedFiles, int quarantinedFiles, String detail) {}

    private final IInventory846ImapRepository repository;
    private final ImapMailClient mailClient;
    private final Inventory846Service inventory846;
    private final PartnerConfigurationService partners;
    private final Order850Database slots;
    private final CredentialCipher cipher;
    private final Path stagingDir;
    private final Clock clock;

    private volatile ExceptionHubService exceptionHub;
    private volatile AlertDispatchService alerts;

    @Autowired
    public Inventory846ImapService(
            IInventory846ImapRepository repository,
            ImapMailClient mailClient,
            Inventory846Service inventory846,
            PartnerConfigurationService partners,
            @Autowired(required = false) Order850Database slots,
            As2Settings settings) {
        this(repository, mailClient, inventory846, partners, slots, settings, Clock.systemUTC());
    }

    public Inventory846ImapService(
            IInventory846ImapRepository repository,
            ImapMailClient mailClient,
            Inventory846Service inventory846,
            PartnerConfigurationService partners,
            Order850Database slots,
            As2Settings settings,
            Clock clock) {
        this.repository = repository;
        this.mailClient = mailClient;
        this.inventory846 = inventory846;
        this.partners = partners;
        this.slots = slots;
        // Fail-Closed：严禁硬编码回退密钥，未配置>=16位主密钥时在加解密操作拒绝执行（不阻塞无IMAP场景的上下文启动）
        String secret = Objects.toString(settings.effectiveCredentialKey(), "");
        String prevSecret = Objects.toString(settings.effectiveCredentialPreviousKey(), "");
        this.cipher = secret.length() >= 16 ? new CredentialCipher("edi-846-imap", secret, prevSecret) : null;
        this.stagingDir = Path.of(settings.getDataDir(), "imap846-quarantine");
        this.clock = clock;
    }

    private volatile boolean allowPlainSsl = false;

    @org.springframework.beans.factory.annotation.Value("${edi.inventory846.imap.allow-plain:false}")
    void setAllowPlainSsl(boolean allowPlainSsl) {
        this.allowPlainSsl = allowPlainSsl;
    }

    private final java.util.concurrent.ConcurrentHashMap<String, Long> lastPollAt =
            new java.util.concurrent.ConcurrentHashMap<>();

    @Autowired(required = false)
    public void attachOpsHooks(ExceptionHubService exceptionHub, AlertDispatchService alerts) {
        this.exceptionHub = exceptionHub;
        this.alerts = alerts;
    }

    public List<ChannelView> listChannels() {
        return repository.listChannels(RbacModels.DEFAULT_ORG_ID).stream().map(this::toView).toList();
    }

    public ChannelView upsertChannel(ChannelRequest req, String operator) {
        if (req == null) throw new IllegalArgumentException("IMAP通道配置不能为空");
        String name = trim(req.name());
        String host = trim(req.host());
        String username = trim(req.username());
        String folder = trim(req.folder()).isEmpty() ? "INBOX" : trim(req.folder());
        if (name.isEmpty() || name.length() > 128) throw new IllegalArgumentException("通道名称须为1至128字符");
        if (host.isEmpty() || host.length() > 255) throw new IllegalArgumentException("IMAP主机不能为空");
        if (username.isEmpty() || username.length() > 255) throw new IllegalArgumentException("IMAP用户名不能为空");
        int port = req.port() == null ? 993 : req.port();
        if (port < 1 || port > 65535) throw new IllegalArgumentException("IMAP端口须在1至65535之间");
        SslMode sslMode = req.sslMode() == null ? SslMode.IMAPS : req.sslMode();
        if (sslMode == SslMode.PLAIN && !allowPlainSsl) {
            throw new IllegalArgumentException("安全策略禁止使用明文 IMAP（PLAIN），请使用 IMAPS 或 STARTTLS");
        }
        int pollSec = req.pollIntervalSeconds() == null ? 120 : Math.max(15, Math.min(86400, req.pollIntervalSeconds()));
        long maxBytes = req.maxAttachmentBytes() == null ? 64L * 1024 * 1024 : req.maxAttachmentBytes();
        if (maxBytes < 1024 || maxBytes > 256L * 1024 * 1024) {
            throw new IllegalArgumentException("附件大小上限须在1KiB至256MiB之间");
        }
        List<String> senders = sanitizeList(req.allowedSenders());
        if (senders.isEmpty()) throw new IllegalArgumentException("发件人白名单不能为空");
        List<String> exts = sanitizeList(req.allowedExtensions());
        if (exts.isEmpty()) exts = List.of(".csv");
        Inventory846ImapRouter.validateSubjectRules(req.subjectRules());
        for (var r : req.subjectRules()) {
            partners.get(r.partnerCode().trim());
        }
        validateImapHost(host);

        String id = trim(req.id());
        Optional<ImapChannel> existing = id.isEmpty()
                ? Optional.empty()
                : repository.findChannel(RbacModels.DEFAULT_ORG_ID, id);
        String encPwd;
        if (req.password() != null && !req.password().isBlank()) {
            encPwd = encryptPassword(req.password());
        } else if (existing.isPresent() && !existing.get().encryptedPassword().isBlank()) {
            ImapChannel prev = existing.get();
            boolean endpointChanged = !Objects.equals(prev.host(), host)
                    || prev.port() != port
                    || !Objects.equals(prev.username(), username)
                    || (prev.sslMode() != SslMode.PLAIN && sslMode == SslMode.PLAIN);
            if (endpointChanged) {
                throw new IllegalArgumentException("修改IMAP服务器、端口、账号或降级加密模式时必须重新输入邮箱密码");
            }
            encPwd = requireCipher().needsReencrypt(prev.encryptedPassword())
                    ? encryptPassword(decryptPassword(prev.encryptedPassword()))
                    : prev.encryptedPassword();
        } else {
            throw new IllegalArgumentException("新建IMAP通道必须提供邮箱密码或授权码");
        }

        String finalId = id.isEmpty() ? UUID.randomUUID().toString() : id;
        String actor = trim(operator).isEmpty() ? "system" : trim(operator);
        ImapChannel saved = repository.upsertChannel(new ImapChannel(
                finalId, RbacModels.DEFAULT_ORG_ID, name, host, port, sslMode, username, encPwd,
                folder, pollSec, senders, exts, maxBytes, List.copyOf(req.subjectRules()),
                req.enabled(), actor, clock.millis()));
        return toView(saved);
    }

    public void deleteChannel(String id) {
        String cleanId = trim(id);
        repository.findChannel(RbacModels.DEFAULT_ORG_ID, cleanId)
                .orElseThrow(() -> new NoSuchElementException("IMAP通道不存在: " + cleanId));
        repository.deleteChannel(RbacModels.DEFAULT_ORG_ID, cleanId);
    }

    public TestResult testChannel(String id) {
        ImapChannel ch = requireChannel(id);
        try {
            validateImapHost(ch.host());
            mailClient.testConnection(toSpec(ch));
            return new TestResult(true, "连接并打开文件夹 " + ch.folder() + " 成功");
        } catch (Exception ex) {
            return new TestResult(false, "IMAP连接测试失败（" + ex.getClass().getSimpleName() + "）");
        }
    }

    @Scheduled(fixedDelayString = "${edi.inventory846.imap-poll-ms:30000}")
    public int pollAllEnabledChannels() {
        int total = 0;
        long now = clock.millis();
        for (ImapChannel ch : repository.listChannels(RbacModels.DEFAULT_ORG_ID)) {
            if (!ch.enabled()) continue;
            Long prev = lastPollAt.get(ch.id());
            if (prev != null && now - prev < ch.pollIntervalSeconds() * 1000L) {
                continue;
            }
            lastPollAt.put(ch.id(), now);
            try {
                total += pollChannelInternal(ch).ingestedFiles();
            } catch (Exception ex) {
                log.warn("轮询846 IMAP通道失败 channel={}: {}", ch.id(), ex.getMessage());
            }
        }
        return total;
    }

    public PollSummary pollChannel(String id) {
        return pollChannelInternal(requireChannel(id));
    }

    private PollSummary pollChannelInternal(ImapChannel ch) {
        String owner = UUID.randomUUID().toString();
        boolean locked = false;
        if (slots != null) {
            locked = slots.acquireReceive("imap846:" + ch.id(), owner, 120_000L);
            if (!locked) {
                return new PollSummary(ch.id(), 0, 0, 0, "通道正由其他节点轮询，已跳过");
            }
        }
        MailboxBatch batch = null;
        try {
            Optional<ImapCursor> cursorOpt = repository.findCursor(ch.id(), ch.folder());
            long afterUid = cursorOpt.map(ImapCursor::lastUid).orElse(0L);
            ConnectionSpec spec = toSpec(ch);
            batch = mailClient.fetchSinceUid(spec, afterUid, 50);
            if (cursorOpt.isPresent() && cursorOpt.get().uidValidity() != batch.uidValidity()) {
                batch.close();
                batch = null;
                afterUid = 0L;
                batch = mailClient.fetchSinceUid(spec, 0L, 50);
            }
            int mails = 0, ingested = 0, quarantined = 0;
            for (FetchedMail mail : batch.messages()) {
                if (mail.uid() <= afterUid) continue;
                mails++;
                if (!Inventory846ImapRouter.isSenderAllowed(mail.senderEmail(), ch.allowedSenders())) {
                    saveQuarantine(UUID.randomUUID().toString(), ch, batch.uidValidity(), mail, 0, "", 0L, "",
                            QuarantineReason.UNTRUSTED_SENDER, List.of(), "发件人不在白名单: " + mail.senderEmail());
                    quarantined++;
                    advanceCursor(ch, batch.uidValidity(), mail.uid());
                    continue;
                }
                boolean ok = true;
                for (AttachmentPart att : mail.attachments() == null ? List.<AttachmentPart>of() : mail.attachments()) {
                    if (att.inline() && Objects.toString(att.contentType(), "").toLowerCase().startsWith("image/")) {
                        continue;
                    }
                    if (!Inventory846ImapRouter.isExtensionAllowed(att.filename(), ch.allowedExtensions())) {
                        saveQuarantine(UUID.randomUUID().toString(), ch, batch.uidValidity(), mail, att.index(),
                                att.filename(), att.sizeHint(), "", QuarantineReason.INVALID_ATTACHMENT, List.of(),
                                "附件扩展名不在允许列表: " + att.filename());
                        quarantined++;
                        continue;
                    }
                    Files.createDirectories(stagingDir);
                    Path tmp = Files.createTempFile(stagingDir, "imap846-", ".csv");
                    try {
                        long size;
                        try (InputStream raw = att.streamSupplier().open();
                                BoundedInputStream bounded = new BoundedInputStream(raw, ch.maxAttachmentBytes());
                                OutputStream out = Files.newOutputStream(tmp)) {
                            size = bounded.transferTo(out);
                        } catch (BoundedInputStream.PayloadTooLargeException overflow) {
                            String reason = overflow.maxBytes() == ch.maxAttachmentBytes()
                                    ? "附件超过大小上限(" + ch.maxAttachmentBytes() + " bytes)"
                                    : "邮件附件总暂存大小超过单轮上限(" + overflow.maxBytes() + " bytes)，已隔离防阻塞";
                            saveQuarantine(UUID.randomUUID().toString(), ch, batch.uidValidity(), mail, att.index(),
                                    att.filename(), att.sizeHint(), "", QuarantineReason.INVALID_ATTACHMENT, List.of(),
                                    reason);
                            quarantined++;
                            continue;
                        }
                        if (size <= 0) {
                            saveQuarantine(UUID.randomUUID().toString(), ch, batch.uidValidity(), mail, att.index(),
                                    att.filename(), 0L, "", QuarantineReason.INVALID_ATTACHMENT, List.of(), "附件内容为空");
                            quarantined++;
                            continue;
                        }
                        var route = Inventory846ImapRouter.routeBySubject(mail.subject(), ch.subjectRules());
                        if (!route.uniqueMatch()) {
                            String qid = UUID.randomUUID().toString();
                            String staged = stageFile(qid, tmp);
                            String detail = route.quarantineReason() == QuarantineReason.MULTI_MATCH
                                    ? "主题同时命中多个伙伴规则: " + String.join(", ", route.matchedPartners())
                                    : "主题未命中任何伙伴正则规则，系统绝不自动猜测";
                            var savedQ = saveQuarantine(qid, ch, batch.uidValidity(), mail, att.index(), att.filename(), size,
                                    staged, route.quarantineReason(), route.matchedPartners(), detail);
                            if (!qid.equals(savedQ.id())) {
                                Files.deleteIfExists(Path.of(staged));
                            }
                            quarantined++;
                            continue;
                        }
                        String idemKey = Inventory846ImapRouter.deterministicIdempotencyKey(
                                ch.id(), ch.folder(), batch.uidValidity(), mail.uid(), att.index());
                        String safeName = Inventory846ImapRouter.sanitizeCsvFilename(att.filename(), mail.uid(), att.index());
                        try (InputStream in = Files.newInputStream(tmp)) {
                            inventory846.receive(route.partnerCode(), safeName, idemKey, null, size, in);
                            ingested++;
                        } catch (IllegalArgumentException | NoSuchElementException deterministic) {
                            String qid = UUID.randomUUID().toString();
                            String staged = stageFile(qid, tmp);
                            var savedQ = saveQuarantine(qid, ch, batch.uidValidity(), mail, att.index(), att.filename(), size,
                                    staged, QuarantineReason.PROCESS_ERROR, List.of(route.partnerCode()),
                                    "业务校验拦截（已隔离防阻塞）：" + Objects.toString(deterministic.getMessage(), deterministic.getClass().getSimpleName()));
                            if (!qid.equals(savedQ.id())) {
                                Files.deleteIfExists(Path.of(staged));
                            }
                            quarantined++;
                        } catch (Exception ex) {
                            log.warn("846 IMAP投递失败，暂停推进游标等待下次幂等重试 channel={} uid={}: {}",
                                    ch.id(), mail.uid(), ex.getMessage());
                            ok = false;
                            break;
                        }
                    } finally {
                        Files.deleteIfExists(tmp);
                    }
                }
                if (!ok) {
                    return new PollSummary(ch.id(), mails, ingested, quarantined, "部分附件投递暂时失败，游标未推进，下次轮询将幂等重试");
                }
                advanceCursor(ch, batch.uidValidity(), mail.uid());
            }
            return new PollSummary(ch.id(), mails, ingested, quarantined, "轮询完成");
        } catch (Exception ex) {
            throw new IllegalStateException("轮询IMAP邮箱失败: " + Objects.toString(ex.getMessage(), ex.getClass().getSimpleName()), ex);
        } finally {
            if (batch != null) {
                try {
                    batch.close();
                } catch (Exception ignored) {
                }
            }
            if (locked && slots != null) {
                slots.releaseSlots(owner);
            }
        }
    }

    public QuarantinePage pageQuarantine(QuarantineStatus status, int page, int size) {
        if (page < 1 || page > 100000 || size < 1 || size > 100) {
            throw new IllegalArgumentException("分页参数无效");
        }
        return repository.pageQuarantine(RbacModels.DEFAULT_ORG_ID, status, page, size);
    }

    public ImapQuarantineRecord assignQuarantine(
            AdminPrincipal principal, String id, String targetPartnerCode, String note) throws Exception {
        String partner = trim(targetPartnerCode);
        if (partner.isEmpty()) throw new IllegalArgumentException("请指定目标交易伙伴编码");
        if (principal != null && !principal.allPartners() && !principal.partnerScopes().contains(partner)) {
            throw new com.yt.ai.ops.OpsForbiddenException("无权向交易伙伴 " + partner + " 指派隔离库存文件");
        }
        partners.get(partner);
        ImapQuarantineRecord rec = repository.findQuarantine(RbacModels.DEFAULT_ORG_ID, trim(id))
                .orElseThrow(() -> new NoSuchElementException("隔离记录不存在: " + id));
        if (rec.status() != QuarantineStatus.OPEN) {
            throw new IllegalStateException("仅 OPEN 状态的隔离记录可执行人工指派");
        }
        if (rec.stagedPath() == null || rec.stagedPath().isBlank()) {
            throw new IllegalStateException("该隔离记录无暂存附件文件，无法投递");
        }
        Path staged = Path.of(rec.stagedPath());
        if (!Files.isRegularFile(staged)) {
            throw new IllegalStateException("暂存附件文件已不存在，无法重新投递");
        }
        long size = Files.size(staged);
        String idemKey = Inventory846ImapRouter.deterministicIdempotencyKey(
                rec.channelId(), rec.folder(), rec.uidValidity(), rec.mailUid(), rec.attachmentIndex());
        String safeName = Inventory846ImapRouter.sanitizeCsvFilename(rec.attachmentName(), rec.mailUid(), rec.attachmentIndex());
        String jobId;
        try (InputStream in = Files.newInputStream(staged)) {
            jobId = inventory846.receive(partner, safeName, idemKey, null, size, in).id();
        }
        String actor = principal == null ? "system" : principal.account();
        var resolved = repository.resolveQuarantine(
                        RbacModels.DEFAULT_ORG_ID, rec.id(), QuarantineStatus.ASSIGNED, partner, jobId, "",
                        actor, trim(note).isEmpty() ? "人工指派伙伴并重新投递" : trim(note), clock.millis())
                .orElseThrow(() -> new IllegalStateException("隔离记录状态已并发变化，请刷新"));
        Files.deleteIfExists(staged);
        return resolved;
    }

    public ImapQuarantineRecord discardQuarantine(AdminPrincipal principal, String id, String note) throws IOException {
        ImapQuarantineRecord rec = repository.findQuarantine(RbacModels.DEFAULT_ORG_ID, trim(id))
                .orElseThrow(() -> new NoSuchElementException("隔离记录不存在: " + id));
        if (rec.status() != QuarantineStatus.OPEN) {
            throw new IllegalStateException("仅 OPEN 状态的隔离记录可执行丢弃");
        }
        String actor = principal == null ? "system" : principal.account();
        var resolved = repository.resolveQuarantine(
                        RbacModels.DEFAULT_ORG_ID, rec.id(), QuarantineStatus.DISCARDED, "", "", "",
                        actor, trim(note).isEmpty() ? "人工确认丢弃" : trim(note), clock.millis())
                .orElseThrow(() -> new IllegalStateException("隔离记录状态已并发变化，请刷新"));
        if (rec.stagedPath() != null && !rec.stagedPath().isBlank()) {
            Files.deleteIfExists(Path.of(rec.stagedPath()));
        }
        return resolved;
    }

    private ImapQuarantineRecord saveQuarantine(
            String id, ImapChannel ch, long uidValidity, FetchedMail mail, int attIdx, String attName,
            long bytes, String stagedPath, QuarantineReason reason, List<String> matched, String detail) {
        long now = clock.millis();
        var saved = repository.upsertQuarantine(new ImapQuarantineRecord(
                id, RbacModels.DEFAULT_ORG_ID, ch.id(), ch.folder(), uidValidity, mail.uid(), attIdx,
                mail.senderEmail(), mail.subject(), attName, bytes, stagedPath, reason, matched,
                detail, QuarantineStatus.OPEN, "", "", "", "", now, now));
        String partnerTag = matched.size() == 1 ? matched.get(0) : "_IMAP";
        if (exceptionHub != null) {
            try {
                exceptionHub.recordFailure(partnerTag, "846", "IMAP_846", saved.id(), "", "IMAP846_QUARANTINED",
                        "[" + reason.name() + "] " + mail.subject() + " - " + detail);
            } catch (Exception ignored) {}
        }
        if (alerts != null) {
            try {
                alerts.dispatch(new AlertMessage(
                        AlertCategory.EXCEPTION, AlertSeverity.WARN, partnerTag, "846", "IMAP846_QUARANTINED",
                        "846 邮箱附件进入隔离区（" + reason.name() + "）",
                        "通道：" + ch.name() + "\n发件人：" + mail.senderEmail() + "\n主题：" + mail.subject() + "\n原因：" + detail,
                        "IMAP_Q:" + saved.id(), "#/inventory?tab=imap"));
            } catch (Exception ignored) {}
        }
        return saved;
    }

    private void advanceCursor(ImapChannel ch, long uidValidity, long uid) {
        repository.upsertCursor(new ImapCursor(ch.id(), ch.folder(), uidValidity, uid, clock.millis()));
    }

    private String stageFile(String quarantineId, Path tempFile) throws IOException {
        Files.createDirectories(stagingDir);
        Path target = stagingDir.resolve(quarantineId + ".csv");
        Files.copy(tempFile, target, StandardCopyOption.REPLACE_EXISTING);
        return target.toAbsolutePath().toString();
    }

    private ImapChannel requireChannel(String id) {
        return repository.findChannel(RbacModels.DEFAULT_ORG_ID, trim(id))
                .orElseThrow(() -> new NoSuchElementException("IMAP通道不存在: " + id));
    }

    private ConnectionSpec toSpec(ImapChannel ch) {
        if (ch.sslMode() == SslMode.PLAIN && !allowPlainSsl) {
            throw new IllegalStateException("安全策略禁止连接明文 IMAP（PLAIN），请升级通道为 IMAPS 或 STARTTLS");
        }
        return new ConnectionSpec(
                ch.host(), ch.port(), ch.sslMode(), ch.username(), decryptPassword(ch.encryptedPassword()),
                ch.folder(), 15_000, 30_000, ch.maxAttachmentBytes(),
                ch.allowedSenders(), ch.allowedExtensions(), ConnectionSpec.DEFAULT_MAX_BATCH_SPOOL_BYTES);
    }

    private static void validateImapHost(String host) {
        String clean = host.trim().toLowerCase(Locale.ROOT);
        if ("localhost".equals(clean) || "0.0.0.0".equals(clean) || "::1".equals(clean)
                || "169.254.169.254".equals(clean) || "metadata.google.internal".equals(clean)
                || clean.matches("[0-9]+") || clean.matches("0[xX][0-9a-fA-F]+")) {
            throw new IllegalArgumentException("禁止连接环回、通配或云元数据IMAP主机");
        }
        try {
            java.net.InetAddress[] addrs = java.net.InetAddress.getAllByName(clean);
            for (var addr : addrs) {
                if (addr.isAnyLocalAddress() || addr.isLoopbackAddress() || addr.isLinkLocalAddress()
                        || addr.isMulticastAddress() || addr.isSiteLocalAddress()) {
                    throw new IllegalArgumentException("禁止连接内网/环回/链路本地IMAP地址: " + host);
                }
                byte[] b = addr.getAddress();
                if (b.length == 4 && (b[0] & 0xFF) == 100 && (b[1] & 0xC0) == 64) {
                    throw new IllegalArgumentException("禁止连接100.64.0.0/10云元数据网段IMAP地址");
                }
                if (b.length == 16 && (b[0] & 0xFE) == 0xFC) {
                    throw new IllegalArgumentException("禁止连接IPv6 ULA私网IMAP地址");
                }
            }
        } catch (IllegalArgumentException iae) {
            throw iae;
        } catch (Exception ignored) {
            // Unresolvable test/mock hostnames are permitted at config time; JakartaImapMailClient will fail at connect time if invalid.
        }
    }

    private ChannelView toView(ImapChannel ch) {
        Optional<ImapCursor> cursor = repository.findCursor(ch.id(), ch.folder());
        return new ChannelView(
                ch.id(), ch.name(), ch.host(), ch.port(), ch.sslMode().name(), ch.username(),
                ch.encryptedPassword() != null && !ch.encryptedPassword().isBlank(),
                ch.folder(), ch.pollIntervalSeconds(), ch.allowedSenders(), ch.allowedExtensions(),
                ch.maxAttachmentBytes(), ch.subjectRules(), ch.enabled(), ch.updatedBy(), ch.updatedAt(),
                cursor.map(ImapCursor::uidValidity).orElse(null),
                cursor.map(ImapCursor::lastUid).orElse(null),
                cursor.map(ImapCursor::updatedAt).orElse(null));
    }

    private CredentialCipher requireCipher() {
        if (cipher == null) {
            throw new IllegalStateException("保存或读取IMAP凭据需要配置至少16位主密钥（EDI_CREDENTIAL_MASTER_KEY 或 EDI_AS2_KEYSTORE_PASSWORD）");
        }
        return cipher;
    }

    private String encryptPassword(String plain) {
        try { return requireCipher().encrypt(plain); }
        catch (IllegalStateException ise) { throw ise; }
        catch (Exception ex) { throw new IllegalStateException("加密IMAP密码失败", ex); }
    }

    private String decryptPassword(String encrypted) {
        try {
            String raw = Objects.toString(encrypted, "");
            if (!raw.contains(":")) throw new IllegalStateException("IMAP密文格式无效");
            return requireCipher().decrypt(raw);
        } catch (IllegalStateException ise) { throw ise; }
        catch (Exception ex) { throw new IllegalStateException("解密IMAP密码失败", ex); }
    }

    private static List<String> sanitizeList(List<String> items) {
        if (items == null) return List.of();
        List<String> out = new ArrayList<>();
        for (String item : items) if (item != null && !item.isBlank()) out.add(item.trim());
        return List.copyOf(out);
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }
}
