package com.yt.ai.infrastructure.adapter.repository;

import com.yt.ai.domain.partner.adapter.repository.IPartnerRepository;
import com.yt.ai.domain.partner.model.entity.CertificateEntity;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.partner.model.entity.PartnerRule;
import com.yt.ai.infrastructure.dao.IEdiCertificateDao;
import com.yt.ai.infrastructure.dao.IEdiDocRuleDao;
import com.yt.ai.infrastructure.dao.IEdiPartnerDao;
import com.yt.ai.infrastructure.dao.PartnerMapper;
import com.yt.ai.infrastructure.dao.po.EdiCertificatePO;
import com.yt.ai.infrastructure.dao.po.EdiPartnerPO;
import com.yt.ai.types.enums.EdiEnum;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
public class PartnerRepository implements IPartnerRepository {

    private final PartnerMapper mapper;
    private final IEdiPartnerDao partnerDao;
    private final IEdiCertificateDao certificateDao;
    private final IEdiDocRuleDao docRuleDao;

    @Override
    public Optional<PartnerEntity> findByCode(String partnerCode) {
        return Optional.ofNullable(toEntity(partnerDao.selectByCode(partnerCode)));
    }

    @Override
    public Optional<PartnerEntity> findByAs2Pair(String as2From, String as2To) {
        return Optional.ofNullable(toEntity(partnerDao.selectByAs2Pair(as2From, as2To)));
    }

    @Override
    public Optional<PartnerEntity> findByIsaSender(String isaQualifier, String isaId) {
        return Optional.ofNullable(toEntity(partnerDao.selectByIsaSender(isaQualifier, isaId)));
    }

    @Override
    public List<PartnerEntity> listAll() {
        return partnerDao.selectAll().stream().map(this::toEntity).collect(Collectors.toList());
    }

    @Override
    public Long save(PartnerEntity partner) {
        EdiPartnerPO po = toPO(partner);
        EdiPartnerPO existing = partnerDao.selectByCode(partner.getPartnerCode());
        if (existing == null) {
            partnerDao.insert(po);
        } else {
            po.setId(existing.getId());
            partnerDao.updateById(po);
        }
        partner.setId(po.getId());
        return po.getId();
    }

    @Override
    public List<CertificateEntity> listUsablePartnerCertificates(String partnerCode) {
        return certificateDao.selectUsablePartnerCerts(partnerCode).stream()
                .map(this::toCertEntity)
                .collect(Collectors.toList());
    }

    @Override
    public Optional<CertificateEntity> findActiveSelfCertificate() {
        return Optional.ofNullable(toCertEntity(certificateDao.selectActiveSelf()));
    }

    @Override
    public Long saveCertificate(CertificateEntity certificate) {
        EdiCertificatePO po = toCertPO(certificate);
        certificateDao.insert(po);
        certificate.setId(po.getId());
        return po.getId();
    }

    @Override
    public Optional<String> findDocRule(String partnerCode, String docType, String ruleKey) {
        return Optional.ofNullable(docRuleDao.selectValue(partnerCode, docType, ruleKey));
    }

    // Preserve existing DAO methods for inbound processing; add configuration management.
    public Long create(PartnerEntity entity) { mapper.insert(entity); return entity.getId(); }
    public boolean update(PartnerEntity entity) { return mapper.update(entity) > 0; }
    public List<CertificateEntity> listCertificates(String code) { return mapper.certificates(code); }
    public List<PartnerRule> listRules(String code) { return mapper.rules(code); }
    @Transactional
    public void saveRule(String code, PartnerRule rule) {
        if (mapper.updateRule(code, rule.getDocType(), rule.getRuleKey(), rule.getRuleValue(), rule.getRemark()) == 0)
            mapper.insertRule(code, rule.getDocType(), rule.getRuleKey(), rule.getRuleValue(), rule.getRemark());
    }

    private EdiPartnerPO toPO(PartnerEntity e) {
        EdiPartnerPO po = new EdiPartnerPO();
        po.setId(e.getId());
        po.setPartnerCode(e.getPartnerCode());
        po.setPartnerName(e.getPartnerName());
        po.setStatus(e.getStatus() == null ? EdiEnum.PartnerStatus.ENABLED.getCode() : e.getStatus().getCode());
        po.setMode(enumName(e.getMode()));
        po.setAs2Id(e.getAs2Id());
        po.setSelfAs2Id(e.getSelfAs2Id());
        po.setAs2Url(e.getAs2Url());
        po.setSignAlgorithm(e.getSignAlgorithm());
        po.setEncryptAlgorithm(e.getEncryptAlgorithm());
        po.setCompress(e.isCompress() ? 1 : 0);
        po.setMdnMode(enumName(e.getMdnMode()));
        po.setMdnSigned(e.isMdnSigned() ? 1 : 0);
        po.setConnectTimeoutMs(e.getConnectTimeoutMs());
        po.setReadTimeoutMs(e.getReadTimeoutMs());
        po.setIsaQualifier(e.getIsaQualifier());
        po.setIsaId(e.getIsaId());
        po.setSelfIsaQualifier(e.getSelfIsaQualifier());
        po.setSelfIsaId(e.getSelfIsaId());
        po.setGsId(e.getGsId());
        po.setSelfGsId(e.getSelfGsId());
        po.setX12Version(e.getX12Version());
        po.setGsVersion(e.getGsVersion());
        po.setUsageIndicator(e.getUsageIndicator());
        po.setElementSeparator(charToStr(e.getElementSeparator()));
        po.setSegmentTerminator(charToStr(e.getSegmentTerminator()));
        po.setComponentSeparator(charToStr(e.getComponentSeparator()));
        po.setPlatformChannel(e.getPlatformChannel());
        return po;
    }

