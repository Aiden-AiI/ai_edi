package com.yt.ai.infrastructure.dao.po;

import lombok.Data;

import java.time.LocalDateTime;

/** edi_certificate */
@Data
public class EdiCertificatePO {

    private Long id;
    private String partnerCode;
    private String usageType;
    private String status;
    private String subjectDn;
    private String issuerDn;
    private String serialNumber;
    private String fingerprintSha256;
    private LocalDateTime notBefore;
    private LocalDateTime notAfter;
    private String certPem;
    private String keystoreAlias;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
