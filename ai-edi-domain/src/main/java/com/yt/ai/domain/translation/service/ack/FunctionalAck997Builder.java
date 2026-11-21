package com.yt.ai.domain.translation.service.ack;

import com.yt.ai.domain.translation.model.valobj.X12Interchange;
import com.yt.ai.domain.translation.model.valobj.X12Segment;
import com.yt.ai.domain.translation.model.valobj.X12Transaction;
import com.yt.ai.domain.translation.model.valobj.X12ValidationError;
import com.yt.ai.types.enums.EdiEnum;

import java.util.ArrayList;
import java.util.List;

/**
 * 根据入站事务集校验结果生成 997 业务段（不含信封）。
 * AK5：无错误为 A；有错误但事务集仍可理解为 E；无法理解为 R。第一期凡有校验错误即 R。
 */
public final class FunctionalAck997Builder {

    private FunctionalAck997Builder() {
    }

    public static List<X12Segment> build(X12Interchange inbound, List<X12ValidationError> errors) {
        List<X12Segment> segments = new ArrayList<>();
        inbound.groups().forEach(group -> {
            segments.add(X12Segment.of("AK1", group.functionalId(), group.controlNumber()));
            group.transactions().forEach(tx -> appendTransactionAck(segments, tx, errors));
            String ak9Status = errors.isEmpty() ? "A" : "R";
            segments.add(X12Segment.of("AK9",
                    ak9Status,
                    String.valueOf(group.transactions().size()),
                    String.valueOf(group.transactions().size()),
                    errors.isEmpty() ? String.valueOf(group.transactions().size()) : "0"));
        });
        return segments;
    }

    public static EdiEnum.AckStatus overallStatus(List<X12ValidationError> errors) {
        return errors == null || errors.isEmpty() ? EdiEnum.AckStatus.A : EdiEnum.AckStatus.R;
    }

    private static void appendTransactionAck(List<X12Segment> segments, X12Transaction tx, List<X12ValidationError> errors) {
        segments.add(X12Segment.of("AK2", tx.transactionSetCode(), tx.controlNumber()));
        List<X12ValidationError> txErrors = errors == null ? List.of() : errors;
        for (X12ValidationError error : txErrors) {
            segments.add(X12Segment.of("AK3",
                    nullToEmpty(error.segmentTag()),
                    String.valueOf(error.position()),
                    "",
                    nullToEmpty(error.code())));
            if (error.location() != null && !error.location().isBlank()) {
                segments.add(X12Segment.of("AK4",
                        error.location(),
                        "",
                        nullToEmpty(error.code()),
                        clip(error.message(), 80)));
            }
        }
        segments.add(X12Segment.of("AK5", txErrors.isEmpty() ? "A" : "R"));
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static String clip(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
