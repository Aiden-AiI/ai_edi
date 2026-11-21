package com.yt.ai.domain.order.service;

import com.yt.ai.domain.order.model.Order850Models;
import com.yt.ai.types.enums.OrderJobState;

/** Business prerequisites for manual review and saved-response rechecks, independent of persistence. */
public final class OrderReviewPolicy {
    private OrderReviewPolicy() {}
    public static void requireReviewable(String partner, Order850Models.Job job) {
        requirePartner(partner, job);
        if (!OrderJobState.reviewable(job.status())) throw new IllegalStateException("仅能核对不确定任务");
    }
    public static void requireResponseRecheck(String partner, Order850Models.Job job) {
        requirePartner(partner, job);
        if (OrderJobState.DISPATCHING.name().equals(job.status())) throw new IllegalStateException("订单仍在推送，不能重新判定");
    }
    private static void requirePartner(String partner, Order850Models.Job job) {
        if (job == null || !job.partnerCode().equals(partner)) throw new IllegalArgumentException("订单不存在");
    }
}
