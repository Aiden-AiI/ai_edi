package com.yt.ai.domain.order855.service;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.translation.model.valobj.X12Interchange;
import java.util.Objects;
import java.util.Set;

/** Business review rules are independent of database and transport code. */
public final class Order855Policy {
    private Order855Policy() {}
    public static void requireEnvelopeMatches(X12Interchange envelope,
                                              PartnerEntity partner) {
        var group = envelope.groups().get(0);
        if (!Objects.equals(envelope.senderId(), partner.getSelfIsaId())
                || !Objects.equals(envelope.receiverId(), partner.getIsaId())
                || !Objects.equals(envelope.senderQualifier(), partner.getSelfIsaQualifier())
                || !Objects.equals(envelope.receiverQualifier(), partner.getIsaQualifier())
                || !Objects.equals(envelope.usageIndicator(), partner.getUsageIndicator())
                || !Objects.equals(group.senderCode(), partner.getSelfGsId())
                || !Objects.equals(group.receiverCode(), partner.getGsId()))
            throw new IllegalArgumentException("伙伴X12身份或测试/生产标识已改变，禁止发送原冻结确认");
    }
    public static String currentOrderLabel(String syncStatus, String deliveryStatus) {
        if (deliveryStatus == null) return switch (syncStatus) {
            case "SYNCED" -> "待订单确认";
            case "ERROR" -> "同步失败";
            case "UNCONFIRMED" -> "同步结果待核对";
            case "DISPATCHING" -> "同步中";
            default -> "待同步";
        };
        return switch (deliveryStatus) {
            case "SENT" -> "确认已回传（MDN已验证）";
            case "WAITING_MDN" -> "确认已发出（等待异步MDN）";
            case "SENDING" -> "确认回传中";
            case "QUEUED" -> "确认已排队回传";
            case "ERROR" -> "确认回传失败";
            case "UNCONFIRMED" -> "确认送达待核对";
            default -> "已收到确认，待回传";
        };
    }
    public static void requireSendable(String status, boolean confirmed, String note) {
        if (!confirmed) throw new IllegalArgumentException("请明确确认发送855");
        if (!Set.of("READY", "ERROR", "UNCONFIRMED").contains(status))
            throw new IllegalArgumentException("任务已排队、发送中或已送达，不可重复发送");
        if ("UNCONFIRMED".equals(status) && (note == null || note.isBlank()))
            throw new IllegalArgumentException("须核对对方未收到855，并填写核对说明后重试");
        if (note != null && note.length() > 500) throw new IllegalArgumentException("核对说明最多500字");
    }
}
