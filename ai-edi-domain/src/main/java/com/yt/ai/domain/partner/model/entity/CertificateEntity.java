package com.yt.ai.domain.partner.model.entity;

import com.yt.ai.types.enums.EdiEnum;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/** 证书元数据。伙伴公钥存 PEM；本方私钥只存 keystore 别名，私钥本身不入库。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CertificateEntity {

    private Long id;
    /** 本方私钥为空 */
    private String partnerCode;
    private EdiEnum.CertUsage usage;
    private EdiEnum.CertStatus status;
    private String subjectDn;
    private String issuerDn;
    private String serialNumber;
    private String fingerprintSha256;
    private LocalDateTime notBefore;
    private LocalDateTime notAfter;
    private String certPem;
    private String keystoreAlias;
}
