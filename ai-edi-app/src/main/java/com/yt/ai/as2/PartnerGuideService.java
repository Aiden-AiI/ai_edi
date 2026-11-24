package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.governance.model.RbacModels;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.domain.translation.adapter.repository.IPartnerGuideRepository;
import com.yt.ai.domain.translation.model.valobj.PartnerGuideSpec;
import com.yt.ai.domain.translation.model.valobj.PartnerGuideSpec.ElementRule;
import com.yt.ai.domain.translation.model.valobj.PartnerGuideSpec.ViolationAction;
import com.yt.ai.domain.translation.model.valobj.X12ReadableDocument;
import com.yt.ai.domain.translation.service.ITranslationService;
import com.yt.ai.governance.AuditLogService;
import com.yt.ai.ops.ExceptionHubService;
import com.yt.ai.ops.OpsForbiddenException;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * 伙伴级 X12 实施指南编排服务：CRUD、乐观版本锁、发布锁定保护、审计与无副作用 Dry-run 测试。
 */
@Service
public class PartnerGuideService {

    public record PartnerGuideView(
            String orgId,
            String partnerCode,
            String docType,
            String direction,
            int version,
            boolean locked,
            ViolationAction onViolation,
            List<String> requiredSegments,
            List<ElementRule> elementRules,
            String updatedBy,
            long updatedAt,
            boolean persisted) {

        public static PartnerGuideView from(PartnerGuideSpec spec, boolean persisted) {
            return new PartnerGuideView(
                    spec.orgId(),
                    spec.partnerCode(),
                    spec.docType(),
                    spec.direction(),
                    spec.version(),
                    spec.locked(),
                    spec.onViolation(),
                    spec.requiredSegments(),
                    spec.elementRules(),
                    spec.updatedBy(),
                    spec.updatedAt(),
                    persisted);
        }
    }

    public record SavePartnerGuideRequest(
            Integer version,
            Boolean locked,
            ViolationAction onViolation,
            List<String> requiredSegments,
            List<ElementRule> elementRules,
            String direction) {}

    private final IPartnerGuideRepository repository;
    private final PartnerConfigurationService partners;
    private final ITranslationService translation;
    private final AuditLogService audit;
    private final ObjectMapper json;
    private final Clock clock;

    @Autowired
    public PartnerGuideService(
            IPartnerGuideRepository repository,
            PartnerConfigurationService partners,
            ITranslationService translation,
            AuditLogService audit,
            ObjectMapper json) {
        this(repository, partners, translation, audit, json, Clock.systemUTC());
    }

    public PartnerGuideService(
            IPartnerGuideRepository repository,
            PartnerConfigurationService partners,
            ITranslationService translation,
            AuditLogService audit,
            ObjectMapper json,
            Clock clock) {
        this.repository = repository;
        this.partners = partners;
        this.translation = translation;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
    }

    public List<PartnerGuideView> list(AdminPrincipal actor, String partnerCode) {
        requirePartnerAccess(actor, partnerCode);
        partners.get(partnerCode);
        return repository.listByPartner(RbacModels.DEFAULT_ORG_ID, partnerCode).stream()
                .map(s -> PartnerGuideView.from(s, true))
                .toList();
    }

    public PartnerGuideView get(
            AdminPrincipal actor, String partnerCode, String docType, String direction) {
        requirePartnerAccess(actor, partnerCode);
        partners.get(partnerCode);
        String dt = PartnerGuideSpec.normalizeDocType(docType);
        String dir = PartnerGuideSpec.normalizeDirection(direction);
        return repository
                .find(RbacModels.DEFAULT_ORG_ID, partnerCode, dt, dir)
                .map(s -> PartnerGuideView.from(s, true))
                .orElseGet(() -> PartnerGuideView.from(PartnerGuideSpec.defaults(partnerCode, dt, dir), false));
    }

    public Optional<PartnerGuideSpec> findActiveGuide(
            String partnerCode, String docType, String direction) {
        if (partnerCode == null || partnerCode.isBlank()) {
            return Optional.empty();
        }
        String dt = PartnerGuideSpec.normalizeDocType(docType);
        String dir = PartnerGuideSpec.normalizeDirection(direction);
        return repository.find(RbacModels.DEFAULT_ORG_ID, partnerCode.trim(), dt, dir);
    }

