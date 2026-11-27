package com.yt.ai.domain.inventory846.adapter.repository;

import com.yt.ai.domain.inventory846.model.Inventory846ImapModels.ImapChannel;
import com.yt.ai.domain.inventory846.model.Inventory846ImapModels.ImapCursor;
import com.yt.ai.domain.inventory846.model.Inventory846ImapModels.ImapQuarantineRecord;
import com.yt.ai.domain.inventory846.model.Inventory846ImapModels.QuarantinePage;
import com.yt.ai.domain.inventory846.model.Inventory846ImapModels.QuarantineStatus;
import java.util.List;
import java.util.Optional;

/** 846 IMAP 通道配置、消费游标与隔离区仓储端口。 */
public interface IInventory846ImapRepository {

    List<ImapChannel> listChannels(String orgId);

    Optional<ImapChannel> findChannel(String orgId, String id);

    ImapChannel upsertChannel(ImapChannel channel);

    void deleteChannel(String orgId, String id);

    Optional<ImapCursor> findCursor(String channelId, String folder);

    void upsertCursor(ImapCursor cursor);

    ImapQuarantineRecord upsertQuarantine(ImapQuarantineRecord record);

    Optional<ImapQuarantineRecord> findQuarantine(String orgId, String id);

    QuarantinePage pageQuarantine(String orgId, QuarantineStatus status, int page, int size);

    Optional<ImapQuarantineRecord> resolveQuarantine(
            String orgId,
            String id,
            QuarantineStatus status,
            String assignedPartner,
            String inventoryJobId,
            String stagedPath,
            String handledBy,
            String handledNote,
            long updatedAt);
}
