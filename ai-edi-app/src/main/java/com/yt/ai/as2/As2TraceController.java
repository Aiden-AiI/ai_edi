package com.yt.ai.as2;

import com.yt.ai.api.response.Response;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.ResponseEntity;
import java.util.NoSuchElementException;

@RestController
public class As2TraceController {
    private final As2TraceService service;
    private As2Runtime runtime;
    private com.yt.ai.governance.RbacService rbac;

    public As2TraceController(As2TraceService service) {
        this.service = service;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void attachContext(As2Runtime runtime, com.yt.ai.governance.RbacService rbac) {
        this.runtime = runtime;
        this.rbac = rbac;
    }

    @GetMapping("/api/admin/as2/partners/{code}/events/{id}/trace")
    public Response<As2TraceService.Trace> trace(@PathVariable String code, @PathVariable String id) throws Exception {
        return new Response<>("0000", "成功", service.trace(code, id));
    }

    @GetMapping("/api/admin/as2/partners/{code}/events/{id}/trace/raw")
    public Response<As2TraceService.Raw> raw(@PathVariable String code, @PathVariable String id, @RequestParam String entry) throws Exception {
        return new Response<>("0000", "成功", service.raw(code, id, entry));
    }

    @GetMapping("/api/admin/as2/partners/{code}/events/{id}/readable")
    public Response<com.yt.ai.domain.translation.model.valobj.X12ReadableDocument> partnerReadable(
            @PathVariable String code,
            @PathVariable String id,
            @RequestParam(defaultValue = "2000") int maxSegments) throws Exception {
        return new Response<>("0000", "成功", service.readable(code, id, maxSegments));
    }

    @GetMapping("/api/admin/as2/events/{eventId}/readable")
    public Response<com.yt.ai.domain.translation.model.valobj.X12ReadableDocument> eventReadable(
            @PathVariable String eventId,
            @RequestParam(defaultValue = "2000") int maxSegments) throws Exception {
        if (runtime == null) {
            throw new IllegalStateException("AS2 运行时未挂载");
        }
        var ev = runtime.eventById(eventId);
        if (rbac != null) {
            var actor = com.yt.ai.domain.governance.service.AdminPrincipalContext.current()
                    .orElseGet(rbac::localDevPrincipal);
            if (!com.yt.ai.ops.ExceptionHubService.canAccessPartner(actor, ev.partnerCode())) {
                throw new com.yt.ai.ops.OpsForbiddenException("无权访问交易伙伴 " + ev.partnerCode() + " 的报文解析");
            }
        }
        return new Response<>("0000", "成功", service.readable(ev.partnerCode(), eventId, maxSegments));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Response<Void>> invalid(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(new Response<>("400", e.getMessage(), null));
    }

    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<Response<Void>> missing(NoSuchElementException e) {
        return ResponseEntity.status(404).body(new Response<>("404", e.getMessage(), null));
    }

    @ExceptionHandler(com.yt.ai.ops.OpsForbiddenException.class)
    public ResponseEntity<Response<Void>> forbidden(com.yt.ai.ops.OpsForbiddenException e) {
        return ResponseEntity.status(403).body(new Response<>("4030", e.getMessage(), null));
    }
}
