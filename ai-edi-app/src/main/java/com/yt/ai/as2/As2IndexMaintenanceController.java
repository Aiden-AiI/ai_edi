package com.yt.ai.as2;

import com.yt.ai.api.response.Response;
import org.springframework.web.bind.annotation.*;

/** Explicit recovery for offline restores or manual file edits; the normal path uses the journal. */
@RestController
@RequestMapping("/api/admin/as2/index")
public class As2IndexMaintenanceController {
    private final AiEvidenceRepository evidence;
    public As2IndexMaintenanceController(AiEvidenceRepository evidence){this.evidence=evidence;}
    public record RebuildRequest(boolean confirmed) {}
    @PostMapping("/rebuild") public Response<String> rebuild(@RequestBody RebuildRequest request) {
        if(!request.confirmed())throw new IllegalArgumentException("请确认已备份，并接受事件列表在回填完成前暂时不可用");
        evidence.requestIndexRebuild();
        return new Response<>("0000","成功","事件索引已安排分批回填");
    }
}
