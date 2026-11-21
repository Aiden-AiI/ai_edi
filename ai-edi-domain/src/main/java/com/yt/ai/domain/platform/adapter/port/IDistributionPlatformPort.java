package com.yt.ai.domain.platform.adapter.port;

import com.yt.ai.domain.document.model.entity.PurchaseOrder;

/**
 * 分销平台写接口。调用方负责决定是否推送，并检查返回结果是否确认送达。
 * 创建订单必须带幂等键，重复调用不得产生第二张订单。
 */
public interface IDistributionPlatformPort {

    CreateOrderResult createOrder(String partnerCode, String channel, String idempotencyKey, PurchaseOrder order);

    /**
     * skipped=true 表示未执行创建，不能标记订单已推送。
     * 成功创建要求 skipped=false 且 platformRef 为外部平台确认的非空单号。
     */
    record CreateOrderResult(String platformRef, boolean skipped) {
    }
}
