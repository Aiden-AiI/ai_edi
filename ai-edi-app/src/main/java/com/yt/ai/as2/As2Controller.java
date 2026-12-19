package com.yt.ai.as2;

import com.yt.ai.api.response.Response;
import com.yt.ai.config.As2Settings;
import com.yt.ai.domain.evidence.adapter.repository.IEventIndexRepository;
import com.yt.ai.domain.translation.service.X12TestMessageGenerator;
import com.yt.ai.domain.workflow.webhook.WebhookAccessPolicy;
import com.yt.ai.infrastructure.transport.as2.BoundedInputStream;
import com.yt.ai.infrastructure.transport.as2.StreamingAs2Channel;
import com.yt.ai.infrastructure.transport.as2.SynchronousAs2Channel;
import com.yt.ai.types.enums.PermissionCode;
import com.yt.ai.types.paging.ArchiveTier;
import com.yt.ai.types.security.RequirePermission;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.Semaphore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
public class As2Controller {

    private final As2Runtime runtime;

    private ObjectProvider<QuickTunnelService> tunnels;

    private Semaphore intake = new Semaphore(8);
    private Semaphore mdnIntake = new Semaphore(8);
    private List<String> trustedProxies = List.of();

    void trustedProxies(List<String> proxies) {
        this.trustedProxies = WebhookAccessPolicy.validateIps(proxies);
    }

    void intakeLimit(int limit) {
        if (limit < 1 || limit > 64)
            throw new IllegalArgumentException("AS2接收并发须为1至64");
        intake = new Semaphore(limit);
        mdnIntake = new Semaphore(limit);
    }

    @Autowired
    public As2Controller(As2Runtime runtime, As2Settings settings, ObjectProvider<QuickTunnelService> tunnels) {
        this(runtime);
        this.tunnels = tunnels;
        this.trustedProxies = settings.trustedProxyList();
        intakeLimit(settings.getReceiveConcurrency());
    }

    public As2Controller(As2Runtime runtime) {
        this.runtime = runtime;
    }

    private AiEvidenceRepository aiEvidence;

    @Autowired(required = false)
    void attachEvidence(AiEvidenceRepository aiEvidence) {
        this.aiEvidence = aiEvidence;
    }

    public record EventIndexStatusView(boolean available, boolean complete, String error, String querySource) {
    }

    private <T> Response<T> ok(T data) {
        return new Response<>("0000", "成功", data);
    }

    @GetMapping("/api/admin/as2/index/status")
    public Response<EventIndexStatusView> indexStatus() {
        AiEvidenceRepository evidence = this.aiEvidence;
        if (evidence == null) {
            return ok(new EventIndexStatusView(false, false, "事件索引未挂载", "DB_INDEX_ONLY"));
        }
        return ok(new EventIndexStatusView(true, evidence.eventIndexComplete(), Objects.toString(evidence.eventIndexError(), ""), "DB_INDEX_ONLY"));
    }

    @GetMapping("/api/admin/as2/self")
    public Response<As2Runtime.SelfView> self() throws Exception {
        return ok(runtime.self());
    }

    public record PublicAddressRequest(String publicBaseUrl) {
    }

    @PutMapping("/api/admin/as2/self/address")
    public Response<As2Runtime.SelfView> updateAddress(@RequestBody PublicAddressRequest request) throws Exception {
        return ok(runtime.updatePublicAddress(request.publicBaseUrl()));
    }

    @PostMapping("/api/admin/as2/self/tunnel")
    public Response<As2Runtime.SelfView> restartTunnel() throws Exception {
        QuickTunnelService tunnel = tunnels == null ? null : tunnels.getIfAvailable();
        if (tunnel == null)
            throw new IllegalStateException("本机 Cloudflare 隧道控制未开启");
        tunnel.restartAndApply();
        return ok(runtime.self());
    }

