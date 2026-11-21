package com.yt.ai.config;

import com.yt.ai.api.response.Response;
import java.io.IOException;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/admin/edi/settings")
public class EdiSettingsController {
    private final EdiSettingsService service;
    public EdiSettingsController(EdiSettingsService service) { this.service = service; }
    @GetMapping public Response<EdiSettingsService.View> get() throws IOException { return ok(service.view()); }
    @PutMapping public Response<EdiSettingsService.View> save(@RequestBody EdiSettingsService.Save request) throws IOException { return ok(service.save(request)); }
    @PostMapping("/storage-check") public Response<EdiSettingsService.Checks> check(@RequestBody EdiSettingsService.Values values) throws IOException { return ok(service.check(values)); }
    private static <T> Response<T> ok(T value) { return new Response<>("0000", "成功", value); }
    @ExceptionHandler(IllegalArgumentException.class) public ResponseEntity<Response<Void>> invalid(IllegalArgumentException e) { return ResponseEntity.badRequest().body(new Response<>("400", e.getMessage(), null)); }
    @ExceptionHandler(ResponseStatusException.class) public ResponseEntity<Response<Void>> conflict(ResponseStatusException e) { return ResponseEntity.status(e.getStatusCode()).body(new Response<>("409", e.getReason(), null)); }
    @ExceptionHandler(IOException.class) public ResponseEntity<Response<Void>> storage(IOException e) {
        LoggerFactory.getLogger(getClass()).warn("EDI settings storage operation failed", e);
        return ResponseEntity.status(503).body(new Response<>("503", "存储检查或配置读写失败，请检查目录权限、原子重命名、文件锁和刷盘支持；保存失败时请刷新核对结果", null));
    }
}
