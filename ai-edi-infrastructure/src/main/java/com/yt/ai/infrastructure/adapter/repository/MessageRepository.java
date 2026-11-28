package com.yt.ai.infrastructure.adapter.repository;

import com.yt.ai.domain.monitor.adapter.repository.IMessageRepository;
import com.yt.ai.domain.monitor.model.entity.InterchangeEntity;
import com.yt.ai.domain.monitor.model.entity.MessageEntity;
import com.yt.ai.domain.monitor.model.entity.ProcessLogEntity;
import com.yt.ai.infrastructure.dao.IEdiInterchangeDao;
import com.yt.ai.infrastructure.dao.IEdiMessageDao;
import com.yt.ai.infrastructure.dao.IEdiProcessLogDao;
import com.yt.ai.infrastructure.dao.po.EdiInterchangePO;
import com.yt.ai.infrastructure.dao.po.EdiMessagePO;
import com.yt.ai.infrastructure.dao.po.EdiProcessLogPO;
import com.yt.ai.types.enums.EdiEnum;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

@Repository
@RequiredArgsConstructor
public class MessageRepository implements IMessageRepository {

    private final IEdiMessageDao messageDao;
    private final IEdiInterchangeDao interchangeDao;
    private final IEdiProcessLogDao processLogDao;

    @Override
    public Long save(MessageEntity message) {
        EdiMessagePO po = toMessagePO(message);
        messageDao.insert(po);
        message.setId(po.getId());
        return po.getId();
    }

    @Override
    public void update(MessageEntity message) {
        messageDao.updateById(toMessagePO(message));
    }

    @Override
    public Optional<MessageEntity> findById(Long id) {
        return Optional.ofNullable(toMessageEntity(messageDao.selectById(id)));
    }

    @Override
    public Optional<MessageEntity> findByMessageNo(String messageNo) {
        return Optional.ofNullable(toMessageEntity(messageDao.selectByMessageNo(messageNo)));
    }

    @Override
    public Optional<MessageEntity> findByAs2MessageId(String partnerCode, EdiEnum.Direction direction, String as2MessageId) {
        return Optional.ofNullable(toMessageEntity(
                messageDao.selectByAs2MessageId(partnerCode, enumName(direction), as2MessageId)));
    }

    @Override
    public List<MessageEntity> list(String partnerCode, EdiEnum.DocType docType, EdiEnum.MessageStatus status, int limit) {
        String docTypeCode = docType == null ? null : docType.getCode();
        return messageDao.list(partnerCode, docTypeCode, enumName(status), limit).stream()
                .map(this::toMessageEntity)
                .collect(Collectors.toList());
    }

    @Override
    public List<MessageEntity> listScoped(String partnerCode, java.util.Set<String> allowedPartners, int limit) {
        if (allowedPartners != null && allowedPartners.isEmpty()) {
            return List.of();
        }
        return messageDao.listScoped(partnerCode, allowedPartners, limit).stream()
                .map(this::toMessageEntity)
                .collect(Collectors.toList());
    }

    @Override
    public Long saveInterchange(InterchangeEntity interchange) {
        EdiInterchangePO po = toInterchangePO(interchange);
        interchangeDao.insert(po);
        interchange.setId(po.getId());
        return po.getId();
    }

    @Override
    public List<InterchangeEntity> listInterchanges(Long messageId) {
        return interchangeDao.selectByMessageId(messageId).stream()
                .map(this::toInterchangeEntity)
                .collect(Collectors.toList());
    }

    @Override
    public Optional<InterchangeEntity> findInterchange(String partnerCode, EdiEnum.Direction direction,
                                                       String isaControl, String gsControl, String stControl) {
        return Optional.ofNullable(toInterchangeEntity(
                interchangeDao.selectByControls(partnerCode, enumName(direction), isaControl, gsControl, stControl)));
    }

    @Override
    public void appendLog(Long messageId, String step, String result, String detail) {
        EdiProcessLogPO po = new EdiProcessLogPO();
        po.setMessageId(messageId);
        po.setStep(step);
        po.setResult(result);
        po.setDetail(detail);
        processLogDao.insert(po);
    }

    @Override
    public List<ProcessLogEntity> listLogs(Long messageId) {
        return processLogDao.selectByMessageId(messageId).stream()
                .map(this::toLogEntity)
                .collect(Collectors.toList());
    }

