package com.yt.ai.domain.alert.service;

import static org.junit.jupiter.api.Assertions.*;

import com.yt.ai.domain.alert.model.AlertModels.AlertCategory;
import com.yt.ai.domain.alert.model.AlertModels.AlertDelivery;
import com.yt.ai.domain.alert.model.AlertModels.AlertMessage;
import com.yt.ai.domain.alert.model.AlertModels.AlertRule;
import com.yt.ai.domain.alert.model.AlertModels.AlertSeverity;
import com.yt.ai.domain.alert.model.AlertModels.DeliveryStatus;
import org.junit.jupiter.api.Test;

class AlertDedupPolicyTest {

    @Test
    void matchesWildcardsSeverityAndChecksDedupWindow() {
        var rule = new AlertRule(
                "r1",
                "default",
                "异常告警",
                "*",
                "850",
                AlertCategory.EXCEPTION,
                AlertSeverity.WARN,
                "c1",
                600,
                true,
                1000L);
        var critical850 = new AlertMessage(
                AlertCategory.EXCEPTION,
                AlertSeverity.CRITICAL,
                "TARGET",
                "850",
                "HTTP_5XX_UPSTREAM",
                "订单推送失败",
                "detail",
                "",
                "#/exceptions");
        var info850 = new AlertMessage(
                AlertCategory.EXCEPTION,
                AlertSeverity.INFO,
                "TARGET",
                "850",
                "HTTP_5XX_UPSTREAM",
                "提示",
                "detail",
                "",
                "#/exceptions");
        var critical846 = new AlertMessage(
                AlertCategory.EXCEPTION,
                AlertSeverity.CRITICAL,
                "TARGET",
                "846",
                "INVENTORY846_SEND_FAILED",
                "846失败",
                "detail",
                "",
                "#/exceptions");

        assertTrue(AlertDedupPolicy.matches(rule, critical850));
        assertFalse(AlertDedupPolicy.matches(rule, info850));
        assertFalse(AlertDedupPolicy.matches(rule, critical846));

        String key = AlertDedupPolicy.dedupKey(rule.id(), critical850);
        assertEquals("r1:TARGET:HTTP_5XX_UPSTREAM", key);

        var lastSent = new AlertDelivery(
                1L,
                "default",
                "r1",
                "c1",
                key,
                AlertSeverity.CRITICAL,
                "订单推送失败",
                "detail",
                0,
                DeliveryStatus.SENT,
                "",
                100_000L);
        assertTrue(AlertDedupPolicy.shouldSuppress(lastSent, 600, 100_000L + 599_000L));
        assertFalse(AlertDedupPolicy.shouldSuppress(lastSent, 600, 100_000L + 600_000L));
    }

    @Test
    void classifiesCertificateExpiryBucketsAt30_7_1_AndExpiredBoundaries() {
        assertEquals("OK", AlertDedupPolicy.certBucket(31));
        assertEquals("30D", AlertDedupPolicy.certBucket(30));
        assertEquals("30D", AlertDedupPolicy.certBucket(8));
        assertEquals("7D", AlertDedupPolicy.certBucket(7));
        assertEquals("7D", AlertDedupPolicy.certBucket(2));
        assertEquals("1D", AlertDedupPolicy.certBucket(1));
        assertEquals("1D", AlertDedupPolicy.certBucket(0));
        assertEquals("EXPIRED", AlertDedupPolicy.certBucket(-1));
    }
}
