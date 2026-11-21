package com.yt.ai.domain.translation.model.valobj;

/**
 * X12 分隔符。repetition 在 004010 中未使用（ISA11 为标准标识符 U），此时为 null。
 */
public record X12Delimiters(char element, char segment, char component, Character repetition) {

    public static final X12Delimiters DEFAULT = new X12Delimiters('*', '~', '>', null);
}
