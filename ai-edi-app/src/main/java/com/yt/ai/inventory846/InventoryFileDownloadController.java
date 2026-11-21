package com.yt.ai.inventory846;
import com.yt.ai.infrastructure.storage.Inventory846Files;
import java.io.IOException;
import java.util.NoSuchElementException;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
public class InventoryFileDownloadController {
    private final InventoryFileDownloads downloads;
    private final Inventory846Files files;

    public InventoryFileDownloadController(
            InventoryFileDownloads downloads, Inventory846Files files) {
        this.downloads = downloads;
        this.files = files;
    }

    @GetMapping("/api/inventory-files/download/{id}")
    public ResponseEntity<InputStreamResource> download(@PathVariable String id)
            throws IOException {
        var artifact = downloads.consume(id);
        return ResponseEntity.ok()
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment()
                                .filename(artifact.filename())
                                .build()
                                .toString())
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header("X-Content-Type-Options", "nosniff")
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .contentLength(artifact.bytes())
                .body(new InputStreamResource(files.open(artifact)));
    }

    @ExceptionHandler(NoSuchElementException.class)
    ResponseEntity<Void> missing() {
        return ResponseEntity.notFound().build();
    }
}
