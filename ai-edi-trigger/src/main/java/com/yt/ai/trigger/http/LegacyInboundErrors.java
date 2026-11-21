package com.yt.ai.trigger.http;

import com.yt.ai.api.response.Response;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;

/** Do not let the legacy catch-all advice turn security/admission rejections into HTTP 200. */
@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes = {As2ReceiveController.class, ShadowInboundController.class})
public class LegacyInboundErrors {
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Response<Void>> rejected(ResponseStatusException failure) {
        return ResponseEntity.status(failure.getStatusCode()).body(
                new Response<>(Integer.toString(failure.getStatusCode().value()), failure.getReason(), null));
    }
}
