package com.yt.ai.governance;

import com.yt.ai.api.response.Response;
import com.yt.ai.ops.OpsForbiddenException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 全应用统一的伙伴权限/安全越权异常处理，确保所有控制器抛出 {@link OpsForbiddenException}
 * 或 {@link SecurityException} 时均返回标准 HTTP 403（code=8005）而非 500。
 */
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
@RestControllerAdvice
public class GovernanceSecurityExceptionHandler {

    @ExceptionHandler({OpsForbiddenException.class, SecurityException.class})
    public ResponseEntity<Response<Void>> forbidden(RuntimeException ex) {
        String msg = (ex.getMessage() == null || ex.getMessage().isBlank())
                ? "无权访问目标资源，请联系管理员授权"
                : ex.getMessage();
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(new Response<>("8005", msg, null));
    }
}