    public PartnerGuideView save(
            AdminPrincipal actor,
            String partnerCode,
            String docType,
            SavePartnerGuideRequest req) {
        requirePartnerAccess(actor, partnerCode);
        partners.get(partnerCode);
        if (req == null) {
            throw new IllegalArgumentException("实施指南配置请求体不能为空");
        }
        String dt = PartnerGuideSpec.normalizeDocType(docType);
        String dir = PartnerGuideSpec.normalizeDirection(req.direction());
        String operator = actor == null ? "system" : actor.account();
        Optional<PartnerGuideSpec> existingOpt =
                repository.find(RbacModels.DEFAULT_ORG_ID, partnerCode, dt, dir);

        PartnerGuideSpec before =
                existingOpt.orElseGet(() -> PartnerGuideSpec.defaults(partnerCode, dt, dir));
        PartnerGuideSpec next;
        int expectedVersion;

        if (existingOpt.isPresent()) {
            PartnerGuideSpec current = existingOpt.get();
            if (current.locked() && !Boolean.FALSE.equals(req.locked())) {
                throw new IllegalStateException("伙伴实施指南已锁定，请先取消锁定后再修改规则");
            }
            if (req.version() != null && req.version() > 0 && req.version() != current.version()) {
                throw new IllegalStateException(
                        "实施指南版本已变更（当前 v" + current.version() + "），请刷新后重试");
            }
            expectedVersion = current.version();
            next = new PartnerGuideSpec(
                    RbacModels.DEFAULT_ORG_ID,
                    partnerCode,
                    dt,
                    dir,
                    current.version() + 1,
                    Boolean.TRUE.equals(req.locked()),
                    req.onViolation() == null ? current.onViolation() : req.onViolation(),
                    req.requiredSegments() == null
                            ? current.requiredSegments()
                            : req.requiredSegments(),
                    req.elementRules() == null ? current.elementRules() : req.elementRules(),
                    operator,
                    clock.millis());
        } else {
            expectedVersion = req.version() == null ? 0 : req.version();
            if (expectedVersion != 0 && expectedVersion != 1) {
                throw new IllegalStateException("实施指南版本冲突，请刷新后重试");
            }
            PartnerGuideSpec starter = PartnerGuideSpec.defaults(partnerCode, dt, dir);
            next = new PartnerGuideSpec(
                    RbacModels.DEFAULT_ORG_ID,
                    partnerCode,
                    dt,
                    dir,
                    1,
                    Boolean.TRUE.equals(req.locked()),
                    req.onViolation() == null ? starter.onViolation() : req.onViolation(),
                    req.requiredSegments() == null
                            ? starter.requiredSegments()
                            : req.requiredSegments(),
                    req.elementRules() == null ? starter.elementRules() : req.elementRules(),
                    operator,
                    clock.millis());
        }

        PartnerGuideSpec.validateSpec(next);
        if (!repository.save(next, expectedVersion)) {
            throw new IllegalStateException("实施指南保存冲突，请刷新最新版本后重试");
        }
        if (audit != null && actor != null) {
            audit.record(
                    actor,
                    "PARTNER_GUIDE_UPDATE",
                    "PARTNER_GUIDE",
                    partnerCode + ":" + dt + ":" + dir,
                    partnerCode,
                    summarize(before),
                    summarize(next),
                    "SUCCESS");
        }
        return PartnerGuideView.from(next, true);
    }

    public X12ReadableDocument dryRun(
            AdminPrincipal actor,
            String partnerCode,
            String docType,
            String direction,
            String x12Text,
            SavePartnerGuideRequest draftOverride,
            Integer maxSegments) {
        requirePartnerAccess(actor, partnerCode);
        partners.get(partnerCode);
        if (x12Text == null || x12Text.isBlank()) {
            throw new IllegalArgumentException("干跑测试 X12 报文不能为空");
        }
        if (x12Text.length() > 2 * 1024 * 1024) {
            throw new IllegalArgumentException("干跑测试样本不能超过 2MB");
        }
        String dt = PartnerGuideSpec.normalizeDocType(docType);
        String dir = PartnerGuideSpec.normalizeDirection(direction);
        PartnerGuideSpec base =
                repository
                        .find(RbacModels.DEFAULT_ORG_ID, partnerCode, dt, dir)
                        .orElseGet(() -> PartnerGuideSpec.defaults(partnerCode, dt, dir));
        PartnerGuideSpec effective = base;
        if (draftOverride != null) {
            String overrideDir =
                    draftOverride.direction() == null || draftOverride.direction().isBlank()
                            ? dir
                            : PartnerGuideSpec.normalizeDirection(draftOverride.direction());
            effective = new PartnerGuideSpec(
                    RbacModels.DEFAULT_ORG_ID,
                    partnerCode,
                    dt,
                    overrideDir,
                    base.version(),
                    Boolean.TRUE.equals(draftOverride.locked()),
                    draftOverride.onViolation() == null
                            ? base.onViolation()
                            : draftOverride.onViolation(),
                    draftOverride.requiredSegments() == null
                            ? base.requiredSegments()
                            : draftOverride.requiredSegments(),
                    draftOverride.elementRules() == null
                            ? base.elementRules()
                            : draftOverride.elementRules(),
                    base.updatedBy(),
                    base.updatedAt());
            PartnerGuideSpec.validateSpec(effective);
        }
        int limit = maxSegments == null || maxSegments <= 0 ? 500 : Math.min(maxSegments, 2000);
        try (var stream = new ByteArrayInputStream(x12Text.getBytes(StandardCharsets.UTF_8))) {
            return translation.renderReadable(stream, effective, limit);
        } catch (IllegalArgumentException | IllegalStateException ex) {
            throw ex;
        } catch (com.yt.ai.types.exception.AppException ex) {
            throw new IllegalArgumentException(ex.getInfo(), ex);
        } catch (Exception ex) {
            throw new IllegalArgumentException("X12 报文干跑解析失败: " + ex.getMessage(), ex);
        }
    }

    private static void requirePartnerAccess(AdminPrincipal actor, String partnerCode) {
        if (actor != null && !ExceptionHubService.canAccessPartner(actor, partnerCode)) {
            throw new OpsForbiddenException("无权操作交易伙伴 " + partnerCode + " 的实施指南");
        }
    }

    private String summarize(PartnerGuideSpec spec) {
        try {
            return json.writeValueAsString(spec);
        } catch (Exception e) {
            return spec.docType() + " v" + spec.version();
        }
    }
}
