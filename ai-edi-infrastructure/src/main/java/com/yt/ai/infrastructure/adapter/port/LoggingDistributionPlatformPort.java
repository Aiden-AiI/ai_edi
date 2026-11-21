package com.yt.ai.infrastructure.adapter.port;

import com.yt.ai.domain.document.model.entity.PurchaseOrder;
import com.yt.ai.domain.platform.adapter.port.IDistributionPlatformPort;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 未接入分销平台时的兜底实现，不执行外部调用，也不生成平台单号。
 * 返回 skipped=true 供调用方识别，不能作为送达成功证据。
 */
@Slf4j
@Component
public class LoggingDistributionPlatformPort implements IDistributionPlatformPort {

    @Override
    public CreateOrderResult createOrder(String partnerCode, String channel, String idempotencyKey, PurchaseOrder order) {
        log.warn("distribution platform unavailable partner={} channel={} reason=adapter_not_configured",
                partnerCode, channel);
        return new CreateOrderResult(null, true);
    }
}