    private EdiMessagePO toMessagePO(MessageEntity e) {
        EdiMessagePO po = new EdiMessagePO();
        po.setId(e.getId());
        po.setMessageNo(e.getMessageNo());
        po.setPartnerCode(e.getPartnerCode());
        po.setDirection(enumName(e.getDirection()));
        po.setAs2MessageId(e.getAs2MessageId());
        po.setRawPath(e.getRawPath());
        po.setPayloadPath(e.getPayloadPath());
        po.setPayloadSize(e.getPayloadSize());
        po.setPayloadSha256(e.getPayloadSha256());
        po.setStatus(enumName(e.getStatus()));
        po.setMdnStatus(enumName(e.getMdnStatus()));
        po.setMdnMic(e.getMdnMic());
        po.setErrorCode(e.getErrorCode());
        po.setErrorMessage(e.getErrorMessage());
        po.setShadow(e.isShadow() ? 1 : 0);
        return po;
    }

    private MessageEntity toMessageEntity(EdiMessagePO po) {
        if (po == null) {
            return null;
        }
        return MessageEntity.builder()
                .id(po.getId())
                .messageNo(po.getMessageNo())
                .partnerCode(po.getPartnerCode())
                .direction(enumValue(EdiEnum.Direction.class, po.getDirection()))
                .as2MessageId(po.getAs2MessageId())
                .rawPath(po.getRawPath())
                .payloadPath(po.getPayloadPath())
                .payloadSize(po.getPayloadSize() == null ? 0L : po.getPayloadSize())
                .payloadSha256(po.getPayloadSha256())
                .status(enumValue(EdiEnum.MessageStatus.class, po.getStatus()))
                .mdnStatus(enumValue(EdiEnum.MdnStatus.class, po.getMdnStatus()))
                .mdnMic(po.getMdnMic())
                .errorCode(po.getErrorCode())
                .errorMessage(po.getErrorMessage())
                .shadow(po.getShadow() != null && po.getShadow() == 1)
                .createTime(po.getCreateTime())
                .updateTime(po.getUpdateTime())
                .build();
    }

    private EdiInterchangePO toInterchangePO(InterchangeEntity e) {
        EdiInterchangePO po = new EdiInterchangePO();
        po.setId(e.getId());
        po.setMessageId(e.getMessageId());
        po.setPartnerCode(e.getPartnerCode());
        po.setDirection(enumName(e.getDirection()));
        po.setIsaControl(e.getIsaControl());
        po.setGsControl(e.getGsControl());
        po.setStControl(e.getStControl());
        po.setDocType(e.getDocType() == null ? null : e.getDocType().getCode());
        po.setPoNumber(e.getPoNumber());
        po.setStatus(enumName(e.getStatus()));
        po.setAckStatus(enumName(e.getAckStatus()));
        po.setAckInterchangeId(e.getAckInterchangeId());
        po.setErrorDetail(e.getErrorDetail());
        return po;
    }

    private InterchangeEntity toInterchangeEntity(EdiInterchangePO po) {
        if (po == null) {
            return null;
        }
        return InterchangeEntity.builder()
                .id(po.getId())
                .messageId(po.getMessageId())
                .partnerCode(po.getPartnerCode())
                .direction(enumValue(EdiEnum.Direction.class, po.getDirection()))
                .isaControl(po.getIsaControl())
                .gsControl(po.getGsControl())
                .stControl(po.getStControl())
                .docType(po.getDocType() == null ? null : EdiEnum.DocType.ofCode(po.getDocType()))
                .poNumber(po.getPoNumber())
                .status(enumValue(EdiEnum.MessageStatus.class, po.getStatus()))
                .ackStatus(enumValue(EdiEnum.AckStatus.class, po.getAckStatus()))
                .ackInterchangeId(po.getAckInterchangeId())
                .errorDetail(po.getErrorDetail())
                .createTime(po.getCreateTime())
                .updateTime(po.getUpdateTime())
                .build();
    }

    private ProcessLogEntity toLogEntity(EdiProcessLogPO po) {
        return ProcessLogEntity.builder()
                .id(po.getId())
                .messageId(po.getMessageId())
                .step(po.getStep())
                .result(po.getResult())
                .detail(po.getDetail())
                .createTime(po.getCreateTime())
                .build();
    }

    private static String enumName(Enum<?> e) {
        return e == null ? null : e.name();
    }

    private static <T extends Enum<T>> T enumValue(Class<T> type, String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        return Enum.valueOf(type, name);
    }
}
