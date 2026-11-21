package com.yt.ai.trigger.http;

import com.yt.ai.api.response.Response;
import com.yt.ai.types.exception.AppException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {
    @ExceptionHandler(AppException.class)
    public Response<Void> handleAppException(AppException error) { return translate(error); }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public Response<Void> handleMissingParam(MissingServletRequestParameterException error) { return translate(error); }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Response<Void>> handleException(Exception error) {
        ManagementErrorResponses.log(log,"management-http",error);
        return ManagementErrorResponses.unexpected(error);
    }

    private Response<Void> translate(Exception error) {
        ManagementErrorResponses.log(log,"management-http",error);
        return ManagementErrorResponses.legacy(error);
    }
}
