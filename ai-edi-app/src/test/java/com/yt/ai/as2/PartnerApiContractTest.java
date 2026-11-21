package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.yt.ai.api.dto.PartnerConfigurationRequest;
import com.yt.ai.domain.partner.model.entity.*;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.trigger.http.PartnerConfigurationController;
import com.yt.ai.types.enums.EdiEnum;
import java.time.LocalDateTime;
import java.util.*;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PartnerApiContractTest {
    private final ObjectMapper json=new ObjectMapper().registerModule(new JavaTimeModule());
    @Test void responseFieldsNullsEnumsAndDerivedBooleansRemainExact() {
        var service=mock(PartnerConfigurationService.class);
        var p=PartnerEntity.builder().id(42L).partnerCode("TEST").status(EdiEnum.PartnerStatus.ENABLED)
                .mode(EdiEnum.PartnerMode.LIVE).mdnMode(EdiEnum.MdnMode.SYNC).compress(true)
                .mdnSigned(true).elementSeparator('*').segmentTerminator('~').componentSeparator('>').build();
        when(service.get("TEST")).thenReturn(p);when(service.list()).thenReturn(List.of(p));
        var controller=new PartnerConfigurationController(service);
        var actual=json.valueToTree(controller.get("TEST").getData());
        assertEquals(json.valueToTree(p),actual);
        assertTrue(actual.get("enabled").booleanValue());assertFalse(actual.get("shadow").booleanValue());
        assertTrue(actual.get("partnerName").isNull());assertEquals("SYNC",actual.get("mdnMode").asText());
        assertEquals(json.valueToTree(List.of(p)),json.valueToTree(controller.list().getData()));
        var certificate=CertificateEntity.builder().id(7L).partnerCode("TEST").notBefore(LocalDateTime.of(2026,1,2,3,4)).certPem("PUBLIC FIXTURE").build();
        when(service.certificates("TEST")).thenReturn(List.of(certificate));
        assertEquals(json.valueToTree(List.of(certificate)),json.valueToTree(controller.certificates("TEST").getData()));
        var rule=new PartnerRule();rule.setDocType("850");rule.setRuleKey("key");rule.setRuleValue("value");
        when(service.rules("TEST")).thenReturn(List.of(rule));
        assertEquals(json.valueToTree(List.of(rule)),json.valueToTree(controller.rules("TEST").getData()));
    }
    @Test void requestCopiesAllDeclaredFieldsAndAlwaysUsesLiveMode() {
        var service=mock(PartnerConfigurationService.class);var controller=new PartnerConfigurationController(service);
        when(service.create(any())).thenAnswer(i->i.getArgument(0));
        var p=PartnerEntity.builder().partnerCode("TEST").partnerName("Fixture").status(EdiEnum.PartnerStatus.ENABLED)
                .mode(EdiEnum.PartnerMode.LIVE).as2Id("PEER").selfAs2Id("SELF").as2Url("https://example.invalid/as2")
                .signAlgorithm("SHA-256").encryptAlgorithm("AES-256-CBC").compress(true).mdnSigned(true).mdnMode(EdiEnum.MdnMode.SYNC)
                .connectTimeoutMs(1000).readTimeoutMs(2000).isaQualifier("ZZ").isaId("PEERISA").selfIsaQualifier("12").selfIsaId("SELFISA")
                .gsId("PEERGS").selfGsId("SELFGS").x12Version("00401").gsVersion("004010").usageIndicator("T")
                .elementSeparator('*').segmentTerminator('~').componentSeparator('>').platformChannel("fixture").build();
        var tree=json.valueToTree(p);((ObjectNode)tree).remove(List.of("id","enabled","shadow"));
        var request=json.convertValue(tree,PartnerConfigurationRequest.class);request.setMode("obsolete-mode");
        assertEquals(json.valueToTree(p),json.valueToTree(controller.create(request).getData()));
        request.setCompress(null);assertThrows(IllegalArgumentException.class,()->controller.create(request));
    }
}
