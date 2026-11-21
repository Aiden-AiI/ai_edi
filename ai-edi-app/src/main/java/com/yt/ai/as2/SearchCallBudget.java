package com.yt.ai.as2;

import java.util.Locale;

/** Per conversation turn: three searches and two page extracts. */
public final class SearchCallBudget {
    private int searches;
    private int extracts;

    public void consume(String qualifiedName) {
        String name = qualifiedName == null ? "" : qualifiedName.toLowerCase(Locale.ROOT);
        if (name.contains("search")) {
            if (++searches > 3) throw new IllegalArgumentException("本轮网页搜索已达3次上限，请根据已有结果回答");
        } else if (name.contains("extract")) {
            if (++extracts > 2) throw new IllegalArgumentException("本轮页面提取已达2次上限，请根据已有结果回答");
        }
    }
}
