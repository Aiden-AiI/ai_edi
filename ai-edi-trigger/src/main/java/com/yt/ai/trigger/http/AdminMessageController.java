package com.yt.ai.trigger.http;

import com.yt.ai.api.dto.MessageDTO;
import com.yt.ai.api.dto.MessageDetailDTO;
import com.yt.ai.api.response.Response;
import com.yt.ai.cases.admin.AdminQueryService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
public class AdminMessageController {

    private final AdminQueryService adminQueryService;

    public AdminMessageController(AdminQueryService adminQueryService) {
        this.adminQueryService = adminQueryService;
    }

    @GetMapping("/api/admin/messages")
    public Response<List<MessageDTO>> list(@RequestParam(value = "partnerCode", required = false) String partnerCode,
                                           @RequestParam(value = "limit", required = false, defaultValue = "50") Integer limit) {
        List<MessageDTO> messages = adminQueryService.listMessages(partnerCode, limit).stream()
                .map(AdminDtos::toMessage)
                .toList();
        return Responses.ok(messages);
    }

    @GetMapping("/api/admin/messages/{messageNo}")
    public Response<MessageDetailDTO> get(@PathVariable("messageNo") String messageNo) {
        return Responses.ok(AdminDtos.toDetail(adminQueryService.requireMessage(messageNo)));
    }
}
