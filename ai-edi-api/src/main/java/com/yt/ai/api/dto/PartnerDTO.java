package com.yt.ai.api.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PartnerDTO {

    private Long id;
    private String partnerCode;
    private String partnerName;
    /** {@code ENABLED} / {@code DISABLED} */
    private String status;
    /** {@code SHADOW} / {@code LIVE} */
    private String mode;

    private String as2Id;
    private String selfAs2Id;
    private String as2Url;
    private String signAlgorithm;
    private String encryptAlgorithm;
    private Boolean compress;
    private String mdnMode;
    private Boolean mdnSigned;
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
}
