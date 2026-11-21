package com.yt.ai.as2;

import com.yt.ai.api.response.Response;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.ResponseEntity;
import java.util.NoSuchElementException;

@RestController
@RequestMapping("/api/admin/as2/partners/{code}/events/{id}/trace")
public class As2TraceController {
    private final As2TraceService service;
    public As2TraceController(As2TraceService service) { this.service=service; }
    @GetMapping public Response<As2TraceService.Trace> trace(@PathVariable String code,@PathVariable String id) throws Exception {
        return new Response<>("0000","成功",service.trace(code,id));
    }
    @GetMapping("/raw") public Response<As2TraceService.Raw> raw(@PathVariable String code,@PathVariable String id,@RequestParam String entry) throws Exception {
        return new Response<>("0000","成功",service.raw(code,id,entry));
    }
    @ExceptionHandler(IllegalArgumentException.class) public ResponseEntity<Response<Void>> invalid(IllegalArgumentException e) {return ResponseEntity.badRequest().body(new Response<>("400",e.getMessage(),null));}
    @ExceptionHandler(NoSuchElementException.class) public ResponseEntity<Response<Void>> missing(NoSuchElementException e) {return ResponseEntity.status(404).body(new Response<>("404",e.getMessage(),null));}
}
