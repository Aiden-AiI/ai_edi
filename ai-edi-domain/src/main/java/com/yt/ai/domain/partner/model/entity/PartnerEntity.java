package com.yt.ai.domain.partner.model.entity;

import com.yt.ai.types.enums.EdiEnum;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 交易伙伴：AS2 通道参数 + X12 信封参数。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PartnerEntity {

    private Long id;
    private String partnerCode;
    private String partnerName;
    private EdiEnum.PartnerStatus status;
    private EdiEnum.PartnerMode mode;

    // AS2
    private String as2Id;
    private String selfAs2Id;
    private String as2Url;
    private String signAlgorithm;
    private String encryptAlgorithm;
    private boolean compress;
    private EdiEnum.MdnMode mdnMode;
    private boolean mdnSigned;
    private int connectTimeoutMs;
    private int readTimeoutMs;

    // X12 信封
    private String isaQualifier;
    private String isaId;
    private String selfIsaQualifier;
    private String selfIsaId;
    private String gsId;
    private String selfGsId;
    private String x12Version;
    private String gsVersion;
    private String usageIndicator;
    private char elementSeparator;
    private char segmentTerminator;
    private char componentSeparator;

    /** 分销平台渠道编码 */
    private String platformChannel;

    public boolean isEnabled() {
        return status == EdiEnum.PartnerStatus.ENABLED;
    }

    public boolean isShadow() {
        // Retained for legacy callers; partner mode no longer changes processing.
        return false;
    }
}
