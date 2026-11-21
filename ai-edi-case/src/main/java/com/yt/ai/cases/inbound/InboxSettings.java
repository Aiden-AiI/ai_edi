package com.yt.ai.cases.inbound;

import jakarta.annotation.PostConstruct;
import java.nio.file.Path;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Data
@Component
@ConfigurationProperties(prefix = "edi.shadow")
public class InboxSettings {

    private String inbox = "./data/edi/inbox";

    @PostConstruct
    public void validate() {
        if (inbox == null || inbox.isBlank())
            throw new IllegalArgumentException("edi.shadow.inbox must not be blank");
        Path.of(inbox);
    }
}
