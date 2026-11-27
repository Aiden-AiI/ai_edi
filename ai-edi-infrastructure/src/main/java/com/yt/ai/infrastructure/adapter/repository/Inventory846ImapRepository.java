package com.yt.ai.infrastructure.adapter.repository;

import com.yt.ai.domain.inventory846.adapter.repository.IInventory846ImapRepository;
import com.yt.ai.domain.inventory846.model.Inventory846ImapModels.ImapChannel;
import com.yt.ai.domain.inventory846.model.Inventory846ImapModels.ImapCursor;
import com.yt.ai.domain.inventory846.model.Inventory846ImapModels.ImapQuarantineRecord;
import com.yt.ai.domain.inventory846.model.Inventory846ImapModels.QuarantinePage;
import com.yt.ai.domain.inventory846.model.Inventory846ImapModels.QuarantineStatus;
import com.yt.ai.infrastructure.dao.Inventory846ImapMapper;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;

@Repository
public class Inventory846ImapRepository implements IInventory846ImapRepository {

    private final Inventory846ImapMapper mapper;

    public Inventory846ImapRepository(Inventory846ImapMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public List<ImapChannel> listChannels(String orgId) {
        return mapper.listChannels(orgId);
    }

    @Override
    public Optional<ImapChannel> findChannel(String orgId, String id) {
        return mapper.findChannel(orgId, id);
    }

    @Override
    public ImapChannel upsertChannel(ImapChannel channel) {
        return mapper.upsertChannel(channel);
    }

    @Override
    public void deleteChannel(String orgId, String id) {
        mapper.deleteChannel(orgId, id);
    }

    @Override
    public Optional<ImapCursor> findCursor(String channelId, String folder) {
        return mapper.findCursor(channelId, folder);
    }

    @Override
    public void upsertCursor(ImapCursor cursor) {
        mapper.upsertCursor(cursor);
    }

    @Override
    public ImapQuarantineRecord upsertQuarantine(ImapQuarantineRecord record) {
        return mapper.upsertQuarantine(record);
    }

    @Override
    public Optional<ImapQuarantineRecord> findQuarantine(String orgId, String id) {
        return mapper.findQuarantine(orgId, id);
    }

    @Override
    public QuarantinePage pageQuarantine(String orgId, QuarantineStatus status, int page, int size) {
        return mapper.pageQuarantine(orgId, status, page, size);
    }

    @Override
    public Optional<ImapQuarantineRecord> resolveQuarantine(
            String orgId,
            String id,
            QuarantineStatus status,
            String assignedPartner,
            String inventoryJobId,
            String stagedPath,
            String handledBy,
            String handledNote,
            long updatedAt) {
        return mapper.resolveQuarantine(
                orgId, id, status, assignedPartner, inventoryJobId, stagedPath, handledBy, handledNote, updatedAt);
    }
}
