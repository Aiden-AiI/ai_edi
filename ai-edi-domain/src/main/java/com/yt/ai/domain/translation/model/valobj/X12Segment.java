package com.yt.ai.domain.translation.model.valobj;

import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 一个 X12 段。elements 不含段标识符，下标与 X12 元素序号一致：getElement(1) 即 BEG01。
 * 复合元素保留原文，用 {@link #getComponent} 按组件分隔符拆分。
 */
public record X12Segment(String tag, List<String> elements) {

    public X12Segment {
        elements = List.copyOf(elements);
    }

    public static X12Segment of(String tag, String... elements) {
        return new X12Segment(tag, Arrays.asList(elements));
    }

    /** 1-based；超出范围返回空串，与 X12 省略尾部空元素的约定一致。 */
    public String getElement(int position) {
        if (position < 1 || position > elements.size()) {
            return "";
        }
        String value = elements.get(position - 1);
        return value == null ? "" : value;
    }

    /** 复合元素的第 componentPosition 个组件，1-based。 */
    public String getComponent(int position, int componentPosition, char componentSeparator) {
        String[] parts = getElement(position).split(Pattern.quote(String.valueOf(componentSeparator)), -1);
        if (componentPosition < 1 || componentPosition > parts.length) {
            return "";
        }
        return parts[componentPosition - 1];
    }

    public int size() {
        return elements.size();
    }
}
