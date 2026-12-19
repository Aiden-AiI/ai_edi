package com.yt.ai.trigger.http;

import com.yt.ai.api.response.Response;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.*;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import java.util.NoSuchElementException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;

@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes = PartnerConfigurationController.class)
public class PartnerApiExceptionHandler {

    private ResponseEntity<Response<Void>> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(new Response<>(String.valueOf(status.value()), message, null));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Response<Void>> bad(IllegalArgumentException e) {
        return error(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    @ExceptionHandler(SecurityException.class)
    public ResponseEntity<Response<Void>> forbidden(SecurityException e) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(new Response<>("8005", e.getMessage(), null));
    }

    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<Response<Void>> missing() {
        return error(HttpStatus.NOT_FOUND, "伙伴不存在");
    }

    @ExceptionHandler(DuplicateKeyException.class)
    public ResponseEntity<Response<Void>> duplicate() {
        return error(HttpStatus.CONFLICT, "伙伴编码、AS2身份组合或证书已存在，请检查重复配置");
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Response<Void>> json() {
        return error(HttpStatus.BAD_REQUEST, "请求格式无效，请检查字段类型和分隔符长度");
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Response<Void>> large() {
        return error(HttpStatus.PAYLOAD_TOO_LARGE, "上传文件超出大小限制");
    }
}
