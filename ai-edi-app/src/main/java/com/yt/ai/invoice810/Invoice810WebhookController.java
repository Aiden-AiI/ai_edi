package com.yt.ai.invoice810;

import com.yt.ai.api.response.Response;
import com.yt.ai.webhook.WebhookNodeService;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * 内部 ERP 推送标准 810 发票 JSON Webhook 入口（先鉴权后读取有界请求体，幂等返回 202 Accepted）。
 */
@RestController
@RequestMapping("/api/webhooks/partners/{partnerCode}/invoice810")
public class Invoice810WebhookController {

    private final Invoice810Service service;
    private final WebhookNodeService webhook;

    public Invoice810WebhookController(Invoice810Service service) {
        this.service = service;
        this.webhook = null;
    }

    @Autowired
    public Invoice810WebhookController(Invoice810Service service, WebhookNodeService webhook) {
        this.service = service;
        this.webhook = webhook;
    }

    public record Receipt(
            String id,
            String invoiceNo,
            String poNumber,
            BigDecimal totalAmount,
            String currency,
            String status) {}

    @PostMapping(consumes = "application/json")
    public ResponseEntity<Response<Receipt>> receive(
            @PathVariable String partnerCode, HttpServletRequest request) throws IOException {
        if (webhook == null) {
            service.authenticate(partnerCode, request.getHeader("Authorization"));
        } else {
            webhook.authenticateAlias(
                    partnerCode,
                    "810",
                    request.getHeader("Authorization"),
                    request.getRemoteAddr(),
                    request.getHeader("X-Forwarded-For"));
        }
        byte[] bytes = request.getInputStream().readNBytes(512 * 1024 + 1);
        if (bytes.length > 512 * 1024) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Webhook 发票 JSON 最大 512KiB");
        }
        var job = service.receive(
                partnerCode,
                request.getHeader("Idempotency-Key"),
                new String(bytes, StandardCharsets.UTF_8));
        return ResponseEntity.accepted().body(new Response<>(
                "0000",
                "810发票已通过校验并持久化；不代表已投递或买方997确认",
                new Receipt(
                        job.id(),
                        job.invoiceNo(),
                        job.poNumber(),
                        job.totalAmount(),
                        job.currencyCode(),
                        job.status())));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Response<Void>> invalid(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(new Response<>("400", e.getMessage(), null));
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Response<Void>> status(ResponseStatusException e) {
        return ResponseEntity.status(e.getStatusCode())
                .body(new Response<>(String.valueOf(e.getStatusCode().value()), e.getReason(), null));
    }
}
