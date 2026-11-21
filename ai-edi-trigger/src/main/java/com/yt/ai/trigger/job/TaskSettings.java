package com.yt.ai.trigger.job;

import jakarta.annotation.PostConstruct;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Data
@Component
@ConfigurationProperties(prefix = "edi.task")
public class TaskSettings {

    private int batchSize = 10;

    private int leaseMinutes = 5;

    @PostConstruct
    public void validate() {
        if (batchSize < 1 || leaseMinutes < 1)
            throw new IllegalArgumentException("EDI task batch size and lease minutes must be positive");
    }
}
