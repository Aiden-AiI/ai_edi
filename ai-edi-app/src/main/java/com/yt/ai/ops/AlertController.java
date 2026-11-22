package com.yt.ai.ops;

import com.yt.ai.api.response.Response;
import com.yt.ai.domain.alert.model.AlertModels.AlertDeliveryPage;
import com.yt.ai.domain.alert.model.AlertModels.AlertRule;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.governance.service.AdminPrincipalContext;
import com.yt.ai.governance.AuditLogService;
import com.yt.ai.governance.RbacInterceptor;
import com.yt.ai.governance.RbacService;
import com.yt.ai.ops.AlertDispatchService.AlertChannelRequest;
import com.yt.ai.ops.AlertDispatchService.AlertChannelView;
import com.yt.ai.ops.AlertDispatchService.AlertRuleRequest;
import com.yt.ai.ops.AlertDispatchService.AlertTestResult;
import com.yt.ai.ops.CertificateExpiryScanner.ScanResult;
import com.yt.ai.types.enums.PermissionCode;
import com.yt.ai.types.security.RequirePermission;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 告警通道（钉钉机器人）、规则策略、投递历史与证书到期巡检控制接口。 */
@RestController
@RequestMapping("/api/admin/ops")
public class AlertController {

    private final AlertDispatchService alerts;
    private final CertificateExpiryScanner certScanner;
    private final RbacService rbac;
    private final AuditLogService audit;

    public AlertController(
            AlertDispatchService alerts,
            CertificateExpiryScanner certScanner,
            RbacService rbac,
            AuditLogService audit) {
        this.alerts = alerts;
        this.certScanner = certScanner;
        this.rbac = rbac;
        this.audit = audit;
    }

    @GetMapping("/alert-channels")
    @RequirePermission(PermissionCode.SYSTEM_ADMIN)
    public Response<List<AlertChannelView>> listChannels() {
        return ok(alerts.listChannels());
    }

    @PostMapping("/alert-channels")
    @RequirePermission(
            value = PermissionCode.SYSTEM_ADMIN,
            auditAction = "ALERT_CHANNEL_UPSERT",
            resourceType = "ALERT_CHANNEL")
    public Response<AlertChannelView> createChannel(
            @RequestBody AlertChannelRequest body, HttpServletRequest request) {
        AdminPrincipal actor = currentActor();
        AlertChannelView saved = alerts.upsertChannel(body, actor.account());
        request.setAttribute(RbacInterceptor.ATTR_EXPLICIT_AUDITED, Boolean.TRUE);
        audit.record(
                actor,
                "ALERT_CHANNEL_UPSERT",
                "ALERT_CHANNEL",
                saved.id(),
                "",
                "",
                saved.name() + " enabled=" + saved.enabled(),
                "SUCCESS");
        return ok(saved);
    }

    @PutMapping("/alert-channels/{id}")
    @RequirePermission(
            value = PermissionCode.SYSTEM_ADMIN,
            auditAction = "ALERT_CHANNEL_UPSERT",
            resourceType = "ALERT_CHANNEL")
    public Response<AlertChannelView> updateChannel(
            @PathVariable String id, @RequestBody AlertChannelRequest body, HttpServletRequest request) {
        AdminPrincipal actor = currentActor();
        AlertChannelRequest bound = new AlertChannelRequest(
                id,
                body == null ? "" : body.name(),
                body == null ? null : body.channelType(),
                body != null && body.enabled(),
                body == null ? "" : body.webhookUrl(),
                body == null ? "" : body.secret(),
                body == null ? null : body.clearSecret());
        AlertChannelView saved = alerts.upsertChannel(bound, actor.account());
        request.setAttribute(RbacInterceptor.ATTR_EXPLICIT_AUDITED, Boolean.TRUE);
        audit.record(
                actor,
                "ALERT_CHANNEL_UPSERT",
                "ALERT_CHANNEL",
                saved.id(),
                "",
                "",
                saved.name() + " enabled=" + saved.enabled(),
                "SUCCESS");
        return ok(saved);
    }

    @DeleteMapping("/alert-channels/{id}")
    @RequirePermission(
            value = PermissionCode.SYSTEM_ADMIN,
            auditAction = "ALERT_CHANNEL_DELETE",
            resourceType = "ALERT_CHANNEL")
    public Response<Void> deleteChannel(@PathVariable String id, HttpServletRequest request) {
        AdminPrincipal actor = currentActor();
        alerts.deleteChannel(id);
        request.setAttribute(RbacInterceptor.ATTR_EXPLICIT_AUDITED, Boolean.TRUE);
        audit.record(actor, "ALERT_CHANNEL_DELETE", "ALERT_CHANNEL", id, "", "", "<已删除>", "SUCCESS");
        return ok(null);
    }

