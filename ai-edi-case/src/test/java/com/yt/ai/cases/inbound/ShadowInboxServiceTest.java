package com.yt.ai.cases.inbound;

import com.yt.ai.domain.partner.adapter.repository.IPartnerRepository;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.types.enums.EdiEnum;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ShadowInboxServiceTest {

    @Mock
    private IInboundMessageService inboundMessageService;
    @Mock
    private IPartnerRepository partnerRepository;

    @TempDir
    Path tempDir;

    @Test
    void scanMovesSuccessToProcessed() throws Exception {
        Path partnerDir = Files.createDirectories(tempDir.resolve("NWD"));
        Path drop = partnerDir.resolve("po.x12");
        Files.writeString(drop, "ISA*00~", StandardCharsets.US_ASCII);
        when(partnerRepository.findByCode("NWD")).thenReturn(Optional.of(enabled("NWD")));
        when(inboundMessageService.ingestX12(eq("NWD"), any(), isNull()))
                .thenReturn(new IInboundMessageService.InboundResult("M1", List.of("PO-1"), "A", List.of()));

        int n = new ShadowInboxService(inboundMessageService, partnerRepository, tempDir.toString()).scan();

        assertEquals(1, n);
        assertFalse(Files.exists(drop));
        assertTrue(Files.exists(partnerDir.resolve("processed").resolve("po.x12")));
    }

    @Test
    void scanMovesFailureToFailed() throws Exception {
        Path partnerDir = Files.createDirectories(tempDir.resolve("NWD"));
        Path drop = partnerDir.resolve("bad.edi");
        Files.writeString(drop, "not-x12", StandardCharsets.US_ASCII);
        when(partnerRepository.findByCode("NWD")).thenReturn(Optional.of(enabled("NWD")));
        doThrow(new RuntimeException("parse")).when(inboundMessageService).ingestX12(eq("NWD"), any(), isNull());

        int n = new ShadowInboxService(inboundMessageService, partnerRepository, tempDir.toString()).scan();

        assertEquals(0, n);
        verify(inboundMessageService).ingestX12(eq("NWD"), any(), isNull());
        assertTrue(Files.exists(partnerDir.resolve("failed").resolve("bad.edi")));
    }

    private static PartnerEntity enabled(String code) {
        return PartnerEntity.builder()
                .partnerCode(code)
                .status(EdiEnum.PartnerStatus.ENABLED)
                .mode(EdiEnum.PartnerMode.SHADOW)
                .build();
    }
}
