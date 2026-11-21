package com.yt.ai.workflow;
import com.yt.ai.api.response.Response;
import java.io.IOException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
@RestController
@RequestMapping("/api/admin/workflow-storage")
public final class WorkflowPayloadMigrationController {
    public record Request(String after,int limit,boolean confirmed) {}
    private final WorkflowPayloadMigration migration;
    public WorkflowPayloadMigrationController(WorkflowPayloadMigration migration){this.migration=migration;}
    @PostMapping("/migrate-payloads") public Response<WorkflowPayloadMigration.Result> migrate(@RequestBody Request request) throws IOException {
        if(!request.confirmed())throw new IllegalArgumentException("迁移前须确认已备份数据库和文件存储");
        return new Response<>("0000","成功",migration.batch(request.after(),request.limit()));
    }
    @ExceptionHandler(IllegalArgumentException.class) ResponseEntity<Response<Void>> invalid(IllegalArgumentException e){return ResponseEntity.badRequest().body(new Response<>("400",e.getMessage(),null));}
    @ExceptionHandler(IOException.class) ResponseEntity<Response<Void>> io(IOException e){return ResponseEntity.status(503).body(new Response<>("503","文件持久化失败；旧原文仍保留，请核对存储后继续迁移",null));}
}
