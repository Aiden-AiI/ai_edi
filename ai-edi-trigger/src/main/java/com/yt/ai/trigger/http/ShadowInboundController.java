package com.yt.ai.trigger.http;

import com.yt.ai.api.response.Response;
import com.yt.ai.cases.inbound.IInboundMessageService;
import com.yt.ai.cases.inbound.IInboundMessageService.InboundResult;
import com.yt.ai.domain.partner.adapter.repository.IPartnerRepository;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ShadowInboundController {

    private final IInboundMessageService inboundMessageService;
    private final IPartnerRepository partners;
    private final LegacyInboundAccess access;

    public ShadowInboundController(IInboundMessageService inboundMessageService) {
        this(inboundMessageService, null, new LegacyInboundAccess(false, ""));
    }

    @Autowired
    public ShadowInboundController(IInboundMessageService inboundMessageService,
            IPartnerRepository partners, LegacyInboundAccess access) {
        this.inboundMessageService = inboundMessageService;
        this.partners = partners;
        this.access = access;
    }

    @PostMapping(value = "/api/shadow/inbound")
    public Response<InboundResult> ingest(@RequestParam("partnerCode") String partnerCode,
                                          @RequestHeader(value = "AS2-Message-ID", required = false) String as2MessageId,
                                          HttpServletRequest request) throws IOException {
        try (LegacyInboundAccess.Admission ignored = access.acquire(request)) {
            access.requirePartner(partners.findByCode(partnerCode).orElse(null));
            try (InputStream body = access.limited(request.getInputStream())) {
                return Responses.ok(inboundMessageService.ingestX12(partnerCode, body, as2MessageId));
            }
        }
    }
}
