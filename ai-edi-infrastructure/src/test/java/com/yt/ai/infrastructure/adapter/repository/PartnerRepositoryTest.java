package com.yt.ai.infrastructure.adapter.repository;

import com.yt.ai.domain.partner.model.entity.CertificateEntity;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.infrastructure.InfraTestApplication;
import com.yt.ai.types.enums.EdiEnum;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(classes = InfraTestApplication.class)
@Import(PartnerRepository.class)
class PartnerRepositoryTest {

    @Autowired
    private PartnerRepository partnerRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void saveAndFindByCode() {
        PartnerEntity partner = samplePartner("PTR_NWD");
        Long id = partnerRepository.save(partner);
        assertTrue(id > 0);

        Optional<PartnerEntity> found = partnerRepository.findByCode("PTR_NWD");
        assertTrue(found.isPresent());
        assertEquals("Nordstrom", found.get().getPartnerName());
        assertEquals(EdiEnum.PartnerStatus.ENABLED, found.get().getStatus());
        assertEquals(EdiEnum.PartnerMode.SHADOW, found.get().getMode());
        assertEquals('*', found.get().getElementSeparator());
        assertTrue(found.get().isMdnSigned());
        assertFalse(found.get().isCompress());

        partner.setPartnerName("Nordstrom Updated");
        partnerRepository.save(partner);
        assertEquals("Nordstrom Updated", partnerRepository.findByCode("PTR_NWD").orElseThrow().getPartnerName());
        assertEquals(id, partnerRepository.findByCode("PTR_NWD").orElseThrow().getId());
    }

    @Test
    void findByAs2Pair() {
        partnerRepository.save(samplePartner("PTR_AS2"));
        Optional<PartnerEntity> found = partnerRepository.findByAs2Pair("PTR_AS2_AS2", "YT_AS2");
        assertTrue(found.isPresent());
        assertEquals("PTR_AS2", found.get().getPartnerCode());
        assertTrue(partnerRepository.findByAs2Pair("unknown", "YT_AS2").isEmpty());
    }

    @Test
    void saveCertificateAndListUsable() {
        partnerRepository.save(samplePartner("PTR_CERT"));
        LocalDateTime now = LocalDateTime.now();

        Long activeId = partnerRepository.saveCertificate(CertificateEntity.builder()
                .partnerCode("PTR_CERT")
                .usage(EdiEnum.CertUsage.PARTNER_PUBLIC)
                .status(EdiEnum.CertStatus.ACTIVE)
                .subjectDn("CN=nwd-active")
                .issuerDn("CN=ca")
                .serialNumber("1")
                .fingerprintSha256("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
                .notBefore(now.minusDays(1))
                .notAfter(now.plusYears(1))
                .certPem("-----BEGIN CERTIFICATE-----\nACTIVE\n-----END CERTIFICATE-----")
                .build());
        partnerRepository.saveCertificate(CertificateEntity.builder()
                .partnerCode("PTR_CERT")
                .usage(EdiEnum.CertUsage.PARTNER_PUBLIC)
                .status(EdiEnum.CertStatus.PARALLEL)
                .subjectDn("CN=nwd-parallel")
                .issuerDn("CN=ca")
                .serialNumber("2")
                .fingerprintSha256("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb")
                .notBefore(now.minusDays(1))
                .notAfter(now.plusYears(1))
                .certPem("-----BEGIN CERTIFICATE-----\nPARALLEL\n-----END CERTIFICATE-----")
                .build());
        partnerRepository.saveCertificate(CertificateEntity.builder()
                .partnerCode("PTR_CERT")
                .usage(EdiEnum.CertUsage.PARTNER_PUBLIC)
                .status(EdiEnum.CertStatus.RETIRED)
                .subjectDn("CN=nwd-retired")
                .issuerDn("CN=ca")
                .serialNumber("3")
                .fingerprintSha256("cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc")
                .notBefore(now.minusYears(2))
                .notAfter(now.minusDays(1))
                .certPem("-----BEGIN CERTIFICATE-----\nRETIRED\n-----END CERTIFICATE-----")
                .build());

        List<CertificateEntity> usable = partnerRepository.listUsablePartnerCertificates("PTR_CERT");
        assertEquals(2, usable.size());
        assertTrue(usable.stream().anyMatch(c -> c.getId().equals(activeId)));
        assertTrue(usable.stream().allMatch(c ->
                c.getStatus() == EdiEnum.CertStatus.ACTIVE || c.getStatus() == EdiEnum.CertStatus.PARALLEL));
        assertTrue(usable.stream().noneMatch(c -> c.getStatus() == EdiEnum.CertStatus.RETIRED));
    }

    @Test
    void findDocRule() {
        partnerRepository.save(samplePartner("PTR_RULE"));
        jdbcTemplate.update(
                "INSERT INTO edi_doc_rule (partner_code, doc_type, rule_key, rule_value) VALUES (?, ?, ?, ?)",
                "PTR_RULE", "850", "ACK_DEADLINE_HOURS", "48");

        Optional<String> value = partnerRepository.findDocRule("PTR_RULE", "850", "ACK_DEADLINE_HOURS");
        assertEquals(Optional.of("48"), value);
        assertTrue(partnerRepository.findDocRule("PTR_RULE", "850", "MISSING").isEmpty());
    }

    private static PartnerEntity samplePartner(String code) {
        return PartnerEntity.builder()
                .partnerCode(code)
                .partnerName("Nordstrom")
                .status(EdiEnum.PartnerStatus.ENABLED)
                .mode(EdiEnum.PartnerMode.SHADOW)
                .as2Id(code + "_AS2")
                .selfAs2Id("YT_AS2")
                .as2Url("https://partner.example/as2")
                .signAlgorithm("SHA-256")
                .encryptAlgorithm("AES256_CBC")
                .compress(false)
                .mdnMode(EdiEnum.MdnMode.SYNC)
                .mdnSigned(true)
                .connectTimeoutMs(30000)
                .readTimeoutMs(120000)
                .isaQualifier("ZZ")
                .isaId("NORDSTROM")
                .selfIsaQualifier("ZZ")
                .selfIsaId("YITONG")
                .gsId("NORDSTROM")
                .selfGsId("YITONG")
                .x12Version("00401")
                .gsVersion("004010")
                .usageIndicator("T")
                .elementSeparator('*')
                .segmentTerminator('~')
                .componentSeparator('>')
                .platformChannel("NWD")
                .build();
    }
}
