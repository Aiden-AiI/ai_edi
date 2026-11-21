package com.yt.ai.trigger.http;

import com.yt.ai.cases.inbound.IInboundMessageService;
import com.yt.ai.domain.partner.adapter.repository.IPartnerRepository;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.storage.adapter.port.IFileStoragePort;
import com.yt.ai.types.enums.EdiEnum;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class As2ReceiveControllerTest {

    @Mock
    private IPartnerRepository partnerRepository;
    @Mock
    private IInboundMessageService inboundMessageService;
    @Mock
    private IFileStoragePort fileStorage;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() throws Exception {
        when(fileStorage.createTempFile(any())).thenAnswer(inv -> Files.createTempFile("as2-test", ".tmp"));
        mockMvc = MockMvcBuilders.standaloneSetup(
                new As2ReceiveController(partnerRepository, inboundMessageService, fileStorage,
                        new LegacyInboundAccess(true, LegacyInboundSecurityTest.TOKEN))).build();
    }

    @Test
    void unsignedX12ReturnsProcessedMdn() throws Exception {
        when(partnerRepository.findByAs2Pair("NWD_AS2", "YT_AS2")).thenReturn(Optional.of(partner()));
        when(inboundMessageService.ingestX12(eq("NWD"), any(), eq("<m1@nwd>")))
                .thenReturn(new IInboundMessageService.InboundResult("M1", List.of("PO-1"), "A", List.of()));

        mockMvc.perform(post("/as2/receive")
                        .with(r -> { r.setRemoteAddr("127.0.0.1"); return r; })
                        .header("Authorization", "Bearer " + LegacyInboundSecurityTest.TOKEN)
                        .header("AS2-From", "\"NWD_AS2\"")
                        .header("AS2-To", "YT_AS2")
                        .header("Message-ID", "<m1@nwd>")
                        .content("ISA*00*          *00*          *ZZ*NWD*ZZ*YT*260930*1557*U*00401*000000001*0*T*>~"))
                .andExpect(status().isOk())
                .andExpect(header().string("AS2-From", "YT_AS2"))
                .andExpect(header().string("AS2-To", "NWD_AS2"));

        verify(inboundMessageService).ingestX12(eq("NWD"), any(), eq("<m1@nwd>"));
    }

    @Test
    void mimeBodyIsRejectedWithoutIngest() throws Exception {
        when(partnerRepository.findByAs2Pair("NWD_AS2", "YT_AS2")).thenReturn(Optional.of(partner()));

        String body = mockMvc.perform(post("/as2")
                        .with(r -> { r.setRemoteAddr("127.0.0.1"); return r; })
                        .header("Authorization", "Bearer " + LegacyInboundSecurityTest.TOKEN)
                        .header("AS2-From", "NWD_AS2")
                        .header("AS2-To", "YT_AS2")
                        .content("MIME-Version: 1.0\r\nContent-Type: application/pkcs7-mime\r\n"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.US_ASCII);

        Assertions.assertTrue(body.contains("processed/error"));
        verify(inboundMessageService, never()).ingestX12(any(), any(), any());
    }

    private static PartnerEntity partner() {
        return PartnerEntity.builder()
                .partnerCode("NWD")
                .as2Id("NWD_AS2")
                .selfAs2Id("YT_AS2")
                .status(EdiEnum.PartnerStatus.ENABLED)
                .usageIndicator("T")
                .mode(EdiEnum.PartnerMode.SHADOW)
                .build();
    }
}
