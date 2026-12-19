package com.yt.ai.as2;

import com.yt.ai.api.response.Response;
import com.yt.ai.types.enums.PermissionCode;
import com.yt.ai.types.security.RequirePermission;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin/ai/incidents")
public class IncidentAiController {

    private final IncidentAiService service;

    public IncidentAiController(IncidentAiService service) {
        this.service = service;
    }

    @GetMapping
    public Response<IncidentAiService.View> view(@RequestParam(required = false) String partner) {
        return new Response<>("0000", "成功", service.view(partner));
    }

    public record Config(boolean automatic) {
    }

    @PutMapping("/config")
    @RequirePermission(value = PermissionCode.SYSTEM_ADMIN, auditAction = "INCIDENT_AI_CONFIG", resourceType = "AI")
    public Response<IncidentAiService.View> configure(@RequestBody Config c) throws Exception {
        return new Response<>("0000", "已保存", service.configure(c.automatic()));
    }

    @PostMapping("/scan")
    public Response<IncidentAiService.View> scan() {
        service.scan();
        return new Response<>("0000", "已触发扫描", service.view(null));
    }
}
