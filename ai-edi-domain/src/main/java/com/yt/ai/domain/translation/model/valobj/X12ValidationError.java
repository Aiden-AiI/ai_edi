package com.yt.ai.domain.translation.model.valobj;

import java.util.ArrayList;
import java.util.List;

/** X12 语法或实现指南校验错误。position 为 1-based 段序号（从 ISA 起算）。 */
public record X12ValidationError(int position, String segmentTag, String location, String code, String message) {

    public static List<X12ValidationError> none() {
        return List.of();
    }

    public static List<X12ValidationError> of(X12ValidationError... errors) {
        return List.of(errors);
    }

    public static List<X12ValidationError> mutable() {
        return new ArrayList<>();
    }
}
