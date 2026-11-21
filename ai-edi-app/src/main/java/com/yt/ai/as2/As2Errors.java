package com.yt.ai.as2;

import com.yt.ai.api.response.Response;
import com.yt.ai.trigger.http.ManagementErrorResponses;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;

@Slf4j
@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes={As2Controller.class,Order850Controller.class})
public class As2Errors {
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Response<Void>> error(Exception error) {
        ManagementErrorResponses.log(log,"as2-management-http",error);
        return ManagementErrorResponses.as2(error);
    }
}
