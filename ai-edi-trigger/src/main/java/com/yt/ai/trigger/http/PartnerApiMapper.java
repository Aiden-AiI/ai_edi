package com.yt.ai.trigger.http;

import com.yt.ai.api.dto.*;
import com.yt.ai.domain.partner.model.entity.*;
import com.yt.ai.types.enums.EdiEnum;

/**
 * Explicit boundary mapping: entity additions do not implicitly become API fields.
 */
final class PartnerApiMapper {

    private PartnerApiMapper() {
    }

    static PartnerEntity entity(PartnerConfigurationRequest request) {
        if (request.getCompress() == null || request.getMdnSigned() == null || request.getConnectTimeoutMs() == null || request.getReadTimeoutMs() == null || request.getElementSeparator() == null || request.getSegmentTerminator() == null || request.getComponentSeparator() == null)
            throw new IllegalArgumentException("压缩、MDN签名、超时和分隔符必须明确提供");
        PartnerEntity entity = new PartnerEntity();
        entity.setPartnerCode(request.getPartnerCode());
        entity.setPartnerName(request.getPartnerName());
        entity.setAs2Id(request.getAs2Id());
        entity.setSelfAs2Id(request.getSelfAs2Id());
        entity.setAs2Url(request.getAs2Url());
        entity.setSignAlgorithm(request.getSignAlgorithm());
        entity.setEncryptAlgorithm(request.getEncryptAlgorithm());
        entity.setCompress(request.getCompress());
        entity.setMdnSigned(request.getMdnSigned());
        entity.setConnectTimeoutMs(request.getConnectTimeoutMs());
        entity.setReadTimeoutMs(request.getReadTimeoutMs());
        entity.setIsaQualifier(request.getIsaQualifier());
        entity.setIsaId(request.getIsaId());
        entity.setSelfIsaQualifier(request.getSelfIsaQualifier());
        entity.setSelfIsaId(request.getSelfIsaId());
        entity.setGsId(request.getGsId());
        entity.setSelfGsId(request.getSelfGsId());
        entity.setX12Version(request.getX12Version());
        entity.setGsVersion(request.getGsVersion());
        entity.setUsageIndicator(request.getUsageIndicator());
        entity.setElementSeparator(request.getElementSeparator());
        entity.setSegmentTerminator(request.getSegmentTerminator());
        entity.setComponentSeparator(request.getComponentSeparator());
        entity.setPlatformChannel(request.getPlatformChannel());
        try {
            entity.setStatus(EdiEnum.PartnerStatus.valueOf(request.getStatus()));
            entity.setMode(EdiEnum.PartnerMode.LIVE);
            entity.setMdnMode(EdiEnum.MdnMode.valueOf(request.getMdnMode()));
        } catch (Exception e) {
            throw new IllegalArgumentException("状态、模式或MDN取值无效");
        }
        return entity;
    }

    static PartnerView view(PartnerEntity value) {
        return new PartnerView(value.getId(), value.getPartnerCode(), value.getPartnerName(), name(value.getStatus()), name(value.getMode()), value.getAs2Id(), value.getSelfAs2Id(), value.getAs2Url(), value.getSignAlgorithm(), value.getEncryptAlgorithm(), value.isCompress(), name(value.getMdnMode()), value.isMdnSigned(), value.getConnectTimeoutMs(), value.getReadTimeoutMs(), value.getIsaQualifier(), value.getIsaId(), value.getSelfIsaQualifier(), value.getSelfIsaId(), value.getGsId(), value.getSelfGsId(), value.getX12Version(), value.getGsVersion(), value.getUsageIndicator(), value.getElementSeparator(), value.getSegmentTerminator(), value.getComponentSeparator(), value.getPlatformChannel(), value.isEnabled(), value.isShadow());
    }

    static CertificateView view(CertificateEntity value) {
        return new CertificateView(value.getId(), value.getPartnerCode(), name(value.getUsage()), name(value.getStatus()), value.getSubjectDn(), value.getIssuerDn(), value.getSerialNumber(), value.getFingerprintSha256(), value.getNotBefore(), value.getNotAfter(), value.getCertPem(), value.getKeystoreAlias());
    }

    static PartnerRuleDto view(PartnerRule value) {
        return new PartnerRuleDto(value.getDocType(), value.getRuleKey(), value.getRuleValue(), value.getRemark());
    }

    static PartnerRule rule(PartnerRuleDto request) {
        var rule = new PartnerRule();
        rule.setDocType(request.docType());
        rule.setRuleKey(request.ruleKey());
        rule.setRuleValue(request.ruleValue());
        rule.setRemark(request.remark());
        return rule;
    }

    private static String name(Enum<?> value) {
        return value == null ? null : value.name();
    }
}
