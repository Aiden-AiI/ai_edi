package com.yt.ai.trigger.http;

import com.yt.ai.api.dto.*;
import com.yt.ai.api.response.Response;
import com.yt.ai.domain.governance.service.AdminPrincipalContext;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.types.enums.EdiEnum;
import com.yt.ai.types.enums.PermissionCode;
import com.yt.ai.types.security.RequirePermission;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;
import java.util.List;

@RestController
@RequestMapping("/api/admin/partners")
@RequiredArgsConstructor
public class PartnerConfigurationController {

    private final PartnerConfigurationService service;

    private <T> Response<T> ok(T data) {
        return new Response<>("0000", "成功", data);
    }

    @GetMapping
    @RequirePermission(PermissionCode.VIEW)
    public Response<List<PartnerView>> list() {
        var principal = AdminPrincipalContext.current().orElse(null);
        var stream = service.list().stream();
        if (principal != null && !principal.allPartners()) {
            stream = stream.filter(p -> principal.partnerScopes().contains(p.getPartnerCode()));
        }
        return ok(stream.map(PartnerApiMapper::view).toList());
    }

    @GetMapping("/{code}")
    @RequirePermission(PermissionCode.VIEW)
    public Response<PartnerView> get(@PathVariable String code) {
        return ok(PartnerApiMapper.view(service.get(code)));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @RequirePermission(value = PermissionCode.PARTNER_CONFIG, auditAction = "PARTNER_CREATE", resourceType = "PARTNER")
    public Response<PartnerView> create(@RequestBody PartnerConfigurationRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("伙伴配置请求体不能为空");
        }
        // JSON Body 中的 partnerCode 无法被 RbacInterceptor 从路径/查询参数提取，在此按主体伙伴范围 fail-closed 校验
        var principal = AdminPrincipalContext.current().orElse(null);
        if (principal != null && !principal.allPartners()) {
            String code = request.getPartnerCode() == null ? "" : request.getPartnerCode().trim();
            if (code.isEmpty() || !principal.partnerScopes().contains(code)) {
                throw new SecurityException("无权创建交易伙伴 " + code);
            }
        }
        return ok(PartnerApiMapper.view(service.create(PartnerApiMapper.entity(request))));
    }

    @PutMapping("/{code}")
    @RequirePermission(value = PermissionCode.PARTNER_CONFIG, auditAction = "PARTNER_UPDATE", resourceType = "PARTNER")
    public Response<PartnerView> update(@PathVariable String code, @RequestBody PartnerConfigurationRequest request) {
        return ok(PartnerApiMapper.view(service.update(code, PartnerApiMapper.entity(request))));
    }

    @GetMapping("/{code}/certificates")
    @RequirePermission(PermissionCode.VIEW)
    public Response<List<CertificateView>> certificates(@PathVariable String code) {
        return ok(service.certificates(code).stream().map(PartnerApiMapper::view).toList());
    }

    @PostMapping("/{code}/certificates")
    @ResponseStatus(HttpStatus.CREATED)
    @RequirePermission(value = PermissionCode.PARTNER_CONFIG, auditAction = "PARTNER_CERT_UPLOAD", resourceType = "CERTIFICATE")
    public Response<CertificateView> certificate(@PathVariable String code, @RequestParam MultipartFile file, @RequestParam(defaultValue = "ACTIVE") EdiEnum.CertStatus status) throws IOException {
        if (file.getSize() > 65536)
            throw new IllegalArgumentException("证书不能超过64KB");
        return ok(PartnerApiMapper.view(service.uploadCertificate(code, file.getBytes(), status)));
    }

    @GetMapping("/{code}/rules")
    @RequirePermission(PermissionCode.VIEW)
    public Response<List<PartnerRuleDto>> rules(@PathVariable String code) {
        return ok(service.rules(code).stream().map(PartnerApiMapper::view).toList());
    }

    @PutMapping("/{code}/rules")
    @RequirePermission(value = PermissionCode.PARTNER_CONFIG, auditAction = "PARTNER_RULE_SAVE", resourceType = "PARTNER_RULE")
    public Response<PartnerRuleDto> rule(@PathVariable String code, @RequestBody PartnerRuleDto rule) {
        return ok(PartnerApiMapper.view(service.saveRule(code, PartnerApiMapper.rule(rule))));
    }
}
