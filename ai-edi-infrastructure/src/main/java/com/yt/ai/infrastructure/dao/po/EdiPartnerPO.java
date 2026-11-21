package com.yt.ai.infrastructure.dao.po;

import lombok.Data;

import java.time.LocalDateTime;

/** edi_partner */
@Data
public class EdiPartnerPO {

    private Long id;
    private String partnerCode;
    private String partnerName;
    /** 0 停用 1 启用 */
    private Integer status;
    private String mode;
    private String as2Id;
    private String selfAs2Id;
    private String as2Url;
    private String signAlgorithm;
    private String encryptAlgorithm;
    private Integer compress;
    private String mdnMode;
    private Integer mdnSigned;
    private Integer connectTimeoutMs;
    private Integer readTimeoutMs;
    private String isaQualifier;
    private String isaId;
    private String selfIsaQualifier;
    private String selfIsaId;
    private String gsId;
    private String selfGsId;
    private String x12Version;
    private String gsVersion;
    private String usageIndicator;
    private String elementSeparator;
    private String segmentTerminator;
    private String componentSeparator;
    private String platformChannel;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
