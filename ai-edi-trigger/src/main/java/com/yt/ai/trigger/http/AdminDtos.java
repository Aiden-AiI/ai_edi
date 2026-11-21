package com.yt.ai.trigger.http;

import com.yt.ai.api.dto.InterchangeDTO;
import com.yt.ai.api.dto.MessageDTO;
import com.yt.ai.api.dto.MessageDetailDTO;
import com.yt.ai.api.dto.PartnerDTO;
import com.yt.ai.api.dto.ProcessLogDTO;
import com.yt.ai.cases.admin.AdminQueryService;
import com.yt.ai.domain.monitor.model.entity.InterchangeEntity;
import com.yt.ai.domain.monitor.model.entity.MessageEntity;
import com.yt.ai.domain.monitor.model.entity.ProcessLogEntity;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.types.enums.EdiEnum;
import com.yt.ai.types.enums.ResponseCode;
import com.yt.ai.types.exception.AppException;

import java.util.List;

final class AdminDtos {

    private AdminDtos() {
    }

    static PartnerDTO toPartner(PartnerEntity entity) {
        if (entity == null) {
            return null;
        }
        return PartnerDTO.builder()
                .id(entity.getId())
                .partnerCode(entity.getPartnerCode())
                .partnerName(entity.getPartnerName())
                .status(enumName(entity.getStatus()))
                .mode(enumName(entity.getMode()))
                .as2Id(entity.getAs2Id())
                .selfAs2Id(entity.getSelfAs2Id())
                .as2Url(entity.getAs2Url())
                .signAlgorithm(entity.getSignAlgorithm())
                .encryptAlgorithm(entity.getEncryptAlgorithm())
                .compress(entity.isCompress())
                .mdnMode(enumName(entity.getMdnMode()))
                .mdnSigned(entity.isMdnSigned())
                .connectTimeoutMs(entity.getConnectTimeoutMs())
                .readTimeoutMs(entity.getReadTimeoutMs())
                .isaQualifier(entity.getIsaQualifier())
                .isaId(entity.getIsaId())
                .selfIsaQualifier(entity.getSelfIsaQualifier())
                .selfIsaId(entity.getSelfIsaId())
                .gsId(entity.getGsId())
                .selfGsId(entity.getSelfGsId())
                .x12Version(entity.getX12Version())
                .gsVersion(entity.getGsVersion())
                .usageIndicator(entity.getUsageIndicator())
                .elementSeparator(charToString(entity.getElementSeparator()))
                .segmentTerminator(charToString(entity.getSegmentTerminator()))
                .componentSeparator(charToString(entity.getComponentSeparator()))
                .platformChannel(entity.getPlatformChannel())
                .build();
    }

    static PartnerEntity fromPartner(PartnerDTO dto) {
        if (dto == null || dto.getPartnerCode() == null || dto.getPartnerCode().isBlank()) {
            throw new AppException(ResponseCode.ILLEGAL_PARAMETER.getCode(), "partnerCode 不能为空");
        }
        return PartnerEntity.builder()
                .id(dto.getId())
                .partnerCode(dto.getPartnerCode())
                .partnerName(dto.getPartnerName())
                .status(parseEnum(EdiEnum.PartnerStatus.class, dto.getStatus(), EdiEnum.PartnerStatus.ENABLED))
                .mode(EdiEnum.PartnerMode.LIVE)
                .as2Id(dto.getAs2Id())
                .selfAs2Id(dto.getSelfAs2Id())
                .as2Url(dto.getAs2Url())
                .signAlgorithm(dto.getSignAlgorithm())
                .encryptAlgorithm(dto.getEncryptAlgorithm())
                .compress(Boolean.TRUE.equals(dto.getCompress()))
                .mdnMode(parseEnum(EdiEnum.MdnMode.class, dto.getMdnMode(), EdiEnum.MdnMode.NONE))
                .mdnSigned(Boolean.TRUE.equals(dto.getMdnSigned()))
                .connectTimeoutMs(dto.getConnectTimeoutMs() == null ? 0 : dto.getConnectTimeoutMs())
                .readTimeoutMs(dto.getReadTimeoutMs() == null ? 0 : dto.getReadTimeoutMs())
                .isaQualifier(dto.getIsaQualifier())
                .isaId(dto.getIsaId())
                .selfIsaQualifier(dto.getSelfIsaQualifier())
                .selfIsaId(dto.getSelfIsaId())
                .gsId(dto.getGsId())
                .selfGsId(dto.getSelfGsId())
                .x12Version(dto.getX12Version())
                .gsVersion(dto.getGsVersion())
                .usageIndicator(dto.getUsageIndicator())
                .elementSeparator(firstChar(dto.getElementSeparator()))
                .segmentTerminator(firstChar(dto.getSegmentTerminator()))
                .componentSeparator(firstChar(dto.getComponentSeparator()))
                .platformChannel(dto.getPlatformChannel())
                .build();
    }

