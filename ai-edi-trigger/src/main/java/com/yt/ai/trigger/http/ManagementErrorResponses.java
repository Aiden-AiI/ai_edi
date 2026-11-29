package com.yt.ai.trigger.http;

import com.yt.ai.api.response.Response;
import com.yt.ai.types.enums.ResponseCode;
import com.yt.ai.types.exception.AppException;
import com.yt.ai.types.observability.TechnicalFailure;
import org.slf4j.Logger;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MissingServletRequestParameterException;
import java.util.NoSuchElementException;

/** Shared translation with explicitly retained legacy and AS2 HTTP contracts. */
public final class ManagementErrorResponses {
    private ManagementErrorResponses() {}

    public static ResponseEntity<Response<Void>> as2(Exception error) {
        int status=error instanceof SecurityException?403:error instanceof NoSuchElementException?404:error instanceof IllegalStateException?409:400;
        String code = (error instanceof NoSuchElementException && error.getMessage() != null && error.getMessage().contains("伙伴"))
                ? ResponseCode.PARTNER_NOT_FOUND.getCode()
                : String.valueOf(status);
        String message=error instanceof IllegalArgumentException||error instanceof IllegalStateException||error instanceof SecurityException||error instanceof NoSuchElementException
                ?error.getMessage():"AS2处理失败，请检查证书、密码、存储和请求格式";
        return ResponseEntity.status(status).body(new Response<>(code,message,null));
    }

    public static Response<Void> legacy(Exception error) {
        if(error instanceof AppException business) return new Response<>(business.getCode(),infoOf(business),null);
        if(error instanceof MissingServletRequestParameterException) return new Response<>(ResponseCode.ILLEGAL_PARAMETER.getCode(),error.getMessage(),null);
        if(error instanceof NoSuchElementException) {
            String msg = error.getMessage() == null || error.getMessage().isBlank() ? "资源不存在" : error.getMessage();
            String code = msg.contains("伙伴") ? ResponseCode.PARTNER_NOT_FOUND.getCode() : "404";
            return new Response<>(code, msg, null);
        }
        String message=error instanceof IllegalArgumentException||error instanceof IllegalStateException||error instanceof SecurityException
                ?error.getMessage():ResponseCode.UN_ERROR.getInfo();
        return new Response<>(ResponseCode.UN_ERROR.getCode(),message==null?ResponseCode.UN_ERROR.getInfo():message,null);
    }

    /**
     * 兜底异常处理的状态码。
     *
     * 历史行为是一律 HTTP 200 + 业务码信封，导致探针与 5xx 告警永远拿不到信号，
     * 服务端崩溃与参数写错在监控上完全一样。这里只改一个问题：
     * <b>无法归因为调用方过错的异常返回 500</b>；已知的调用方错误（业务异常、缺参、
     * 参数/状态/安全/未找到）仍保留 200 信封，以免破坏既有集成方。
     */
    public static ResponseEntity<Response<Void>> unexpected(Exception error) {
        return ResponseEntity.status(isCallerFault(error) ? 200 : 500).body(legacy(error));
    }

    private static boolean isCallerFault(Exception error) {
        // Spring 已判定为客户端错误的异常（NoResourceFoundException=404、
        // 方法不支持=405、媒体类型不支持=415 等）自带状态码，不属服务故障，
        // 继续保持既有 200 信封，避免把"路径写错"报成 500。
        return error instanceof AppException
                || error instanceof MissingServletRequestParameterException
                || error instanceof org.springframework.web.ErrorResponse
                || error instanceof IllegalArgumentException
                || error instanceof IllegalStateException
                || error instanceof SecurityException
                || error instanceof NoSuchElementException;
    }

    public static void log(Logger log,String boundary,Exception error) {
        log.warn("EDI_FAILURE stage={} evidence={}",boundary,TechnicalFailure.capture(error));
    }

    private static String infoOf(AppException error) {
        if(error.getInfo()!=null&&!error.getInfo().isBlank()) return error.getInfo();
        for(ResponseCode code:ResponseCode.values()) if(code.getCode().equals(error.getCode())) return code.getInfo();
        return ResponseCode.UN_ERROR.getInfo();
    }
}
