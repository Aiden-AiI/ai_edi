package com.yt.ai.governance;

import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.governance.service.AdminPrincipalContext;
import com.yt.ai.domain.governance.service.RbacPolicy;
import com.yt.ai.types.enums.PermissionCode;
import com.yt.ai.types.security.RequirePermission;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

/**
 * RBAC 权限校验与写操作审计拦截器。
 *
 * <p>配合 AdminAccessFilter 工作：Filter 负责认证并填充 {@link AdminPrincipalContext}，
 * 本拦截器负责功能权限点、伙伴范围校验以及所有写请求审计落库。
 */
@Component
public class RbacInterceptor implements HandlerInterceptor {

    public static final String ATTR_EXPLICIT_AUDITED = "edi.audit.explicitRecorded";
    private static final String ATTR_REQUIRED_SPEC = "edi.rbac.spec";
    private static final Set<String> WRITE_METHODS = Set.of("POST", "PUT", "PATCH", "DELETE");

    private final AuditLogService audit;

    public RbacInterceptor(AuditLogService audit) {
        this.audit = audit;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        String uri = relativeAdminUri(request);
        if (uri.startsWith("/api/admin/auth/")) {
            return true;
        }
        AdminPrincipal principal = AdminPrincipalContext.current().orElse(null);
        ResolvedSpec spec = resolveSpec(request, uri, handler);
        request.setAttribute(ATTR_REQUIRED_SPEC, spec);

        if (principal == null || !RbacPolicy.canAccess(principal, spec.permission(), spec.partnerCode())) {
            audit.record(
                    principal,
                    spec.action(),
                    spec.resourceType(),
                    uri,
                    spec.partnerCode(),
                    "",
                    "required=" + spec.permission().name() + ", partner=" + spec.partnerCode(),
                    "DENIED");
            response.setStatus(403);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write("{\"code\":\"8005\",\"info\":\"无权执行此操作，请联系管理员授予对应角色或伙伴权限\",\"data\":null}");
            return false;
        }
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        String method = request.getMethod().toUpperCase(Locale.ROOT);
        if (!WRITE_METHODS.contains(method)) {
            return;
        }
        if (Boolean.TRUE.equals(request.getAttribute(ATTR_EXPLICIT_AUDITED))) {
            return;
        }
        String uri = relativeAdminUri(request);
        if (uri.startsWith("/api/admin/auth/")) {
            return;
        }
        AdminPrincipal principal = AdminPrincipalContext.current().orElse(null);
        if (principal == null) {
            return;
        }
        ResolvedSpec spec = (ResolvedSpec) request.getAttribute(ATTR_REQUIRED_SPEC);
        if (spec == null) {
            spec = resolveSpec(request, uri, handler);
        }
        int status = response.getStatus();
        String result = (ex == null && status < 400) ? "SUCCESS" : "FAILED";
        audit.record(
                principal,
                spec.action(),
                spec.resourceType(),
                uri,
                spec.partnerCode(),
                method + " " + uri,
                "status=" + status,
                result);
    }

    private static ResolvedSpec resolveSpec(HttpServletRequest request, String uri, Object handler) {
        RequirePermission ann = null;
        if (handler instanceof HandlerMethod hm) {
            ann = hm.getMethodAnnotation(RequirePermission.class);
            if (ann == null) {
                ann = hm.getBeanType().getAnnotation(RequirePermission.class);
            }
        }
        String method = request.getMethod().toUpperCase(Locale.ROOT);
        PermissionCode perm = ann != null ? ann.value() : defaultPermission(method, uri);
        String partner = extractPartner(request, ann == null ? "" : ann.partnerParam());
        String action = (ann != null && !ann.auditAction().isBlank()) ? ann.auditAction() : method + " " + uri;
        String resourceType = (ann != null && !ann.resourceType().isBlank()) ? ann.resourceType() : inferResourceType(uri);
        return new ResolvedSpec(perm, partner, action, resourceType);
    }