    static MessageDTO toMessage(MessageEntity entity) {
        if (entity == null) {
            return null;
        }
        return MessageDTO.builder()
                .id(entity.getId())
                .messageNo(entity.getMessageNo())
                .partnerCode(entity.getPartnerCode())
                .direction(enumName(entity.getDirection()))
                .as2MessageId(entity.getAs2MessageId())
                .rawPath(entity.getRawPath())
                .payloadPath(entity.getPayloadPath())
                .payloadSize(entity.getPayloadSize())
                .payloadSha256(entity.getPayloadSha256())
                .status(enumName(entity.getStatus()))
                .mdnStatus(enumName(entity.getMdnStatus()))
                .errorCode(entity.getErrorCode())
                .errorMessage(entity.getErrorMessage())
                .shadow(entity.isShadow())
                .createTime(entity.getCreateTime())
                .updateTime(entity.getUpdateTime())
                .build();
    }

    static InterchangeDTO toInterchange(InterchangeEntity entity) {
        if (entity == null) {
            return null;
        }
        return InterchangeDTO.builder()
                .id(entity.getId())
                .messageId(entity.getMessageId())
                .partnerCode(entity.getPartnerCode())
                .direction(enumName(entity.getDirection()))
                .isaControl(entity.getIsaControl())
                .gsControl(entity.getGsControl())
                .stControl(entity.getStControl())
                .docType(entity.getDocType() == null ? null : entity.getDocType().getCode())
                .poNumber(entity.getPoNumber())
                .status(enumName(entity.getStatus()))
                .ackStatus(enumName(entity.getAckStatus()))
                .ackInterchangeId(entity.getAckInterchangeId())
                .errorDetail(entity.getErrorDetail())
                .createTime(entity.getCreateTime())
                .build();
    }

    static ProcessLogDTO toLog(ProcessLogEntity entity) {
        if (entity == null) {
            return null;
        }
        return ProcessLogDTO.builder()
                .id(entity.getId())
                .messageId(entity.getMessageId())
                .step(entity.getStep())
                .result(entity.getResult())
                .detail(entity.getDetail())
                .createTime(entity.getCreateTime())
                .build();
    }

    static MessageDetailDTO toDetail(AdminQueryService.MessageDetail detail) {
        List<InterchangeDTO> interchanges = detail.interchanges() == null
                ? List.of()
                : detail.interchanges().stream().map(AdminDtos::toInterchange).toList();
        List<ProcessLogDTO> logs = detail.logs() == null
                ? List.of()
                : detail.logs().stream().map(AdminDtos::toLog).toList();
        return MessageDetailDTO.builder()
                .message(toMessage(detail.message()))
                .interchanges(interchanges)
                .logs(logs)
                .build();
    }

    private static String enumName(Enum<?> value) {
        return value == null ? null : value.name();
    }

    private static String charToString(char value) {
        return value == 0 ? null : String.valueOf(value);
    }

    private static char firstChar(String value) {
        if (value == null || value.isEmpty()) {
            return 0;
        }
        return value.charAt(0);
    }

    private static <E extends Enum<E>> E parseEnum(Class<E> type, String value, E defaultValue) {
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            return Enum.valueOf(type, value.trim());
        } catch (IllegalArgumentException ex) {
            throw new AppException(ResponseCode.ILLEGAL_PARAMETER.getCode(),
                    "非法枚举值: " + value);
        }
    }
}
