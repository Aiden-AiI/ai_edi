package com.yt.ai.infrastructure.adapter.repository;

import com.yt.ai.domain.alert.adapter.repository.IAlertRepository;
import com.yt.ai.domain.alert.model.AlertModels.AlertChannel;
import com.yt.ai.domain.alert.model.AlertModels.AlertDelivery;
import com.yt.ai.domain.alert.model.AlertModels.AlertDeliveryPage;
import com.yt.ai.domain.alert.model.AlertModels.AlertRule;
import com.yt.ai.infrastructure.dao.AlertMapper;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;

@Repository
public class AlertRepository implements IAlertRepository {

    private final AlertMapper mapper;

    public AlertRepository(AlertMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public List<AlertChannel> listChannels(String orgId) {
        return mapper.listChannels(orgId);
    }

    @Override
    public Optional<AlertChannel> findChannel(String orgId, String id) {
        return mapper.findChannel(orgId, id);
    }

    @Override
    public AlertChannel upsertChannel(AlertChannel channel) {
        return mapper.upsertChannel(channel);
    }

    @Override
    public void deleteChannel(String orgId, String id) {
        mapper.deleteChannel(orgId, id);
    }

    @Override
    public List<AlertRule> listRules(String orgId) {
        return mapper.listRules(orgId);
    }

    @Override
    public Optional<AlertRule> findRule(String orgId, String id) {
        return mapper.findRule(orgId, id);
    }

    @Override
    public AlertRule upsertRule(AlertRule rule) {
        return mapper.upsertRule(rule);
    }

    @Override
    public void deleteRule(String orgId, String id) {
        mapper.deleteRule(orgId, id);
    }

    @Override
    public Optional<AlertDelivery> findLatestSent(String orgId, String ruleId, String dedupKey) {
        return mapper.findLatestSent(orgId, ruleId, dedupKey);
    }

    @Override
    public AlertDelivery insertDelivery(AlertDelivery delivery) {
        return mapper.insertDelivery(delivery);
    }

    @Override
    public void incrementSuppressed(long deliveryId) {
        mapper.incrementSuppressed(deliveryId);
    }

    @Override
    public AlertDeliveryPage pageDeliveries(String orgId, int page, int size) {
        return mapper.pageDeliveries(orgId, page, size);
    }
}
