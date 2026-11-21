package com.yt.ai.archive;
import com.yt.ai.api.response.Response;
import com.yt.ai.domain.archive.adapter.repository.IArchiveRepository;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/admin/edi/archive")
public class ArchiveController {
    private final ArchiveService service;
    public ArchiveController(ArchiveService service){this.service=service;}
    private <T> Response<T> ok(T data){return new Response<>("0000","成功",data);}
    @GetMapping public Response<IArchiveRepository.Status> status(){return ok(service.status());}
    @PutMapping public Response<IArchiveRepository.Policy> save(@RequestBody IArchiveRepository.Policy policy){return ok(service.save(policy));}
    public record RunRequest(boolean confirmed){}
    @PostMapping("/run") public Response<IArchiveRepository.Status> run(@RequestBody RunRequest request){if(!request.confirmed())throw new IllegalArgumentException("请确认执行一批归档；原文和业务任务会保留");return ok(service.request(true));}
    @GetMapping("/cleanup-preview") public Response<List<IArchiveRepository.Preview>> preview(@RequestParam(defaultValue="20") int limit){return ok(service.preview(limit));}
    @ExceptionHandler(IllegalArgumentException.class) ResponseEntity<Response<Void>> invalid(IllegalArgumentException e){return ResponseEntity.badRequest().body(new Response<>("400",e.getMessage(),null));}
    @ExceptionHandler(IArchiveRepository.PolicyConflict.class) ResponseEntity<Response<Void>> conflict(IArchiveRepository.PolicyConflict e){return ResponseEntity.status(409).body(new Response<>("409",e.getMessage(),null));}
    @ExceptionHandler(ResponseStatusException.class) ResponseEntity<Response<Void>> busy(ResponseStatusException e){return ResponseEntity.status(e.getStatusCode()).body(new Response<>("409",e.getReason(),null));}
}
