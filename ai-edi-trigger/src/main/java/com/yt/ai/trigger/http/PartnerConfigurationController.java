package com.yt.ai.trigger.http;

import com.yt.ai.api.dto.*;
import com.yt.ai.api.response.Response;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.types.enums.EdiEnum;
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
    public Response<List<PartnerView>> list() {
        return ok(service.list().stream().map(PartnerApiMapper::view).toList());
    }

    @GetMapping("/{code}")
    public Response<PartnerView> get(@PathVariable String code) {
        return ok(PartnerApiMapper.view(service.get(code)));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Response<PartnerView> create(@RequestBody PartnerConfigurationRequest request) {
        return ok(PartnerApiMapper.view(service.create(PartnerApiMapper.entity(request))));
    }

    @PutMapping("/{code}")
    public Response<PartnerView> update(@PathVariable String code, @RequestBody PartnerConfigurationRequest request) {
        return ok(PartnerApiMapper.view(service.update(code, PartnerApiMapper.entity(request))));
    }

    @GetMapping("/{code}/certificates")
    public Response<List<CertificateView>> certificates(@PathVariable String code) {
        return ok(service.certificates(code).stream().map(PartnerApiMapper::view).toList());
    }

    @PostMapping("/{code}/certificates")
    @ResponseStatus(HttpStatus.CREATED)
    public Response<CertificateView> certificate(@PathVariable String code, @RequestParam MultipartFile file, @RequestParam(defaultValue = "ACTIVE") EdiEnum.CertStatus status) throws IOException {
        if (file.getSize() > 65536)
            throw new IllegalArgumentException("证书不能超过64KB");
        return ok(PartnerApiMapper.view(service.uploadCertificate(code, file.getBytes(), status)));
    }

    @GetMapping("/{code}/rules")
    public Response<List<PartnerRuleDto>> rules(@PathVariable String code) {
        return ok(service.rules(code).stream().map(PartnerApiMapper::view).toList());
    }

    @PutMapping("/{code}/rules")
    public Response<PartnerRuleDto> rule(@PathVariable String code, @RequestBody PartnerRuleDto rule) {
        return ok(PartnerApiMapper.view(service.saveRule(code, PartnerApiMapper.rule(rule))));
    }
}
