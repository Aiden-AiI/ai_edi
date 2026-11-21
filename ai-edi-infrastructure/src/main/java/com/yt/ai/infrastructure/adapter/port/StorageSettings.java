package com.yt.ai.infrastructure.adapter.port;

import jakarta.annotation.PostConstruct;
import java.nio.file.Path;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Data
@Component
@ConfigurationProperties(prefix = "edi.storage")
public class StorageSettings {

    private String root = "./data/edi";

    @PostConstruct
    public void validate() {
        if (root == null || root.isBlank())
            throw new IllegalArgumentException("edi.storage.root must not be blank");
        Path.of(root);
    }
}
