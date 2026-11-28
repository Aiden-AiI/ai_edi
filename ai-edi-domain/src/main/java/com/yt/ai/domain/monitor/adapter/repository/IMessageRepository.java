package com.yt.ai.domain.monitor.adapter.repository;

import com.yt.ai.domain.monitor.model.entity.InterchangeEntity;
import com.yt.ai.domain.monitor.model.entity.MessageEntity;
import com.yt.ai.domain.monitor.model.entity.ProcessLogEntity;
import com.yt.ai.types.enums.EdiEnum;

import java.util.List;
import java.util.Optional;

public interface IMessageRepository {

    Long save(MessageEntity message);

    void update(MessageEntity message);

    Optional<MessageEntity> findById(Long id);

    Optional<MessageEntity> findByMessageNo(String messageNo);

    Optional<MessageEntity> findByAs2MessageId(String partnerCode, EdiEnum.Direction direction, String as2MessageId);

    List<MessageEntity> list(String partnerCode, EdiEnum.DocType docType, EdiEnum.MessageStatus status, int limit);

    default List<MessageEntity> listScoped(String partnerCode, java.util.Set<String> allowedPartners, int limit) {
        return list(partnerCode, null, null, limit);
    }

    Long saveInterchange(InterchangeEntity interchange);

    List<InterchangeEntity> listInterchanges(Long messageId);

    Optional<InterchangeEntity> findInterchange(String partnerCode, EdiEnum.Direction direction,
                                                String isaControl, String gsControl, String stControl);

    void appendLog(Long messageId, String step, String result, String detail);

    List<ProcessLogEntity> listLogs(Long messageId);
}
