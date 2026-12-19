package com.yt.ai.as2;

import com.yt.ai.api.response.Response;
import com.yt.ai.domain.security.InputValidation;
import java.util.List;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin/ai")
public class AiWorkbenchController {

    private final AiActivityService activity;

    private final OpenObserveLogService logs;

    public AiWorkbenchController(AiActivityService activity, OpenObserveLogService logs) {
        this.activity = activity;
        this.logs = logs;
    }

    private <T> Response<T> ok(T value) {
        return new Response<>("0000", "成功", value);
    }

    @GetMapping("/activity")
    public Response<AiEvidenceRepository.Activity> activity(@RequestParam(required = false) String partner, @RequestParam long start, @RequestParam long end, @RequestParam(defaultValue = "") String type, @RequestParam(defaultValue = "") String order, @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        return ok(activity.activity(new AiEvidenceRepository.Scope(partner, start, end, type, order, page, size)));
    }

    @PostMapping("/analyses")
    public Response<AiActivityService.Analysis> analyze(@RequestBody AiEvidenceRepository.Scope scope) {
        return ok(activity.start(scope));
    }

    @GetMapping("/analyses")
    public Response<List<AiActivityService.Analysis>> analyses(@RequestParam(required = false) String partner) {
        return ok(activity.recent(partner));
    }

    @GetMapping("/analyses/{id}")
    public Response<AiActivityService.Analysis> analysis(@PathVariable String id) {
        return ok(activity.get(id));
    }

    @GetMapping("/connectors/openobserve")
    public Response<OpenObserveLogService.View> logs() {
        return ok(logs.view());
    }

    @PutMapping("/connectors/openobserve")
    public Response<OpenObserveLogService.View> logs(@RequestBody OpenObserveLogService.Config c) {
        return ok(logs.save(c));
    }

    public record LogQuery(String order, long start, long end) {
    }

    @PostMapping("/order-logs")
    public Response<OpenObserveLogService.Result> search(@RequestBody LogQuery q) throws Exception {
        if (q == null) {
            throw new IllegalArgumentException("查询参数不能为空");
        }
        String order = InputValidation.requireText(q.order(), "订单号", 128);
        activity.requireOrderLogAccess(order);
        return ok(logs.search(order, q.start(), q.end()));
    }
}