    @PostMapping(value = "/api/admin/as2/self", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Response<As2Runtime.SelfView> create(
            @RequestParam String as2Id,
            @RequestParam String publicBaseUrl,
            @RequestParam(required = false) MultipartFile file,
            @RequestParam(required = false) String importPassword,
            @RequestParam(required = false, defaultValue = "RSA") String algorithm,
            HttpServletRequest request) throws Exception {
        validateImportParams(file, importPassword, request);
        return ok(runtime.create(as2Id, publicBaseUrl, file == null ? null : file.getBytes(), importPassword, algorithm));
    }

    @GetMapping("/api/admin/as2/self/certificate")
    public ResponseEntity<byte[]> certificate() throws Exception {
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=ai-edi-as2-public.pem").contentType(MediaType.parseMediaType("application/x-pem-file")).body(runtime.publicCertificate());
    }

    @GetMapping("/api/admin/as2/self/certificates")
    @RequirePermission(PermissionCode.VIEW)
    public Response<As2Runtime.SelfCertificatesView> selfCertificates() throws Exception {
        return ok(runtime.selfCertificates());
    }

    @GetMapping("/api/admin/as2/self/certificate/next")
    @RequirePermission(PermissionCode.VIEW)
    public ResponseEntity<byte[]> nextCertificate() throws Exception {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=ai-edi-as2-next-public.pem")
                .contentType(MediaType.parseMediaType("application/x-pem-file"))
                .body(runtime.publicCertificate("next"));
    }

    @PostMapping("/api/admin/as2/self/certificate/stage")
    @RequirePermission(value = PermissionCode.SYSTEM_ADMIN, auditAction = "AS2_SELF_CERT_STAGE", resourceType = "AS2_SELF_CERT")
    public Response<As2Runtime.SelfCertificatesView> stageSelfCertificate(
            @RequestParam(required = false) MultipartFile file,
            @RequestParam(required = false) String importPassword,
            @RequestParam(required = false, defaultValue = "RSA") String algorithm,
            HttpServletRequest request) throws Exception {
        validateImportParams(file, importPassword, request);
        return ok(runtime.stageSelfCertificate(file == null ? null : file.getBytes(), importPassword, algorithm));
    }

    private static void validateImportParams(MultipartFile file, String importPassword, HttpServletRequest request) {
        String qs = request == null ? null : request.getQueryString();
        if (qs != null && qs.toLowerCase(Locale.ROOT).contains("importpassword=")) {
            throw new IllegalArgumentException("禁止通过 URL 查询参数传递 PKCS12 密码，请改用 multipart 表单字段");
        }
        if (importPassword != null && !importPassword.isBlank() && (file == null || file.isEmpty())) {
            throw new IllegalArgumentException("提供了 PKCS12 密码但未上传证书文件");
        }
        if (file != null && file.getSize() > 65536) {
            throw new IllegalArgumentException("PKCS12 文件不能超过64KB");
        }
    }

    @PostMapping("/api/admin/as2/self/certificate/activate")
    @RequirePermission(value = PermissionCode.SYSTEM_ADMIN, auditAction = "AS2_SELF_CERT_ACTIVATE", resourceType = "AS2_SELF_CERT")
    public Response<As2Runtime.SelfCertificatesView> activateSelfCertificate() throws Exception {
        return ok(runtime.activateStagedSelfCertificate());
    }

    @DeleteMapping("/api/admin/as2/self/certificate/previous")
    @RequirePermission(value = PermissionCode.SYSTEM_ADMIN, auditAction = "AS2_SELF_CERT_RETIRE_PREVIOUS", resourceType = "AS2_SELF_CERT")
    public Response<As2Runtime.SelfCertificatesView> retirePreviousSelfCertificate() throws Exception {
        return ok(runtime.retirePreviousSelfCertificate());
    }

    @GetMapping("/api/admin/as2/partners/{code}/policy")
    public Response<As2Runtime.Policy> policy(@PathVariable String code) throws Exception {
        return ok(runtime.policy(code));
    }

    @PutMapping("/api/admin/as2/partners/{code}/policy")
    public Response<As2Runtime.Policy> policy(@PathVariable String code, @RequestBody As2Runtime.Policy policy) throws Exception {
        return ok(runtime.savePolicy(code, policy));
    }

    @GetMapping("/api/admin/as2/partners/{code}/readiness")
    public Response<Map<String, Object>> readiness(@PathVariable String code) {
        return ok(runtime.readiness(code));
    }

    @PostMapping("/api/admin/as2/partners/{code}/test-message")
    public Response<X12TestMessageGenerator.Sample> testMessage(@PathVariable String code, @RequestParam(defaultValue = "OUTBOUND") String direction) {
        try {
            return ok(runtime.testMessage(code, X12TestMessageGenerator.Direction.valueOf(direction)));
        } catch (IllegalArgumentException e) {
            if (!Set.of("OUTBOUND", "INBOUND").contains(direction))
                throw new IllegalArgumentException("测试方向必须为 OUTBOUND 或 INBOUND");
            throw e;
        }
    }

    @GetMapping("/api/admin/as2/partners/{code}/events-cursor")
    public Response<As2Runtime.EventCursorPage> eventsCursor(@PathVariable String code,@RequestParam(required=false) String direction,@RequestParam(required=false) String docType,@RequestParam(required=false) String query,@RequestParam(required=false) String status,@RequestParam(required=false) String cursor,@RequestParam(required=false) Long since,@RequestParam(required=false) Long until,@RequestParam(defaultValue="20") int size,@RequestParam(defaultValue="ACTIVE") String tier) {
        return ok(runtime.eventsCursor(new IEventIndexRepository.CursorQuery(code,direction,docType,query,status,cursor,since,until,size,ArchiveTier.parse(tier))));
    }
    @GetMapping("/api/admin/as2/partners/{code}/events-page")
    public Response<As2Runtime.EventPage> eventsPage(@PathVariable String code, @RequestParam(required = false) String direction, @RequestParam(required = false) String docType, @RequestParam(required = false) String query, @RequestParam(required = false) String status, @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) throws Exception {
        return ok(runtime.eventsPage(code, direction, docType, query, status, page, size));
    }

    @GetMapping("/api/admin/as2/partners/{code}/events")
    public Response<List<As2Runtime.Event>> events(@PathVariable String code) throws Exception {
        return ok(runtime.events(code));
    }

    @PostMapping(value = "/api/admin/as2/partners/{code}/send-test", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Response<As2Runtime.Event> send(@PathVariable String code, @RequestParam MultipartFile file, @RequestParam boolean confirmed) throws Exception {
        if (file.getSize() > SynchronousAs2Channel.MAX_BYTES)
            throw new IllegalArgumentException("测试文件不能超过8MiB");
        return ok(runtime.send(code, file.getBytes(), confirmed));
    }

    @PostMapping("/api/as2/receive")
    public ResponseEntity<byte[]> receive(HttpServletRequest request) throws Exception {
        if (!intake.tryAcquire()) {
            runtime.recordReceiveFailure(requestHeaders(request), "RECEIVE_REJECTED", "接收入口并发已达上限；返回HTTP 503，可稍后重试", 0);
            return ResponseEntity.status(503).header("Retry-After", "2").build();
        }
        try {
            return receiveBounded(request);
        } finally {
            intake.release();
        }
    }

    private Map<String, List<String>> requestHeaders(HttpServletRequest request) {
        Map<String, List<String>> headers = new LinkedHashMap<>();
        Collections.list(request.getHeaderNames()).forEach(k -> headers.put(k, Collections.list(request.getHeaders(k))));
        return headers;
    }

    private String resolveClientIp(HttpServletRequest request) {
        return WebhookAccessPolicy.clientIp(
                request.getRemoteAddr(),
                request.getHeader("X-Forwarded-For"),
                trustedProxies);
    }

    private ResponseEntity<byte[]> receiveBounded(HttpServletRequest request) throws Exception {
        Map<String, List<String>> headers = requestHeaders(request);
        String clientIp;
        try {
            clientIp = resolveClientIp(request);
        } catch (IllegalArgumentException badProxyHeader) {
            runtime.recordReceiveFailure(headers, "RECEIVE_REJECTED", "代理转发头格式无效: " + badProxyHeader.getMessage(), 0);
            return ResponseEntity.status(400).build();
        }
        if (!runtime.isRemoteAddressAllowed(headers, clientIp)) {
            runtime.recordReceiveFailure(headers, "RECEIVE_FAILED", "来源IP不在伙伴白名单中或AS2身份未登记: " + clientIp, 0);
            return ResponseEntity.status(403).build();
        }
        long maxBytes = runtime.resolveMaxInboundBytes(headers);
        if (request.getContentLengthLong() > maxBytes) {
            runtime.recordReceiveFailure(headers, "RECEIVE_REJECTED", "报文超过接收上限（" + maxBytes + " bytes）；返回HTTP 413", (int) Math.min(Integer.MAX_VALUE, request.getContentLengthLong()));
            return ResponseEntity.status(413).build();
        }
        Path tempWire = Files.createTempFile("as2-rx-", ".wire");
        try {
            long copied;
            try (BoundedInputStream in = new BoundedInputStream(request.getInputStream(), maxBytes);
                    OutputStream out = Files.newOutputStream(tempWire)) {
                copied = in.transferTo(out);
            } catch (BoundedInputStream.PayloadTooLargeException overflow) {
                runtime.recordReceiveFailure(headers, "RECEIVE_REJECTED", "报文流超过接收上限（" + maxBytes + " bytes）；返回HTTP 413", (int) Math.min(Integer.MAX_VALUE, maxBytes));
                return ResponseEntity.status(413).build();
            } catch (IOException e) {
                runtime.recordReceiveFailure(headers, "RECEIVE_FAILED", "读取AS2请求体失败，传输可能中断", 0);
                throw e;
            }
            if (copied == 0) {
                runtime.recordReceiveFailure(headers, "RECEIVE_REJECTED", "AS2请求体为空；返回HTTP 400", 0);
                return ResponseEntity.status(400).build();
            }
            var reply = runtime.receiveStream(headers, tempWire, clientIp);
            return toResponseEntity(reply);
        } finally {
            Files.deleteIfExists(tempWire);
        }
    }

    @PostMapping("/api/as2/mdn")
    public ResponseEntity<byte[]> receiveAsyncMdn(HttpServletRequest request) throws Exception {
        if (!mdnIntake.tryAcquire()) {
            return ResponseEntity.status(503).header("Retry-After", "2").build();
        }
        try {
            Map<String, List<String>> headers = requestHeaders(request);
            String clientIp;
            try {
                clientIp = resolveClientIp(request);
            } catch (IllegalArgumentException badProxyHeader) {
                runtime.recordReceiveFailure(headers, "RECEIVE_REJECTED", "代理转发头格式无效: " + badProxyHeader.getMessage(), 0);
                return ResponseEntity.status(400).build();
            }
            if (!runtime.isRemoteAddressAllowed(headers, clientIp)) {
                return ResponseEntity.status(403).build();
            }
            if (request.getContentLengthLong() > StreamingAs2Channel.MAX_MDN_WIRE_BYTES) {
                runtime.recordReceiveFailure(headers, "RECEIVE_REJECTED", "异步MDN超过2MiB上限", StreamingAs2Channel.MAX_MDN_WIRE_BYTES);
                return ResponseEntity.status(413).build();
            }
            byte[] wire = request.getInputStream().readNBytes(StreamingAs2Channel.MAX_MDN_WIRE_BYTES + 1);
            if (wire.length == 0 || wire.length > StreamingAs2Channel.MAX_MDN_WIRE_BYTES) {
                runtime.recordReceiveFailure(headers, "RECEIVE_REJECTED", "异步MDN为空或超过2MiB上限", wire.length);
                return ResponseEntity.status(wire.length == 0 ? 400 : 413).build();
            }
            var reply = runtime.receiveAsyncMdn(headers, wire, clientIp);
            return toResponseEntity(reply);
        } finally {
            mdnIntake.release();
        }
    }

    private ResponseEntity<byte[]> toResponseEntity(SynchronousAs2Channel.HttpReply reply) {
        HttpHeaders response = new HttpHeaders();
        // Container owns framing and connection headers. Forward protocol/MIME headers only.
        reply.headers().forEach((k, v) -> {
            if (!Set.of("content-length", "transfer-encoding", "connection", "host").contains(k.toLowerCase(Locale.ROOT)))
                response.put(k, v);
        });
        return new ResponseEntity<>(reply.body(), response, HttpStatusCode.valueOf(reply.status()));
    }
}
