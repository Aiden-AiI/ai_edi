package com.yt.ai.infrastructure.dao;

import com.yt.ai.domain.evidence.adapter.repository.IReadOnlyLogQuery;
import org.springframework.stereotype.Component;

/** OpenObserve search statements. The remote API has no parameter binding, so identifiers are restricted and literals escaped. */
@Component
public final class OpenObserveLogMapper implements IReadOnlyLogQuery {
    public String byOrder(String stream, String field, String order) {
        if (order==null || order.isBlank() || order.length()>128 || order.chars().anyMatch(x->x<32))
            throw new IllegalArgumentException("请填写有效订单号");
        String literal=order.replace("'","''");
        String filter=field==null || field.isBlank() ? "match_all('"+literal+"')" : identifier(field)+" = '"+literal+"'";
        return "SELECT * FROM "+identifier(stream)+" WHERE "+filter+" ORDER BY _timestamp DESC";
    }
    public String byTrace(String stream, String field, String trace) {
        if(trace==null || !trace.matches("[a-zA-Z0-9_-]{8,128}")) throw new IllegalArgumentException("无效的 trace 标识");
        return "SELECT * FROM "+identifier(stream)+" WHERE "+identifier(field)+" = '"+trace+"' ORDER BY _timestamp DESC";
    }
    private static String identifier(String value) {
        if(value==null || !value.matches("[a-zA-Z_][a-zA-Z0-9_]{0,63}")) throw new IllegalArgumentException("日志查询字段名格式无效");
        return "\""+value+"\"";
    }
}
