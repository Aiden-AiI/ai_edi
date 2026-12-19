package com.yt.ai.ops;

import com.yt.ai.api.response.Response;
import com.yt.ai.trigger.http.ManagementErrorResponses;
import com.yt.ai.types.enums.ResponseCode;
import com.yt.ai.types.exception.AppException;
import java.util.NoSuchElementException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** 运维告警、证书与统一异常中心控制器异常处理：严格映射 400/403(8005)/404/409/412。 */
@Slf4j
@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes = {AlertController.class, ExceptionHubController.class, DocumentReconcileController.class, OpsWorkItemController.class, CustomReconcileController.class})
public class OpsControllerAdvice {

    @ExceptionHandler({OpsForbiddenException.class, SecurityException.class})
    public ResponseEntity<Response<Void>> forbidden(RuntimeException ex) {
        return ResponseEntity.status(403)
                .body(new Response<>(ResponseCode.ADMIN_FORBIDDEN.getCode(), ex.getMessage(), null));
    }

    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<Response<Void>> notFound(NoSuchElementException ex) {
        return ResponseEntity.status(404)
                .body(new Response<>(ResponseCode.ILLEGAL_PARAMETER.getCode(), ex.getMessage(), null));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Response<Void>> badRequest(IllegalArgumentException ex) {
        return ResponseEntity.status(400)
                .body(new Response<>(ResponseCode.ILLEGAL_PARAMETER.getCode(), ex.getMessage(), null));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Response<Void>> conflict(IllegalStateException ex) {
        return ResponseEntity.status(409)
                .body(new Response<>(ResponseCode.UN_ERROR.getCode(), ex.getMessage(), null));
    }

    @ExceptionHandler(OpsCommandService.PreconditionFailedException.class)
    public ResponseEntity<Response<Void>> preconditionFailed(OpsCommandService.PreconditionFailedException ex) {
        return ResponseEntity.status(412)
                .body(new Response<>(ResponseCode.UN_ERROR.getCode(), ex.getMessage(), null));
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<Response<Void>> missingHeader(MissingRequestHeaderException ex) {
        return ResponseEntity.status(400)
                .body(new Response<>(ResponseCode.ILLEGAL_PARAMETER.getCode(), "缺少必填请求头: " + ex.getHeaderName(), null));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Response<Void>> unreadableBody(HttpMessageNotReadableException ex) {
        return ResponseEntity.status(400)
                .body(new Response<>(ResponseCode.ILLEGAL_PARAMETER.getCode(), "请求体格式无效", null));
    }

    @ExceptionHandler(AppException.class)
    public ResponseEntity<Response<Void>> appError(AppException ex) {
        return ResponseEntity.status(400).body(new Response<>(ex.getCode(), ex.getInfo(), null));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Response<Void>> unknown(Exception ex) {
        ManagementErrorResponses.log(log, "ops-api", ex);
        return ResponseEntity.status(500)
                .body(new Response<>(ResponseCode.UN_ERROR.getCode(), "运维服务内部异常", null));
    }
}
