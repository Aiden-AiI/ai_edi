package com.yt.ai.trigger.job;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Reports independent legacy scheduling decisions without inspecting or altering historical tasks. */
@Slf4j
@Component
public class LegacySchedulingStatus {
    private final boolean shadowEnabled;
    private final boolean consumerEnabled;

    public LegacySchedulingStatus(@Value("${edi.shadow.enabled:false}") boolean shadowEnabled,
                                  @Value("${edi.legacy-task-poller.enabled:false}") boolean consumerEnabled) {
        this.shadowEnabled = shadowEnabled;
        this.consumerEnabled = consumerEnabled;
    }

    @PostConstruct
    public void report() {
        log.info("Legacy inbound scheduling: shadow-scan={}, task-consumer={}", shadowEnabled, consumerEnabled);
        if (!consumerEnabled)
            log.info("Legacy edi_task consumption is paused; historical tasks remain unchanged and require explicit compatibility enablement");
    }
}