    @PostMapping("/alert-channels/{id}/test")
    @RequirePermission(
            value = PermissionCode.SYSTEM_ADMIN,
            auditAction = "ALERT_CHANNEL_TEST",
            resourceType = "ALERT_CHANNEL")
    public Response<AlertTestResult> testChannel(@PathVariable String id, HttpServletRequest request) {
        AdminPrincipal actor = currentActor();
        AlertTestResult result = alerts.testChannel(id, actor.account());
        request.setAttribute(RbacInterceptor.ATTR_EXPLICIT_AUDITED, Boolean.TRUE);
        audit.record(
                actor,
                "ALERT_CHANNEL_TEST",
                "ALERT_CHANNEL",
                id,
                "",
                "",
                result.detail(),
                result.success() ? "SUCCESS" : "FAILED");
        return ok(result);
    }

    @GetMapping("/alert-rules")
    @RequirePermission(PermissionCode.SYSTEM_ADMIN)
    public Response<List<AlertRule>> listRules() {
        return ok(alerts.listRules());
    }

    @PostMapping("/alert-rules")
    @RequirePermission(
            value = PermissionCode.SYSTEM_ADMIN,
            auditAction = "ALERT_RULE_UPSERT",
            resourceType = "ALERT_RULE")
    public Response<AlertRule> createRule(@RequestBody AlertRuleRequest body, HttpServletRequest request) {
        AdminPrincipal actor = currentActor();
        AlertRule saved = alerts.upsertRule(body);
        request.setAttribute(RbacInterceptor.ATTR_EXPLICIT_AUDITED, Boolean.TRUE);
        audit.record(
                actor,
                "ALERT_RULE_UPSERT",
                "ALERT_RULE",
                saved.id(),
                saved.partnerCode(),
                "",
                saved.name() + " category=" + saved.eventCategory() + " dedup=" + saved.dedupWindowSeconds() + "s",
                "SUCCESS");
        return ok(saved);
    }

    @PutMapping("/alert-rules/{id}")
    @RequirePermission(
            value = PermissionCode.SYSTEM_ADMIN,
            auditAction = "ALERT_RULE_UPSERT",
            resourceType = "ALERT_RULE")
    public Response<AlertRule> updateRule(
            @PathVariable String id, @RequestBody AlertRuleRequest body, HttpServletRequest request) {
        AdminPrincipal actor = currentActor();
        AlertRuleRequest bound = new AlertRuleRequest(
                id,
                body == null ? "" : body.name(),
                body == null ? "*" : body.partnerCode(),
                body == null ? "*" : body.docType(),
                body == null ? null : body.eventCategory(),
                body == null ? null : body.minSeverity(),
                body == null ? "" : body.channelId(),
                body == null ? null : body.dedupWindowSeconds(),
                body != null && body.enabled());
        AlertRule saved = alerts.upsertRule(bound);
        request.setAttribute(RbacInterceptor.ATTR_EXPLICIT_AUDITED, Boolean.TRUE);
        audit.record(
                actor,
                "ALERT_RULE_UPSERT",
                "ALERT_RULE",
                saved.id(),
                saved.partnerCode(),
                "",
                saved.name() + " category=" + saved.eventCategory() + " dedup=" + saved.dedupWindowSeconds() + "s",
                "SUCCESS");
        return ok(saved);
    }

    @DeleteMapping("/alert-rules/{id}")
    @RequirePermission(
            value = PermissionCode.SYSTEM_ADMIN,
            auditAction = "ALERT_RULE_DELETE",
            resourceType = "ALERT_RULE")
    public Response<Void> deleteRule(@PathVariable String id, HttpServletRequest request) {
        AdminPrincipal actor = currentActor();
        alerts.deleteRule(id);
        request.setAttribute(RbacInterceptor.ATTR_EXPLICIT_AUDITED, Boolean.TRUE);
        audit.record(actor, "ALERT_RULE_DELETE", "ALERT_RULE", id, "", "", "<已删除>", "SUCCESS");
        return ok(null);
    }

    @GetMapping("/alert-deliveries")
    @RequirePermission(PermissionCode.SYSTEM_ADMIN)
    public Response<AlertDeliveryPage> deliveries(
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        return ok(alerts.pageDeliveries(page, size));
    }

    @GetMapping("/certificates/expiry")
    @RequirePermission(PermissionCode.SYSTEM_ADMIN)
    public Response<ScanResult> certificateExpiry() {
        return ok(certScanner.scan(false));
    }

    @PostMapping("/certificates/scan")
    @RequirePermission(
            value = PermissionCode.SYSTEM_ADMIN,
            auditAction = "CERT_EXPIRY_SCAN",
            resourceType = "CERTIFICATE")
    public Response<ScanResult> triggerCertificateScan() {
        return ok(certScanner.scan(true));
    }

    private AdminPrincipal currentActor() {
        return AdminPrincipalContext.current().orElseGet(rbac::localDevPrincipal);
    }

    private static <T> Response<T> ok(T value) {
        return new Response<>("0000", "成功", value);
    }
}
