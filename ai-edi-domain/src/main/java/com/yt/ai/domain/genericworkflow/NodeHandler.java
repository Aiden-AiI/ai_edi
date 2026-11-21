package com.yt.ai.domain.genericworkflow;
import static com.yt.ai.domain.genericworkflow.WorkflowModel.*;

/** Implementations validate all configuration before any node may execute. */
public interface NodeHandler {
    String type();
    void validate(Node node);
    Result execute(Context context,Node node);
}
