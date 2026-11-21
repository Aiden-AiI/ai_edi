package com.yt.ai.workflow;
import com.yt.ai.infrastructure.storage.WorkflowPayloadFiles;
import java.io.IOException;
import java.util.NoSuchElementException;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
@RestController
public final class WorkflowPayloadDownloadController {
    private final WorkflowPayloadDownloads downloads; private final WorkflowPayloadFiles files;
    public WorkflowPayloadDownloadController(WorkflowPayloadDownloads downloads,WorkflowPayloadFiles files){this.downloads=downloads;this.files=files;}
    @GetMapping("/api/workflow-files/download/{id}") public ResponseEntity<InputStreamResource> download(@PathVariable String id) throws IOException {
        var t=downloads.consume(id);files.verify(t.hash(),t.bytes());
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment().filename(t.filename()).build().toString())
            .header(HttpHeaders.CACHE_CONTROL,"no-store").header("X-Content-Type-Options","nosniff").header("X-Content-SHA256",t.hash())
            .contentType(MediaType.APPLICATION_OCTET_STREAM).contentLength(t.bytes()).body(new InputStreamResource(files.open(t.hash())));
    }
    @ExceptionHandler(NoSuchElementException.class) public ResponseEntity<Void> missing(){return ResponseEntity.notFound().build();}
}
