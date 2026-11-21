package com.yt.ai.domain.translation.model.valobj;

import java.util.List;

/** 交换（ISA..IEA）。ID 字段已去除 ISA 定长填充的尾部空格。 */
public record X12Interchange(
        X12Delimiters delimiters,
        String senderQualifier,
        String senderId,
        String receiverQualifier,
        String receiverId,
        String date,
        String time,
        String version,
        String controlNumber,
        boolean ackRequested,
        String usageIndicator,
        List<X12FunctionalGroup> groups) {

    public X12Interchange {
        groups = List.copyOf(groups);
    }
}
