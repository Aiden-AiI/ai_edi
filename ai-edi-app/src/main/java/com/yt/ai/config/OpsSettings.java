package com.yt.ai.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** 运维告警、证书巡检与安全重放参数。 */
@Data
@Component
@ConfigurationProperties(prefix = "edi.ops")
public class OpsSettings {

    /** 证书到期巡检 Cron（默认每天早上 08:00 执行）。 */
    private String certScanCron = "0 0 8 * * ?";

    /** 默认告警去重合并窗口（秒，默认 10 分钟 = 600 秒）。 */
    private int defaultDedupWindowSeconds = 600;

    /** 证书即将到期预警最大天数（30 天）。 */
    private int certWarnDays = 30;
}
