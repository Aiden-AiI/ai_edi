package com.yt.ai.trigger.http;

import com.yt.ai.api.dto.MessageDTO;
import com.yt.ai.api.dto.MessageDetailDTO;
import com.yt.ai.api.response.Response;
import com.yt.ai.cases.admin.AdminQueryService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
public class AdminMessageController {

    private final AdminQueryService adminQueryService;

    public AdminMessageController(AdminQueryService adminQueryService) {
        this.adminQueryService = adminQueryService;
    }

    @GetMapping("/api/admin/messages")
    public org.springframework.http.ResponseEntity<Response<List<MessageDTO>>> list(
            @RequestParam(value = "partnerCode", required = false) String partnerCode,
            @RequestParam(value = "limit", required = false, defaultValue = "50") Integer limit) {
        var principal = com.yt.ai.domain.governance.service.AdminPrincipalContext.current().orElse(null);
        java.util.Set<String> allowed = principal == null ? null : principal.partnerScopes();
        if (allowed != null && !allowed.contains("*") && partnerCode != null && !partnerCode.isBlank() && !allowed.contains(partnerCode)) {
            return org.springframework.http.ResponseEntity.status(403)
                    .body(new Response<>("8005", "无权访问伙伴 " + partnerCode, null));
        }
        List<MessageDTO> messages = adminQueryService.listMessages(partnerCode, limit, allowed).stream()
                .map(AdminDtos::toMessage)
                .toList();
        return org.springframework.http.ResponseEntity.ok(Responses.ok(messages));
    }

    @GetMapping("/api/admin/messages/{messageNo}")
    public org.springframework.http.ResponseEntity<Response<MessageDetailDTO>> get(@PathVariable("messageNo") String messageNo) {
        var detail = adminQueryService.requireMessage(messageNo);
        var principal = com.yt.ai.domain.governance.service.AdminPrincipalContext.current().orElse(null);
        if (principal != null && !principal.partnerScopes().contains("*")
                && (detail.message().getPartnerCode() == null || !principal.partnerScopes().contains(detail.message().getPartnerCode()))) {
            return org.springframework.http.ResponseEntity.status(403)
                    .body(new Response<>("8005", "无权访问伙伴 " + detail.message().getPartnerCode(), null));
        }
        return org.springframework.http.ResponseEntity.ok(Responses.ok(AdminDtos.toDetail(detail)));
    }
}
