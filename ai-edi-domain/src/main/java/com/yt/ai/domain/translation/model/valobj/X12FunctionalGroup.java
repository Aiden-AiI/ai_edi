package com.yt.ai.domain.translation.model.valobj;

import java.util.List;

/** 功能组（GS..GE）。 */
public record X12FunctionalGroup(
        String functionalId,
        String senderCode,
        String receiverCode,
        String date,
        String time,
        String controlNumber,
        String version,
        List<X12Transaction> transactions) {

    public X12FunctionalGroup {
        transactions = List.copyOf(transactions);
    }
}
