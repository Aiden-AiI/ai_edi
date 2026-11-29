package com.yt.ai.ops;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.api.response.Response;
import com.yt.ai.as2.FunctionalAckQueryService;
import com.yt.ai.domain.evidence.adapter.repository.IEventIndexRepository;
import com.yt.ai.governance.PartnerScopeFilter;
import com.yt.ai.types.enums.PermissionCode;
import com.yt.ai.types.enums.ResponseCode;
import com.yt.ai.types.security.RequirePermission;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

/** P2-1 统一报文中心：收敛跨伙伴 AS2/X12 事件检索并关联 997 状态。 */
@RestController
@RequestMapping("/api/admin/messages")
public class UnifiedMessageController {

    public record UnifiedMessageItem(
            String id,
            String partnerCode,
            String direction,
            String messageId,
            String status,
            String timestamp,
            String detail,
            int bytes,
            List<String> docTypes,
            List<String> orderNumbers,
            String ackStatus) {}

    public record UnifiedMessagePage(
            List<UnifiedMessageItem> items,
            long total,
            int page,
            int size) {}

    private final IEventIndexRepository eventIndex;
    private final FunctionalAckQueryService ackService;
    private final ObjectMapper json;

    @Autowired
    public UnifiedMessageController(
            IEventIndexRepository eventIndex,
            @Autowired(required = false) FunctionalAckQueryService ackService,
            ObjectMapper json) {
        this.eventIndex = eventIndex;
        this.ackService = ackService;
        this.json = json;
    }

    @GetMapping("/unified")
    @RequirePermission(PermissionCode.VIEW)
    public Response<UnifiedMessagePage> unified(
            @RequestParam(required = false) String partner,
            @RequestParam(required = false) String direction,
            @RequestParam(required = false) String docType,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String query,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        PartnerScopeFilter.requirePartner(partner);
        var result = eventIndex.unifiedPage(new IEventIndexRepository.UnifiedQuery(
                partner,
                PartnerScopeFilter.allowedPartners(),
                direction,
                docType,
                status,
                query,
                page,
                size));
        List<RawParsed> parsed = new ArrayList<>();
        List<String> outboundIds = new ArrayList<>();
        for (String doc : result.documents()) {
            try {
                JsonNode root = json.readTree(doc);
                JsonNode ev = root.has("event") ? root.get("event") : root;
                JsonNode meta = root.path("metadata");
                String id = ev.path("id").asText("");
                String dir = ev.path("direction").asText("");
                List<String> docTypes = readStringList(meta.path("docTypes"));
                List<String> orders = readStringList(meta.path("orderNumbers"));
                parsed.add(new RawParsed(
                        id,
                        ev.path("partnerCode").asText(""),
                        dir,
                        ev.path("messageId").asText(""),
                        ev.path("status").asText(""),
                        ev.path("timestamp").asText(""),
                        ev.path("detail").asText(""),
                        ev.path("bytes").asInt(0),
                        docTypes,
                        orders));
                if ("OUT".equalsIgnoreCase(dir) && id.matches("[a-zA-Z0-9-]{1,64}")) {
                    outboundIds.add(id);
                }
            } catch (Exception ignored) {
            }
        }
        Map<String, FunctionalAckQueryService.View> ackMap =
                (ackService == null || outboundIds.isEmpty())
                        ? Map.of()
                        : ackService.events(outboundIds.stream().distinct().limit(100).toList());
        List<UnifiedMessageItem> items = parsed.stream()
                .map(r -> {
                    var ack = ackMap.get(r.id());
                    return new UnifiedMessageItem(
                            r.id(), r.partnerCode(), r.direction(), r.messageId(), r.status(),
                            r.timestamp(), r.detail(), r.bytes(), r.docTypes(), r.orderNumbers(),
                            ack == null ? null : ack.status());
                })
                .toList();
        return new Response<>(
                ResponseCode.SUCCESS.getCode(),
                ResponseCode.SUCCESS.getInfo(),
                new UnifiedMessagePage(items, result.total(), result.page(), result.size()));
    }

    private record RawParsed(
            String id,
            String partnerCode,
            String direction,
            String messageId,
            String status,
            String timestamp,
            String detail,
            int bytes,
            List<String> docTypes,
            List<String> orderNumbers) {}

    private static List<String> readStringList(JsonNode arr) {
        if (arr == null || !arr.isArray()) return List.of();
        List<String> out = new ArrayList<>();
        arr.forEach(n -> {
            String s = n.asText("");
            if (!s.isBlank()) out.add(s);
        });
        return List.copyOf(out);
    }
}
