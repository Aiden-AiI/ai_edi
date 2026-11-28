package com.yt.ai.cases.admin;

import com.yt.ai.domain.monitor.adapter.repository.IMessageRepository;
import com.yt.ai.domain.monitor.model.entity.InterchangeEntity;
import com.yt.ai.domain.monitor.model.entity.MessageEntity;
import com.yt.ai.domain.monitor.model.entity.ProcessLogEntity;
import com.yt.ai.domain.partner.adapter.repository.IPartnerRepository;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.types.enums.ResponseCode;
import com.yt.ai.types.exception.AppException;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class AdminQueryService {

    private static final int DEFAULT_LIMIT = 50;
    private static final int MAX_LIMIT = 200;

    private final IPartnerRepository partnerRepository;
    private final IMessageRepository messageRepository;

    public AdminQueryService(IPartnerRepository partnerRepository, IMessageRepository messageRepository) {
        this.partnerRepository = partnerRepository;
        this.messageRepository = messageRepository;
    }

    public List<PartnerEntity> listPartners() {
        return partnerRepository.listAll();
    }

    public PartnerEntity requirePartner(String code) {
        return partnerRepository.findByCode(code)
                .orElseThrow(() -> new AppException(ResponseCode.PARTNER_NOT_FOUND.getCode(),
                        ResponseCode.PARTNER_NOT_FOUND.getInfo()));
    }

    public Long savePartner(PartnerEntity partner) {
        return partnerRepository.save(partner);
    }

    public List<MessageEntity> listMessages(String partnerCode, Integer limit) {
        return listMessages(partnerCode, limit, null);
    }

    public List<MessageEntity> listMessages(String partnerCode, Integer limit, java.util.Set<String> allowedPartners) {
        int capped = limit == null ? DEFAULT_LIMIT : Math.min(Math.max(limit, 1), MAX_LIMIT);
        if (allowedPartners == null || allowedPartners.contains("*")) {
            return messageRepository.list(partnerCode, null, null, capped);
        }
        if (allowedPartners.isEmpty()) {
            return List.of();
        }
        return messageRepository.listScoped(partnerCode, allowedPartners, capped);
    }

    public MessageDetail requireMessage(String messageNo) {
        MessageEntity message = messageRepository.findByMessageNo(messageNo)
                .orElseThrow(() -> new AppException(ResponseCode.ILLEGAL_PARAMETER.getCode(), "报文不存在: " + messageNo));
        List<InterchangeEntity> interchanges = message.getId() == null
                ? List.of()
                : messageRepository.listInterchanges(message.getId());
        List<ProcessLogEntity> logs = message.getId() == null
                ? List.of()
                : messageRepository.listLogs(message.getId());
        return new MessageDetail(message, interchanges, logs);
    }

    public record MessageDetail(MessageEntity message,
                                List<InterchangeEntity> interchanges,
                                List<ProcessLogEntity> logs) {
    }
}