    private PartnerEntity toEntity(EdiPartnerPO po) {
        if (po == null) {
            return null;
        }
        return PartnerEntity.builder()
                .id(po.getId())
                .partnerCode(po.getPartnerCode())
                .partnerName(po.getPartnerName())
                .status(fromPartnerStatus(po.getStatus()))
                .mode(enumValue(EdiEnum.PartnerMode.class, po.getMode()))
                .as2Id(po.getAs2Id())
                .selfAs2Id(po.getSelfAs2Id())
                .as2Url(po.getAs2Url())
                .signAlgorithm(po.getSignAlgorithm())
                .encryptAlgorithm(po.getEncryptAlgorithm())
                .compress(isTrue(po.getCompress()))
                .mdnMode(enumValue(EdiEnum.MdnMode.class, po.getMdnMode()))
                .mdnSigned(isTrue(po.getMdnSigned()))
                .connectTimeoutMs(nvl(po.getConnectTimeoutMs()))
                .readTimeoutMs(nvl(po.getReadTimeoutMs()))
                .isaQualifier(po.getIsaQualifier())
                .isaId(po.getIsaId())
                .selfIsaQualifier(po.getSelfIsaQualifier())
                .selfIsaId(po.getSelfIsaId())
                .gsId(po.getGsId())
                .selfGsId(po.getSelfGsId())
                .x12Version(po.getX12Version())
                .gsVersion(po.getGsVersion())
                .usageIndicator(po.getUsageIndicator())
                .elementSeparator(strToChar(po.getElementSeparator(), '*'))
                .segmentTerminator(strToChar(po.getSegmentTerminator(), '~'))
                .componentSeparator(strToChar(po.getComponentSeparator(), '>'))
                .platformChannel(po.getPlatformChannel())
                .build();
    }

    private EdiCertificatePO toCertPO(CertificateEntity e) {
        EdiCertificatePO po = new EdiCertificatePO();
        po.setId(e.getId());
        po.setPartnerCode(e.getPartnerCode());
        po.setUsageType(enumName(e.getUsage()));
        po.setStatus(enumName(e.getStatus()));
        po.setSubjectDn(e.getSubjectDn());
        po.setIssuerDn(e.getIssuerDn());
        po.setSerialNumber(e.getSerialNumber());
        po.setFingerprintSha256(e.getFingerprintSha256());
        po.setNotBefore(e.getNotBefore());
        po.setNotAfter(e.getNotAfter());
        po.setCertPem(e.getCertPem());
        po.setKeystoreAlias(e.getKeystoreAlias());
        return po;
    }

    private CertificateEntity toCertEntity(EdiCertificatePO po) {
        if (po == null) {
            return null;
        }
        return CertificateEntity.builder()
                .id(po.getId())
                .partnerCode(po.getPartnerCode())
                .usage(enumValue(EdiEnum.CertUsage.class, po.getUsageType()))
                .status(enumValue(EdiEnum.CertStatus.class, po.getStatus()))
                .subjectDn(po.getSubjectDn())
                .issuerDn(po.getIssuerDn())
                .serialNumber(po.getSerialNumber())
                .fingerprintSha256(po.getFingerprintSha256())
                .notBefore(po.getNotBefore())
                .notAfter(po.getNotAfter())
                .certPem(po.getCertPem())
                .keystoreAlias(po.getKeystoreAlias())
                .build();
    }

    private static EdiEnum.PartnerStatus fromPartnerStatus(Integer code) {
        if (code == null) {
            return null;
        }
        for (EdiEnum.PartnerStatus s : EdiEnum.PartnerStatus.values()) {
            if (s.getCode() == code) {
                return s;
            }
        }
        throw new IllegalArgumentException("未知伙伴状态: " + code);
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

    private static boolean isTrue(Integer v) {
        return v != null && v == 1;
    }

    private static int nvl(Integer v) {
        return v == null ? 0 : v;
    }

    private static String charToStr(char c) {
        return c == 0 ? null : String.valueOf(c);
    }

    private static char strToChar(String s, char def) {
        return (s == null || s.isEmpty()) ? def : s.charAt(0);
    }
}
