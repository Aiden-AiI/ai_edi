package com.yt.ai.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import jakarta.annotation.PostConstruct;

@Data
@Component
@ConfigurationProperties(prefix = "edi.order850")
public class OrderWorkerSettings {
    private Concurrency concurrency = new Concurrency();
    private long leaseMs = 120000;
    private boolean schemaInitEnabled = true;
    private boolean schemaGuardEnabled = true;
    @Data public static class Concurrency {
        private int global = 8;
        private int perPartner = 2;
        private int queueCapacity = 64;
    }
    @PostConstruct public void validate() {
        if (concurrency == null) throw new IllegalArgumentException("850并发配置不能为空");
        validate(concurrency.global, concurrency.perPartner, concurrency.queueCapacity, leaseMs);
    }
    public static void validate(int global, int perPartner, int capacity, long leaseMs) {
        if (global < 1 || global > 64 || perPartner < 1 || perPartner > global || capacity < 1 || capacity > 10000 || leaseMs < 90000)
            throw new IllegalArgumentException("850并发参数无效；基础租约至少为90000毫秒");
    }
}
