package com.yt.ai.domain.alert.adapter.repository;

import com.yt.ai.domain.alert.model.AlertModels.AlertChannel;
import com.yt.ai.domain.alert.model.AlertModels.AlertDelivery;
import com.yt.ai.domain.alert.model.AlertModels.AlertDeliveryPage;
import com.yt.ai.domain.alert.model.AlertModels.AlertRule;
import java.util.List;
import java.util.Optional;

public interface IAlertRepository {

    List<AlertChannel> listChannels(String orgId);

    Optional<AlertChannel> findChannel(String orgId, String id);

    AlertChannel upsertChannel(AlertChannel channel);

    void deleteChannel(String orgId, String id);

    List<AlertRule> listRules(String orgId);

    Optional<AlertRule> findRule(String orgId, String id);

    AlertRule upsertRule(AlertRule rule);

    void deleteRule(String orgId, String id);

    Optional<AlertDelivery> findLatestSent(String orgId, String ruleId, String dedupKey);

    AlertDelivery insertDelivery(AlertDelivery delivery);

    void incrementSuppressed(long deliveryId);

    AlertDeliveryPage pageDeliveries(String orgId, int page, int size);
}
