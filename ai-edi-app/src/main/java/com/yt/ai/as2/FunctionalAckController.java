package com.yt.ai.as2;

import com.yt.ai.api.response.Response;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/api/admin/x12/acks")
public class FunctionalAckController {
    private final FunctionalAckQueryService query;
    public FunctionalAckController(FunctionalAckQueryService query) { this.query=query; }
    @GetMapping public Response<Map<String,FunctionalAckQueryService.View>> events(@RequestParam List<String> events) {
        return new Response<>("0000","成功",query.events(events));
    }
    @ExceptionHandler(IllegalArgumentException.class) public ResponseEntity<Response<Void>> invalid(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(new Response<>("400",e.getMessage(),null));
    }
}
