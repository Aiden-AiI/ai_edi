package com.yt.ai.as2;

import com.yt.ai.api.response.Response;
import com.yt.ai.domain.ai.model.ConversationTaskState;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import java.util.*;

@RestController
@RequestMapping("/api/admin/ai")
public class EdiAgentController {

    private final EdiAgentService agent;
    private final AgentMessageStreamService streams;

    public EdiAgentController(EdiAgentService agent, AgentMessageStreamService streams) {
        this.agent = agent;
        this.streams = streams;
    }

    private <T> Response<T> ok(T data) {
        return new Response<>("0000", "成功", data);
    }

    public record NewConversation(String partner) {
    }

    public record Input(String text, boolean webSearch, String providerId, String model) {
    }

    public record Apply(boolean confirmed) {
    }

    public record Supplement(java.util.Map<String, Object> fields) {
    }

    @GetMapping("/conversations")
    public Response<List<EdiAgentService.Conversation>> list(@RequestParam(required = false) String partner) {
        return ok(agent.conversations(partner));
    }

    @PostMapping("/conversations")
    public Response<EdiAgentService.Conversation> create(@RequestBody NewConversation body) {
        return ok(agent.create(body.partner()));
    }

    @GetMapping("/conversations/{id}/messages")
    public Response<List<EdiAgentService.Message>> messages(@PathVariable String id) {
        return ok(agent.messages(id));
    }

    @GetMapping(value = "/conversations/{id}/messages/{messageId}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@PathVariable String id, @PathVariable String messageId, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-cache, no-transform");
        response.setHeader("X-Accel-Buffering", "no");
        return streams.stream(id, messageId);
    }

    @GetMapping("/conversations/{id}/task-state")
    public Response<ConversationTaskState> taskState(@PathVariable String id) { return ok(agent.taskState(id)); }

    @PostMapping("/conversations/{id}/messages")
    public Response<EdiAgentService.Message> send(@PathVariable String id, @RequestBody Input body) {
        return ok(agent.send(id, body.text(), body.webSearch(), body.providerId(), body.model()));
    }

    @GetMapping("/plans/{id}")
    public Response<EdiAgentService.Plan> plan(@PathVariable String id) {
        return ok(agent.plan(id));
    }

    @PostMapping("/plans/{id}/apply")
    public Response<EdiAgentService.Plan> apply(@PathVariable String id, @RequestBody Apply body) throws Exception {
        return ok(agent.apply(id, body.confirmed()));
    }

    @PostMapping("/plans/{id}/fields")
    public Response<EdiAgentService.Plan> supplement(@PathVariable String id, @RequestBody Supplement body) {
        return ok(agent.supplement(id, body.fields()));
    }
}