    static PermissionCode defaultPermission(String method, String uri) {
        if ("GET".equals(method) || "HEAD".equals(method)) {
            if ("/api/admin/governance/principal".equals(uri)) {
                return PermissionCode.VIEW;
            }
            if (uri.startsWith("/api/admin/governance/")) {
                return PermissionCode.SYSTEM_ADMIN;
            }
            return PermissionCode.VIEW;
        }
        // 只读 POST 查询接口放宽为 VIEW
        if (Set.of(
                "/api/admin/ai/tools/order",
                "/api/admin/ai/tools/order-logs",
                "/api/admin/ai/order-logs",
                "/api/admin/ai/connectors/mcp/order-logs")
                .contains(uri)) {
            return PermissionCode.VIEW;
        }
        // 系统治理 / 模型基础设施 / 本方 AS2 设置：仅 SYSTEM_ADMIN
        if (uri.startsWith("/api/admin/governance/")
                || uri.startsWith("/api/admin/edi/settings")
                || uri.startsWith("/api/admin/ai/model")
                || uri.startsWith("/api/admin/ai/agent")
                || uri.startsWith("/api/admin/ai/mcp")
                || uri.startsWith("/api/admin/ai/connectors")
                || uri.startsWith("/api/admin/ai/circuit")
                || uri.startsWith("/api/admin/as2/self")
                || uri.startsWith("/api/admin/as2/index")
                || uri.equals("/api/admin/generic-workflows/v1/recover")) {
            return PermissionCode.SYSTEM_ADMIN;
        }
        // 伙伴档案、工作流设计、映射、实施指南、HTTP/Webhook 预设、应用AI草案：IMPLEMENTER 及以上
        if (uri.startsWith("/api/admin/partners")
                || uri.startsWith("/api/admin/workflows")
                || uri.startsWith("/api/admin/generic-workflows")
                || uri.startsWith("/api/admin/http-presets")
                || uri.startsWith("/api/admin/webhook")
                || (uri.startsWith("/api/admin/ai/plans/") && uri.endsWith("/apply"))
                || uri.endsWith("/policy")
                || uri.endsWith("/workflow")
                || uri.endsWith("/workflow/http")
                || uri.contains("/workflow/mapping")
                || uri.endsWith("/config")
                || uri.endsWith("/configuration")) {
            return PermissionCode.PARTNER_CONFIG;
        }
        // 订单重推、人工核对、846 发送/放行、810 发票处置、对账扫描、异常处置、AS2 测试发送、对话与分析：OPERATOR 及以上
        if (uri.startsWith("/api/admin/order850")
                || uri.startsWith("/api/admin/as2/partners/")
                || uri.startsWith("/api/admin/inventory846")
                || uri.startsWith("/api/admin/invoices")
                || uri.startsWith("/api/admin/ops/exceptions")
                || uri.startsWith("/api/admin/ops/reconcile")
                || uri.startsWith("/api/admin/ai/conversations")
                || uri.startsWith("/api/admin/ai/analyses")
                || uri.startsWith("/api/admin/ai/incidents")) {
            return PermissionCode.EXCEPTION_HANDLE;
        }
        // 未匹配的写路径 fail-closed
        return PermissionCode.SYSTEM_ADMIN;
    }

    @SuppressWarnings("unchecked")
    private static String extractPartner(HttpServletRequest request, String explicitParam) {
        Object attr = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        Map<String, String> pathVars = attr instanceof Map<?, ?> map ? (Map<String, String>) map : Map.of();
        if (explicitParam != null && !explicitParam.isBlank()) {
            String fromPath = pathVars.get(explicitParam);
            if (fromPath != null && !fromPath.isBlank()) return fromPath.trim();
            String fromQuery = request.getParameter(explicitParam);
            return fromQuery == null ? "" : fromQuery.trim();
        }
        for (String key : new String[]{"partner", "code", "partnerCode"}) {
            String val = pathVars.get(key);
            if (val != null && !val.isBlank()) return val.trim();
        }
        for (String key : new String[]{"partner", "partnerCode"}) {
            String val = request.getParameter(key);
            if (val != null && !val.isBlank()) return val.trim();
        }
        return "";
    }

    private static String inferResourceType(String uri) {
        if (uri.startsWith("/api/admin/governance/")) return "GOVERNANCE";
        if (uri.startsWith("/api/admin/partners")) return "PARTNER";
        if (uri.startsWith("/api/admin/order850") || uri.contains("/order850")) return "ORDER_850";
        if (uri.contains("/order855")) return "ORDER_855";
        if (uri.contains("/order856")) return "ORDER_856";
        if (uri.contains("/invoice810") || uri.startsWith("/api/admin/invoices")) return "INVOICE_810";
        if (uri.contains("inventory846")) return "INVENTORY_846";
        if (uri.startsWith("/api/admin/ops/reconcile")) return "RECONCILE";
        if (uri.startsWith("/api/admin/as2")) return "AS2";
        if (uri.startsWith("/api/admin/ai")) return "AI";
        if (uri.startsWith("/api/admin/workflows") || uri.startsWith("/api/admin/generic-workflows")) return "WORKFLOW";
        return "ADMIN_API";
    }

    private static String relativeAdminUri(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String ctx = request.getContextPath();
        return (ctx != null && !ctx.isEmpty() && uri.startsWith(ctx)) ? uri.substring(ctx.length()) : uri;
    }

    private record ResolvedSpec(PermissionCode permission, String partnerCode, String action, String resourceType) {}
}
