package com.yt.ai.api.dto;
import lombok.Data;
@Data
public class PartnerConfigurationRequest {
    private String partnerCode;
    private String partnerName;
    private String status;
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
    private Character elementSeparator;
    private Character segmentTerminator;
    private Character componentSeparator;
    private String platformChannel;
}
