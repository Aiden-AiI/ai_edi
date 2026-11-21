package com.yt.ai.domain.translation.service;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.translation.model.valobj.X12Interchange;
import java.util.Objects;
import java.util.Set;

/** Business review rules are independent of database and transport code. */
public final class OutboundDocumentPolicy {
    private OutboundDocumentPolicy() {}
    public static void requireEnvelopeMatches(X12Interchange envelope,
                                              PartnerEntity partner) {
        var group = envelope.groups().get(0);
        if (!Objects.equals(envelope.senderId(), partner.getSelfIsaId())
                || !Objects.equals(envelope.receiverId(), partner.getIsaId())
                || !Objects.equals(envelope.senderQualifier(), effective(partner.getSelfIsaQualifier(), "ZZ"))
                || !Objects.equals(envelope.receiverQualifier(), effective(partner.getIsaQualifier(), "ZZ"))
                || !Objects.equals(envelope.usageIndicator(), partner.getUsageIndicator())
                || !Objects.equals(group.senderCode(), effective(partner.getSelfGsId(), partner.getSelfIsaId()))
                || !Objects.equals(group.receiverCode(), effective(partner.getGsId(), partner.getIsaId())))
            throw new IllegalArgumentException("伙伴X12身份或测试/生产标识已改变，禁止发送原冻结报文");
    }
    private static String effective(String configured, String fallback) {
        return configured == null || configured.isBlank() ? fallback : configured;
    }
    public static void requireSendable(String status, boolean confirmed, String note) {
        if (!confirmed) throw new IllegalArgumentException("请明确确认发送业务报文");
        if (!Set.of("READY", "ERROR", "UNCONFIRMED").contains(status))
            throw new IllegalArgumentException("任务已排队、发送中或已送达，不可重复发送");
        if ("UNCONFIRMED".equals(status) && (note == null || note.isBlank()))
            throw new IllegalArgumentException("须核对对方未收到报文，并填写核对说明后重试");
        if (note != null && note.length() > 500) throw new IllegalArgumentException("核对说明最多500字");
    }
}
