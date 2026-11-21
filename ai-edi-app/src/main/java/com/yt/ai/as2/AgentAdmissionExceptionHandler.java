package com.yt.ai.as2;

import com.yt.ai.api.response.Response;
import com.yt.ai.domain.ai.model.AgentQueueFullException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes={EdiAgentController.class,AgentRuntimeController.class})
public class AgentAdmissionExceptionHandler {
    @ExceptionHandler(AgentQueueFullException.class)
    public ResponseEntity<Response<Void>> full(AgentQueueFullException failure) {
        return ResponseEntity.status(503).header("Retry-After","5")
                .body(new Response<>("AGENT_QUEUE_FULL","待执行任务已达上限，请稍后重试",null));
    }
}
