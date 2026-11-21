package com.yt.ai.order855;

import com.yt.ai.api.response.Response;
import com.yt.ai.webhook.WebhookNodeService;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** Authenticate before reading the bounded body; webhook has no management-token bypass. */
@RestController
@RequestMapping("/api/webhooks/partners/{code}/order855")
public class Order855WebhookController {
    private final Order855Service service;
    private final WebhookNodeService webhook;
    public Order855WebhookController(Order855Service service) { this.service = service; this.webhook=null; }
    @Autowired
    public Order855WebhookController(Order855Service service,WebhookNodeService webhook) { this.service=service;this.webhook=webhook; }
    public record Receipt(String id, String orderId, String purchaseOrder, String status) {}
    @PostMapping(consumes="application/json")
    public ResponseEntity<Response<Receipt>> receive(@PathVariable String code, HttpServletRequest request) throws IOException {
        if(webhook==null) service.authenticate(code,request.getHeader("Authorization"));
        else webhook.authenticateAlias(code,"855",request.getHeader("Authorization"),request.getRemoteAddr(),request.getHeader("X-Forwarded-For"));
        byte[] bytes = request.getInputStream().readNBytes(256 * 1024 + 1);
        if (bytes.length > 256 * 1024) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Webhook JSON最大256KiB");
        var job = service.receive(code, new String(bytes, StandardCharsets.UTF_8));
        return ResponseEntity.accepted().body(new Response<>("0000", "855通知已持久化；不代表已发送或买方接受", new Receipt(job.id(), job.orderId(), job.purchaseOrder(), job.status())));
    }
    @ExceptionHandler(IllegalArgumentException.class) public ResponseEntity<Response<Void>> invalid(IllegalArgumentException e) { return ResponseEntity.badRequest().body(new Response<>("400", e.getMessage(), null)); }
    @ExceptionHandler(ResponseStatusException.class) public ResponseEntity<Response<Void>> status(ResponseStatusException e) { return ResponseEntity.status(e.getStatusCode()).body(new Response<>(String.valueOf(e.getStatusCode().value()), e.getReason(), null)); }
}
