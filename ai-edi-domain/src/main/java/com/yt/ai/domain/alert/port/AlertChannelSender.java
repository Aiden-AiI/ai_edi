package com.yt.ai.domain.alert.port;

import com.yt.ai.domain.alert.model.AlertModels.AlertChannel;
import com.yt.ai.domain.alert.model.AlertModels.AlertMessage;

/** 告警通道发送 SPI：第一阶段实现钉钉，后续可扩展 SMTP / 企微 / Webhook。 */
public interface AlertChannelSender {

    String type();

    SendResult send(AlertChannel channel, String decryptedConfigJson, AlertMessage message);

    record SendResult(boolean success, String detail) {}
}
