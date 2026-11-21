package com.yt.ai.trigger.http;

import com.yt.ai.api.dto.PartnerDTO;
import com.yt.ai.api.response.Response;
import com.yt.ai.cases.admin.AdminQueryService;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Legacy helper; endpoints are served by PartnerConfigurationController. */
@Deprecated
public class AdminPartnerController {

    private final AdminQueryService adminQueryService;

    public AdminPartnerController(AdminQueryService adminQueryService) {
        this.adminQueryService = adminQueryService;
    }

    @GetMapping("/api/admin/partners")
    public Response<List<PartnerDTO>> list() {
        List<PartnerDTO> partners = adminQueryService.listPartners().stream()
                .map(AdminDtos::toPartner)
                .toList();
        return Responses.ok(partners);
    }

    @PostMapping("/api/admin/partners")
    public Response<PartnerDTO> save(@RequestBody PartnerDTO body) {
        PartnerEntity entity = AdminDtos.fromPartner(body);
        Long id = adminQueryService.savePartner(entity);
        entity.setId(id);
        return Responses.ok(AdminDtos.toPartner(entity));
    }

    @GetMapping("/api/admin/partners/{code}")
    public Response<PartnerDTO> get(@PathVariable("code") String code) {
        return Responses.ok(AdminDtos.toPartner(adminQueryService.requirePartner(code)));
    }
}
