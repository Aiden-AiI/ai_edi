package com.yt.ai.trigger.job;

import com.yt.ai.cases.inbound.ShadowInboxService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(prefix = "edi.shadow", name = "enabled", havingValue = "true")
public class ShadowInboxJob {

    private final ShadowInboxService shadowInboxService;

    public ShadowInboxJob(ShadowInboxService shadowInboxService) {
        this.shadowInboxService = shadowInboxService;
    }

    @Scheduled(fixedDelayString = "${edi.shadow.scan-ms:5000}")
    public void scan() {
        shadowInboxService.scan();
    }
}
