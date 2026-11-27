package com.yt.ai.webhook;

import com.yt.ai.api.response.Response;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

@RestController
public class WebhookNodeController {
    private final WebhookNodeService service;
    public WebhookNodeController(WebhookNodeService service) { this.service=service; }
    @GetMapping("/api/admin/workflows/partners/{partner}/{workflow}/webhooks/{node}")
    public Response<WebhookNodeService.View> view(@PathVariable String partner,@PathVariable String workflow,@PathVariable String node) { return ok(service.view(partner,workflow,node)); }
    @PutMapping("/api/admin/workflows/partners/{partner}/{workflow}/webhooks/{node}")
    public Response<WebhookNodeService.View> save(@PathVariable String partner,@PathVariable String workflow,@PathVariable String node,@RequestBody WebhookNodeService.Input input) { return ok(service.save(partner,workflow,node,input)); }
    @PostMapping(value="/api/webhooks/partners/{partner}/workflows/{workflow}/nodes/{node}",consumes="application/json")
    public ResponseEntity<Response<WebhookNodeService.Receipt>> receive(@PathVariable String partner,@PathVariable String workflow,@PathVariable String node,HttpServletRequest request) throws IOException {
        service.authenticate(partner,workflow,node,request.getHeader("Authorization"),request.getRemoteAddr(),request.getHeader("X-Forwarded-For"));
        int maxBytes = "810".equals(workflow) ? 524288 : 262144;
        byte[] bytes=request.getInputStream().readNBytes(maxBytes + 1);
        if(bytes.length>maxBytes) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,"Webhook JSON最大" + (maxBytes / 1024) + "KiB");
        String idempotencyKey = request.getHeader("Idempotency-Key");
        String bodyStr = new String(bytes, StandardCharsets.UTF_8);
        var receipt = (idempotencyKey == null || idempotencyKey.isBlank())
                ? service.receive(partner, workflow, bodyStr)
                : service.receive(partner, workflow, idempotencyKey, bodyStr);
        return ResponseEntity.accepted().body(new Response<>("0000","通知已持久化；实际回传结果请查看订单记录",receipt));
    }
    private static <T> Response<T> ok(T data) { return new Response<>("0000","成功",data); }
    @ExceptionHandler(IllegalArgumentException.class) public ResponseEntity<Response<Void>> invalid(IllegalArgumentException e) { return ResponseEntity.badRequest().body(new Response<>("400",e.getMessage(),null)); }
    @ExceptionHandler(ResponseStatusException.class) public ResponseEntity<Response<Void>> status(ResponseStatusException e) { return ResponseEntity.status(e.getStatusCode()).body(new Response<>(String.valueOf(e.getStatusCode().value()),e.getReason(),null)); }
}
