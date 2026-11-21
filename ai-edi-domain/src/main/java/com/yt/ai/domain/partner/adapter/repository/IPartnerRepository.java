package com.yt.ai.domain.partner.adapter.repository;

import com.yt.ai.domain.partner.model.entity.CertificateEntity;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.partner.model.entity.PartnerRule;
import java.util.List;
import java.util.Optional;

public interface IPartnerRepository {

    Optional<PartnerEntity> findByCode(String partnerCode);

    /** 接收报文时按 AS2-From / AS2-To 定位伙伴。 */
    Optional<PartnerEntity> findByAs2Pair(String as2From, String as2To);

    /** 按 ISA05/06（发送方限定符 + ID）定位伙伴。 */
    Optional<PartnerEntity> findByIsaSender(String isaQualifier, String isaId);

    List<PartnerEntity> listAll();

    /** 新增或按 partnerCode 更新，返回主键。 */
    Long save(PartnerEntity partner);

    /** 新建与修改分开，防止重复编码覆盖既有伙伴。 */
    Long create(PartnerEntity partner);
    boolean update(PartnerEntity partner);
    List<CertificateEntity> listCertificates(String partnerCode);
    List<PartnerRule> listRules(String partnerCode);
    void saveRule(String partnerCode, PartnerRule rule);

    /** 伙伴的 ACTIVE + PARALLEL 公钥证书，用于验签。 */
    List<CertificateEntity> listUsablePartnerCertificates(String partnerCode);

    Optional<CertificateEntity> findActiveSelfCertificate();

    Long saveCertificate(CertificateEntity certificate);

    /** 伙伴单据规则，如 ACK_DEADLINE_HOURS；未配置返回 empty。 */
    Optional<String> findDocRule(String partnerCode, String docType, String ruleKey);
}
