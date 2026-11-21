package com.yt.ai.as2;

import com.yt.ai.api.response.Response;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequestMapping("/api/admin/x12/partners/{code}")
public class X12Controller {

    private final X12Runtime runtime;

    public X12Controller(X12Runtime runtime) {
        this.runtime = runtime;
    }

    @GetMapping("/config")
    public Response<X12Runtime.Configuration> config(@PathVariable String code) {
        return new Response<>("0000", "success", runtime.configuration(code));
    }

    @PutMapping("/config")
    public Response<X12Runtime.Configuration> save(@PathVariable String code, @RequestBody X12Runtime.Configuration c) {
        return new Response<>("0000", "success", runtime.configure(code, c));
    }

    @GetMapping("/ack-records")
    public Response<List<X12Runtime.Record>> records(@PathVariable String code) {
        return new Response<>("0000", "success", runtime.records(code));
    }
}
