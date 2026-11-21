package com.yt.ai.infrastructure.dao;

import com.yt.ai.domain.partner.model.entity.CertificateEntity;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.partner.model.entity.PartnerRule;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface PartnerMapper {

    String COLUMNS = "id, partner_code, partner_name, CASE status WHEN 1 THEN 'ENABLED' ELSE 'DISABLED' END AS status, mode, as2_id, self_as2_id, as2_url, sign_algorithm, encrypt_algorithm, compress, mdn_mode, mdn_signed, connect_timeout_ms, read_timeout_ms, isa_qualifier, isa_id, self_isa_qualifier, self_isa_id, gs_id, self_gs_id, x12_version, gs_version, usage_indicator, element_separator, segment_terminator, component_separator, platform_channel";

    @Select("SELECT " + COLUMNS + " FROM edi_partner ORDER BY id DESC")
    List<PartnerEntity> list();

    @Select("SELECT " + COLUMNS + " FROM edi_partner WHERE partner_code = #{code}")
    PartnerEntity find(String code);

    @Select("SELECT " + COLUMNS + " FROM edi_partner WHERE as2_id = #{from} AND self_as2_id = #{to}")
    PartnerEntity findAs2(@Param("from") String from, @Param("to") String to);

    @Select("SELECT " + COLUMNS + " FROM edi_partner WHERE isa_qualifier = #{qualifier} AND isa_id = #{sender} ORDER BY id LIMIT 1")
    PartnerEntity findIsa(@Param("qualifier") String qualifier, @Param("sender") String sender);

    @Insert("INSERT INTO edi_partner (partner_code, partner_name, status, mode, as2_id, self_as2_id, as2_url, sign_algorithm, encrypt_algorithm, compress, mdn_mode, mdn_signed, connect_timeout_ms, read_timeout_ms, isa_qualifier, isa_id, self_isa_qualifier, self_isa_id, gs_id, self_gs_id, x12_version, gs_version, usage_indicator, element_separator, segment_terminator, component_separator, platform_channel) VALUES (#{partnerCode}, #{partnerName}, #{status.code}, #{mode}, #{as2Id}, #{selfAs2Id}, #{as2Url}, #{signAlgorithm}, #{encryptAlgorithm}, #{compress}, #{mdnMode}, #{mdnSigned}, #{connectTimeoutMs}, #{readTimeoutMs}, #{isaQualifier}, #{isaId}, #{selfIsaQualifier}, #{selfIsaId}, #{gsId}, #{selfGsId}, #{x12Version}, #{gsVersion}, #{usageIndicator}, #{elementSeparator}, #{segmentTerminator}, #{componentSeparator}, #{platformChannel})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(PartnerEntity entity);

    @Update("UPDATE edi_partner SET partner_name = #{partnerName}, status = #{status.code}, mode = #{mode}, as2_id = #{as2Id}, self_as2_id = #{selfAs2Id}, as2_url = #{as2Url}, sign_algorithm = #{signAlgorithm}, encrypt_algorithm = #{encryptAlgorithm}, compress = #{compress}, mdn_mode = #{mdnMode}, mdn_signed = #{mdnSigned}, connect_timeout_ms = #{connectTimeoutMs}, read_timeout_ms = #{readTimeoutMs}, isa_qualifier = #{isaQualifier}, isa_id = #{isaId}, self_isa_qualifier = #{selfIsaQualifier}, self_isa_id = #{selfIsaId}, gs_id = #{gsId}, self_gs_id = #{selfGsId}, x12_version = #{x12Version}, gs_version = #{gsVersion}, usage_indicator = #{usageIndicator}, element_separator = #{elementSeparator}, segment_terminator = #{segmentTerminator}, component_separator = #{componentSeparator}, platform_channel = #{platformChannel}, update_time = CURRENT_TIMESTAMP WHERE partner_code = #{partnerCode}")
    int update(PartnerEntity entity);

    @Select("SELECT id, partner_code, usage_type AS `usage`, status, subject_dn, issuer_dn, serial_number, fingerprint_sha256, not_before, not_after, cert_pem, keystore_alias FROM edi_certificate WHERE partner_code = #{code} ORDER BY id DESC")
    List<CertificateEntity> certificates(String code);

    @Select("SELECT id, partner_code, usage_type AS `usage`, status, subject_dn, issuer_dn, serial_number, fingerprint_sha256, not_before, not_after, cert_pem, keystore_alias FROM edi_certificate WHERE usage_type = 'SELF_PRIVATE' AND status = 'ACTIVE' ORDER BY id DESC LIMIT 1")
    CertificateEntity selfCertificate();

    @Insert("INSERT INTO edi_certificate (partner_code, usage_type, status, subject_dn, issuer_dn, serial_number, fingerprint_sha256, not_before, not_after, cert_pem, keystore_alias) VALUES (#{partnerCode}, #{usage}, #{status}, #{subjectDn}, #{issuerDn}, #{serialNumber}, #{fingerprintSha256}, #{notBefore}, #{notAfter}, #{certPem}, #{keystoreAlias})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insertCertificate(CertificateEntity certificate);

    @Select("SELECT rule_value FROM edi_doc_rule WHERE partner_code = #{code} AND doc_type = #{type} AND rule_key = #{key}")
    String rule(@Param("code") String code, @Param("type") String type, @Param("key") String key);

    @Select("SELECT doc_type, rule_key, rule_value, remark FROM edi_doc_rule WHERE partner_code = #{code} ORDER BY doc_type, rule_key")
    List<PartnerRule> rules(String code);

    @Update("UPDATE edi_doc_rule SET rule_value = #{value}, remark = #{remark}, update_time = CURRENT_TIMESTAMP WHERE partner_code = #{code} AND doc_type = #{type} AND rule_key = #{key}")
    int updateRule(@Param("code") String code, @Param("type") String type, @Param("key") String key, @Param("value") String value, @Param("remark") String remark);

    @Insert("INSERT INTO edi_doc_rule (partner_code, doc_type, rule_key, rule_value, remark) VALUES (#{code}, #{type}, #{key}, #{value}, #{remark})")
    int insertRule(@Param("code") String code, @Param("type") String type, @Param("key") String key, @Param("value") String value, @Param("remark") String remark);
}
