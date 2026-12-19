package com.yt.ai.as2;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yt.ai.domain.ai.model.ToolOutcome;
import com.yt.ai.domain.order.model.Order850Models;
import com.yt.ai.order855.Order855Service;
import com.yt.ai.order856.Order856Service;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * Read-only view of one purchase order across its documents: the inbound 850 and its lines, the 855 confirmation,
 * 856 shipments, the AS2 MDN of each outbound send and the partner's 997. Each section reports its own gaps so a
 * missing source never makes the others look absent.
 */
@Slf4j
@Service
public class OrderLifecycleService {
    public record Lifecycle(String text, List<Map<String, String>> references, ToolOutcome outcome) {}
    private record Finding(String code, String jobId, String partner, String document, String status, String guidance) {}

    private static final int MAX_LINES = 20;
    private static final int MAX_FINDINGS = 20;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.of("Asia/Shanghai"));
    private final Order850Database orders;
    private final Order855Service confirmations;
    private final Order856Service shipments;
    private final FunctionalAckQueryService acks;
    private final As2Runtime as2;
    private final ObjectMapper json;

    public OrderLifecycleService(Order850Database orders, Order855Service confirmations, Order856Service shipments,
                                 FunctionalAckQueryService acks, As2Runtime as2, ObjectMapper json) {
        this.orders = orders; this.confirmations = confirmations; this.shipments = shipments;
        this.acks = acks; this.as2 = as2; this.json = json;
    }

    public Lifecycle lookup(String orderId, String partner) throws Exception {
        if (orderId == null || orderId.isBlank() || orderId.length() > 128) throw new IllegalArgumentException("请提供完整订单号");
        com.yt.ai.governance.PartnerScopeFilter.requirePartner(partner);
        var allowed = com.yt.ai.governance.PartnerScopeFilter.allowedPartners();
        String p = (partner == null || partner.isBlank()) ? null : partner;
        var page = allowed == null
                ? orders.jobs(p, null, orderId, 1, 100)
                : orders.jobs(p, null, orderId, 1, 100, allowed);
        var found = page.items().stream()
                .filter(j -> j.orderId().equals(orderId) && com.yt.ai.governance.PartnerScopeFilter.allows(j.partnerCode()))
                .toList();
        if (found.isEmpty() && page.total() > page.items().size()) {
            found = orders.exactOrderJobs(p, orderId, allowed).stream()
                    .filter(j -> j.orderId().equals(orderId) && com.yt.ai.governance.PartnerScopeFilter.allows(j.partnerCode()))
                    .toList();
        }
        var data = json.createObjectNode().put("orderId", orderId).put("count", found.size());
        if (found.isEmpty())
            return new Lifecycle("没有找到订单号 " + orderId + " 的850订单" + (partner == null || partner.isBlank() ? "" : "（伙伴 " + partner + "）")
                    + "。请核对单号是否完整，或在通信记录中查看尚未转换的报文。", List.of(),
                    new ToolOutcome(ToolOutcome.Status.EMPTY, "NOT_APPLICABLE", "", false, data));
        var confirmed = confirmations.currentStates(found);
        var shipped = shipments.currentStates(found);
        var parts = new ArrayList<String>();
        var refs = new ArrayList<Map<String, String>>();
        var gaps = new ArrayList<String>();
        var findings = new ArrayList<Finding>();
        ArrayNode summaries = data.putArray("orders");
        for (var job : found) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            var summary = summaries.addObject().put("partner", job.partnerCode()).put("status", job.status());
            parts.add(describe(job, confirmed.get(job.id()), shipped.get(job.id()), summary, gaps, findings));
            refs.add(Map.of("label", job.partnerCode() + " · " + job.orderId(), "url",
                    "#/order-sync?partner=" + job.partnerCode() + "&query=" + job.orderId()));
        }
        if (page.total() > page.items().size()) gaps.add("同号候选超过100条，仅核对了前100条");
        if (!findings.isEmpty()) {
            parts.add("**需关注（根据已读取的状态）**：\n" + findings.stream().limit(MAX_FINDINGS)
                    .map(f -> "- " + f.partner() + " · " + f.document() + " " + f.status() + "（订单记录 " + f.jobId() + "）：" + f.guidance())
                    .reduce((a, b) -> a + "\n" + b).orElse(""));
            if (findings.size() > MAX_FINDINGS) parts.add("还有 " + (findings.size() - MAX_FINDINGS) + " 项未在摘要中展开。请缩小伙伴或订单范围。");
        }
        if (!gaps.isEmpty()) parts.add("> 未能核对：" + String.join("；", gaps));
        data.put("gaps", gaps.size());
        data.put("findingCount", findings.size());
        data.put("findingsTruncated", findings.size() > MAX_FINDINGS);
        ArrayNode structuredFindings = data.putArray("findings");
        findings.stream().limit(MAX_FINDINGS).forEach(f -> structuredFindings.addObject()
                .put("code", f.code()).put("jobId", f.jobId()).put("partner", f.partner())
                .put("document", f.document()).put("status", f.status()).put("guidance", f.guidance()));
        var status = gaps.isEmpty() ? ToolOutcome.Status.SUCCESS : ToolOutcome.Status.PARTIAL;
        return new Lifecycle(String.join("\n\n", parts), refs,
                new ToolOutcome(status, "NOT_APPLICABLE", gaps.isEmpty() ? "" : "INCOMPLETE_ORDER_EVIDENCE", false, data));
    }

    private String describe(Order850Models.Job job, Order855Service.CurrentState confirmation, Order856Service.ShipmentState shipment,
                            ObjectNode summary, List<String> gaps, List<Finding> findings) {
        var out = new ArrayList<String>();
        out.add("### " + job.partnerCode() + " · " + job.orderId() + ("T".equals(job.usageIndicator()) ? "（测试）" : ""));
        out.add("- **850 订单**：" + job.status() + " · 接收 " + time(job.timestamp()) + (blank(job.detail()) ? "" : " · " + clip(job.detail(), 160)));
        recordDeliveryFinding(job, "850", job.status(), findings);
        out.add("- **入站 MDN**：" + inboundMdn(job, gaps));
        out.add(lines(job.body()));

        if (confirmation == null || confirmation.confirmationId() == null) {
            out.add("- **855 确认**：尚未生成或收到关联的855" + (confirmation == null ? "" : "（" + confirmation.label() + "）"));
            summary.put("confirmation", "NONE");
        } else {
            summary.put("confirmation", Objects.toString(confirmation.deliveryStatus(), ""));
            out.add("- **855 确认**：" + confirmation.label() + " · 发送状态 " + confirmation.deliveryStatus()
                    + (blank(confirmation.detail()) ? "" : " · " + clip(confirmation.detail(), 120)));
            recordDeliveryFinding(job, "855", confirmation.deliveryStatus(), findings);
            outbound("855", () -> confirmations.get(job.partnerCode(), confirmation.confirmationId()).eventId(), job, out, gaps, findings);
        }

        if (shipment == null || shipment.notices() == 0) {
            out.add("- **856 发货**：尚未发货（没有关联的856）" + (shipment == null || shipment.progress() == null ? "" : " · " + shipment.label()));
            summary.put("shipments", 0);
        } else {
            summary.put("shipments", shipment.notices()).put("shipmentStatus", shipment.deliveryStatus());
            out.add("- **856 发货**：" + shipment.label() + " · 共 " + shipment.notices() + " 份ASN · 最新发送状态 " + shipment.deliveryStatus());
            recordDeliveryFinding(job, "856", shipment.deliveryStatus(), findings);
            try {
                var detail = shipments.detail(job.partnerCode(), shipment.id());
                var notice = detail.shipment();
                out.add("  - 最新ASN " + Objects.toString(notice.asnNumber(), detail.job().asnNumber()) + " · 发货日期 " + Objects.toString(notice.asnDate(), "未知")
                        + " · " + notice.packages().size() + " 箱 · " + notice.itemCount() + " 行 · 数量 " + notice.quantity().stripTrailingZeros().toPlainString());
                for (var pkg : notice.packages().stream().limit(5).toList())
                    out.add("  - 箱 " + pkg.number() + (blank(pkg.carrier()) ? "" : " · " + pkg.carrier()) + (blank(pkg.trackingNumber()) ? "" : " · 运单 " + pkg.trackingNumber()));
                if (detail.progress() != null) for (var line : detail.progress().lines().stream().limit(MAX_LINES).toList())
                    out.add("  - " + Objects.toString(line.sku(), line.part()) + "：订购 " + num(line.ordered()) + " · 已发 " + num(line.shipped()) + " · 未发 " + num(line.remaining()));
                outbound("856", () -> detail.job().eventId(), job, out, gaps, findings);
            } catch (Exception e) {
                gaps.add("856明细（" + e.getClass().getSimpleName() + "）");
            }
        }
        return String.join("\n", out);
    }

    private interface EventSource { String eventId() throws Exception; }

    /** MDN and 997 for one outbound send; the 997 is tracked per AS2 event, not per order. */
    private void outbound(String doc, EventSource source, Order850Models.Job job, List<String> out, List<String> gaps, List<Finding> findings) {
        String eventId;
        try { eventId = source.eventId(); }
        catch (Exception e) { gaps.add(doc + "发送记录（" + e.getClass().getSimpleName() + "）"); return; }
        if (blank(eventId)) { out.add("  - " + doc + " 尚未发出，没有MDN与997"); return; }
        try {
            var event = as2.event(job.partnerCode(), eventId);
            out.add("  - " + doc + " MDN：" + mdnLabel(event.status()) + " · " + time(event.timestamp()));
            switch (Objects.toString(event.status(), "")) {
                case "SEND_FAILED", "MDN_NEGATIVE" -> findings.add(new Finding("MDN_FAILURE", job.id(), job.partnerCode(), doc + " MDN", event.status(), "核对发送记录、签名与伙伴回执；不要仅凭发送请求判定送达。"));
                case "UNCONFIRMED" -> findings.add(new Finding("MDN_UNCONFIRMED", job.id(), job.partnerCode(), doc + " MDN", event.status(), "先核对对方是否收到及回执关联，再决定是否重发。"));
                default -> { }
            }
        } catch (Exception e) { gaps.add(doc + " MDN（" + e.getClass().getSimpleName() + "）"); }
        try {
            var ack = acks.events(List.of(eventId)).get(eventId);
            String ackStatus = ack == null ? "NOT_TRACKED" : ack.status();
            out.add("  - " + doc + " 997：" + ackLabel(ackStatus));
            switch (ackStatus) {
                case "ACK_REJECTED", "ACK_PARTIAL", "ACK_ACCEPTED_WITH_ERRORS" -> findings.add(new Finding("FUNCTIONAL_ACK_PROBLEM", job.id(), job.partnerCode(), doc + " 997", ackStatus, "核对997原文中的功能组和交易集结果，定位被拒或有错误的部分。"));
                case "ACK_UNVERIFIED", "ACK_TIMEOUT" -> findings.add(new Finding("FUNCTIONAL_ACK_UNCERTAIN", job.id(), job.partnerCode(), doc + " 997", ackStatus, "核对997关联与伙伴回执；当前不能确认功能验收结果。"));
                default -> { }
            }
        } catch (Exception e) { gaps.add(doc + " 997（" + e.getClass().getSimpleName() + "）"); }
    }

    private static void recordDeliveryFinding(Order850Models.Job job, String document, String status, List<Finding> findings) {
        if ("ERROR".equals(status))
            findings.add(new Finding("DELIVERY_ERROR", job.id(), job.partnerCode(), document, status, "查看该单据的执行记录与失败原因，修复后按业务流程处理。"));
        else if ("UNCONFIRMED".equals(status))
            findings.add(new Finding("DELIVERY_UNCONFIRMED", job.id(), job.partnerCode(), document, status, "先核对对端业务或传输结果，避免在结果不明时直接重发。"));
    }

    private String inboundMdn(Order850Models.Job job, List<String> gaps) {
        try {
            var source = blank(job.sourceId()) ? null : orders.source(job.sourceId());
            if (source == null || !job.partnerCode().equals(source.partnerCode()) || blank(source.messageId())) return "未找到原始AS2报文记录";
            var event = as2.events(job.partnerCode()).stream().filter(e -> source.messageId().equals(e.messageId()) && "IN".equals(e.direction())).findFirst().orElse(null);
            if (event == null) return "已接收（报文 " + clip(source.messageId(), 60) + "），通信记录已滚出最近100条";
            return switch (event.status()) {
                case "RECEIVED", "DUPLICATE_RECEIVED" -> "已验签解密，已按伙伴MDN设置返回回执 · " + time(event.timestamp());
                case "MDN_NEGATIVE" -> "已返回否定MDN：" + clip(event.detail(), 120);
                default -> event.status() + " · " + clip(event.detail(), 120);
            };
        } catch (Exception e) {
            gaps.add("入站MDN（" + e.getClass().getSimpleName() + "）");
            return "无法读取";
        }
    }

    static String mdnLabel(String status) {
        return switch (Objects.toString(status, "")) {
            case "MDN_VERIFIED" -> "已收到并验证通过";
            case "SENDING" -> "发送中，尚未收到MDN";
            case "SEND_FAILED" -> "发送失败，没有MDN";
            case "UNCONFIRMED" -> "已发出但MDN未确认（需人工核对）";
            case "" -> "未知";
            default -> status;
        };
    }

    static String ackLabel(String status) {
        return switch (status) {
            case "ACK_RECEIVED" -> "已收到，接受";
            case "ACK_ACCEPTED_WITH_ERRORS" -> "已收到，接受但有错误";
            case "ACK_PARTIAL" -> "已收到，部分接受";
            case "ACK_REJECTED" -> "已收到，拒绝";
            case "ACK_UNVERIFIED" -> "收到但无法核对";
            case "WAITING_997" -> "等待中";
            case "ACK_TIMEOUT" -> "超时未收到";
            case "NOT_REQUIRED" -> "伙伴不要求997";
            default -> "未跟踪（伙伴未配置997期望）";
        };
    }

    private String lines(JsonNode body) {
        if (body == null || body.isMissingNode() || body.isNull()) return "- **明细**：订单内容不可用";
        JsonNode order = body.has("yt_order") ? body.get("yt_order") : body.has("purchaseOrder") ? body.get("purchaseOrder") : body;
        var header = new ArrayList<String>();
        JsonNode items = null;
        for (var it = order.fields(); it.hasNext(); ) {
            var field = it.next();
            var value = field.getValue();
            if (value.isValueNode() && !value.asText().isBlank() && header.size() < 12) header.add(field.getKey() + "=" + clip(value.asText(), 60));
            else if (items == null && (value.isArray() && !value.isEmpty() && value.get(0).isObject()
                    || value.isObject() && field.getKey().toLowerCase(Locale.ROOT).matches(".*(detail|item|line).*"))) items = value;
        }
        var out = new ArrayList<String>();
        out.add("- **订单头**：" + (header.isEmpty() ? "无" : String.join("，", header)));
        if (items == null) { out.add("- **明细**：未识别到明细行"); return String.join("\n", out); }
        var rows = items.isArray() ? items : json.createArrayNode().add(items);
        out.add("- **明细**：共 " + rows.size() + " 行" + (rows.size() > MAX_LINES ? "，以下为前 " + MAX_LINES + " 行" : ""));
        int index = 0;
        for (var row : rows) {
            if (++index > MAX_LINES) break;
            var cells = new ArrayList<String>();
            for (var it = row.fields(); it.hasNext() && cells.size() < 8; ) {
                var cell = it.next();
                if (cell.getValue().isValueNode() && !cell.getValue().asText().isBlank()) cells.add(cell.getKey() + "=" + clip(cell.getValue().asText(), 40));
            }
            out.add("  " + index + ". " + String.join("，", cells));
        }
        return String.join("\n", out);
    }

    private static String time(String iso) {
        if (blank(iso)) return "时间未知";
        try { return TIME.format(Instant.parse(iso)); } catch (RuntimeException e) { return iso; }
    }
    private static String num(java.math.BigDecimal value) { return value == null ? "-" : value.stripTrailingZeros().toPlainString(); }
    private static boolean blank(String value) { return value == null || value.isBlank(); }
    private static String clip(String value, int max) {
        String text = Objects.toString(value, "").replaceAll("\\s+", " ").strip();
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }
}
