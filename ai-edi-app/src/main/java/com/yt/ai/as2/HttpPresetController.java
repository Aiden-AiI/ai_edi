package com.yt.ai.as2;

import com.yt.ai.api.response.Response;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequestMapping("/api/admin/http-presets")
public class HttpPresetController {

    private final HttpPresetService presets;

    public HttpPresetController(HttpPresetService presets) {
        this.presets = presets;
    }

    @GetMapping
    public Response<List<HttpPresetService.Preset>> list() throws Exception {
        return new Response<>("0000", "成功", presets.list());
    }

    @PostMapping
    public Response<HttpPresetService.Preset> save(@RequestBody HttpPresetService.Preset request) throws Exception {
        return new Response<>("0000", "成功", presets.save(request));
    }
}
