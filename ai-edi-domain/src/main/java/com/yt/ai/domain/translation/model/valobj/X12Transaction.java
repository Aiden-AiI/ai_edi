package com.yt.ai.domain.translation.model.valobj;

import java.util.List;

/**
 * 一个事务集（ST..SE）。segments 为 ST 与 SE 之间的业务段，不含 ST/SE 本身。
 * 846 等大文件不走这个模型，而是由翻译层流式处理。
 */
public record X12Transaction(String transactionSetCode, String controlNumber, List<X12Segment> segments) {

    public X12Transaction {
        segments = List.copyOf(segments);
    }

    public List<X12Segment> findSegments(String tag) {
        return segments.stream().filter(s -> s.tag().equals(tag)).toList();
    }

    public X12Segment firstSegment(String tag) {
        return segments.stream().filter(s -> s.tag().equals(tag)).findFirst().orElse(null);
    }
}
