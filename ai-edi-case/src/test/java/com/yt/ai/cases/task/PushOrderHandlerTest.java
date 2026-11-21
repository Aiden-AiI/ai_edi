package com.yt.ai.cases.task;

import com.yt.ai.domain.document.adapter.repository.IDocumentRepository;
import com.yt.ai.domain.document.model.entity.DocumentEntity;
import com.yt.ai.domain.document.model.entity.PurchaseOrder;
import com.yt.ai.domain.monitor.adapter.repository.IMessageRepository;
import com.yt.ai.domain.partner.adapter.repository.IPartnerRepository;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.platform.adapter.port.IDistributionPlatformPort;
import com.yt.ai.domain.task.model.entity.TaskEntity;
import com.yt.ai.types.enums.EdiEnum;
import com.yt.ai.types.enums.ResponseCode;
import com.yt.ai.types.exception.AppException;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PushOrderHandlerTest {

    @Mock
    private IPartnerRepository partnerRepository;
    @Mock
    private IDocumentRepository documentRepository;
    @Mock
    private IMessageRepository messageRepository;
    @Mock
    private IDistributionPlatformPort distributionPlatformPort;

    private PushOrderHandler handler;

    @BeforeEach
    void setUp() {
        handler = new PushOrderHandler(partnerRepository, documentRepository, messageRepository,
                distributionPlatformPort);
    }

    @Test
    void legacyShadowModeCallsPlatformAndMarksPushed() throws Exception {
        when(partnerRepository.findByCode("NWD")).thenReturn(Optional.of(shadowPartner()));
        when(documentRepository.find("NWD", "PO-1", EdiEnum.DocType.PO_850))
                .thenReturn(Optional.of(receivedDocument()));

        when(distributionPlatformPort.createOrder(eq("NWD"), eq("NWD_CH"), any(), any(PurchaseOrder.class))).thenReturn(new IDistributionPlatformPort.CreateOrderResult("SO-1", false));
        handler.handle(task("{\"partnerCode\":\"NWD\",\"poNumber\":\"PO-1\",\"messageId\":9}"));

        ArgumentCaptor<DocumentEntity> captor = ArgumentCaptor.forClass(DocumentEntity.class);
        verify(documentRepository).save(captor.capture());
        assertEquals(EdiEnum.DocumentStatus.PUSHED, captor.getValue().getStatus());
        assertEquals("SO-1", captor.getValue().getPlatformRef());
        verify(distributionPlatformPort).createOrder(any(), any(), any(), any());
        verify(messageRepository).appendLog(eq(9L), eq("PLATFORM_PUSHED"), eq("OK"), eq("SO-1"));
    }

    @Test
    void liveCallsPlatform() throws Exception {
        when(partnerRepository.findByCode("NWD")).thenReturn(Optional.of(PartnerEntity.builder()
                .partnerCode("NWD")
                .status(EdiEnum.PartnerStatus.ENABLED)
                .mode(EdiEnum.PartnerMode.LIVE)
                .platformChannel("NWD_CH")
                .build()));
        when(documentRepository.find("NWD", "PO-1", EdiEnum.DocType.PO_850))
                .thenReturn(Optional.of(receivedDocument()));
        when(distributionPlatformPort.createOrder(eq("NWD"), eq("NWD_CH"), any(), any(PurchaseOrder.class)))
                .thenReturn(new IDistributionPlatformPort.CreateOrderResult("SO-778120", false));

        handler.handle(task("{\"partnerCode\":\"NWD\",\"poNumber\":\"PO-1\",\"stControl\":\"0001\",\"messageId\":3}"));

        verify(distributionPlatformPort).createOrder(eq("NWD"), eq("NWD_CH"), eq("NWD+PO-1+0001"), any());
        ArgumentCaptor<DocumentEntity> captor = ArgumentCaptor.forClass(DocumentEntity.class);
        verify(documentRepository).save(captor.capture());
        assertEquals("SO-778120", captor.getValue().getPlatformRef());
        verify(messageRepository).appendLog(eq(3L), eq("PLATFORM_PUSHED"), eq("OK"), eq("SO-778120"));
    }

    @Test
    void alreadyPushedIsIdempotent() throws Exception {
        DocumentEntity pushed = receivedDocument();
        pushed.setStatus(EdiEnum.DocumentStatus.PUSHED);
        pushed.setPlatformRef("SHADOW-PO-1");
        when(partnerRepository.findByCode("NWD")).thenReturn(Optional.of(shadowPartner()));
        when(documentRepository.find("NWD", "PO-1", EdiEnum.DocType.PO_850)).thenReturn(Optional.of(pushed));

        handler.handle(task("{\"partnerCode\":\"NWD\",\"poNumber\":\"PO-1\"}"));

        verify(documentRepository, never()).save(any());
        verify(distributionPlatformPort, never()).createOrder(any(), any(), any(), any());
    }

    @Test
    void missingDocumentThrows() {
        when(partnerRepository.findByCode("NWD")).thenReturn(Optional.of(shadowPartner()));
        when(documentRepository.find("NWD", "PO-1", EdiEnum.DocType.PO_850)).thenReturn(Optional.empty());

        AppException ex = assertThrows(AppException.class,
                () -> handler.handle(task("{\"partnerCode\":\"NWD\",\"poNumber\":\"PO-1\"}")));
        assertEquals(ResponseCode.ILLEGAL_PARAMETER.getCode(), ex.getCode());
        assertTrue(ex.getInfo().contains("PO-1"));
    }


    @ParameterizedTest
    @MethodSource("unconfirmedPlatformResults")
    void unconfirmedPlatformResultCannotMarkDocumentPushed(
            IDistributionPlatformPort.CreateOrderResult result) {
        var document = receivedDocument();
        when(partnerRepository.findByCode("NWD")).thenReturn(Optional.of(shadowPartner()));
        when(documentRepository.find("NWD", "PO-1", EdiEnum.DocType.PO_850))
                .thenReturn(Optional.of(document));
        when(distributionPlatformPort.createOrder(eq("NWD"), eq("NWD_CH"), any(), any()))
                .thenReturn(result);

        var ex = assertThrows(AppException.class,
                () -> handler.handle(task("{\"partnerCode\":\"NWD\",\"poNumber\":\"PO-1\",\"messageId\":9}")));

        assertEquals(ResponseCode.PLATFORM_ERROR.getCode(), ex.getCode());
        assertEquals(EdiEnum.DocumentStatus.RECEIVED, document.getStatus());
        Assertions.assertNull(document.getPlatformRef());
        verify(documentRepository, never()).save(any());
        Mockito.verifyNoInteractions(messageRepository);
    }

    static Stream<Arguments> unconfirmedPlatformResults() {
        return Stream.of(
                Arguments.of(new IDistributionPlatformPort.CreateOrderResult("SO-STUB", true)),
                Arguments.of(new IDistributionPlatformPort.CreateOrderResult(null, true)),
                Arguments.of((Object) null),
                Arguments.of(new IDistributionPlatformPort.CreateOrderResult(null, false)),
                Arguments.of(new IDistributionPlatformPort.CreateOrderResult("", false)),
                Arguments.of(new IDistributionPlatformPort.CreateOrderResult("   ", false)));
    }

    @Test
    void platformExceptionPreservesReceivedDocument() {
        var document = receivedDocument();
        when(partnerRepository.findByCode("NWD")).thenReturn(Optional.of(shadowPartner()));
        when(documentRepository.find("NWD", "PO-1", EdiEnum.DocType.PO_850))
                .thenReturn(Optional.of(document));
        var failure = new IllegalStateException("platform unavailable");
        when(distributionPlatformPort.createOrder(any(), any(), any(), any())).thenThrow(failure);

        Assertions.assertSame(failure, assertThrows(IllegalStateException.class,
                () -> handler.handle(task("{\"partnerCode\":\"NWD\",\"poNumber\":\"PO-1\"}"))));
        assertEquals(EdiEnum.DocumentStatus.RECEIVED, document.getStatus());
        verify(documentRepository, never()).save(any());
        Mockito.verifyNoInteractions(messageRepository);
    }

    private static TaskEntity task(String payload) {
        return TaskEntity.builder()
                .id(1L)
                .taskType(EdiEnum.TaskType.PUSH_ORDER)
                .bizKey("NWD+PO-1+0001")
                .payload(payload)
                .status(EdiEnum.TaskStatus.RUNNING)
                .retryCount(0)
                .maxRetry(5)
                .build();
    }

    private static PartnerEntity shadowPartner() {
        return PartnerEntity.builder()
                .partnerCode("NWD")
                .status(EdiEnum.PartnerStatus.ENABLED)
                .mode(EdiEnum.PartnerMode.SHADOW)
                .platformChannel("NWD_CH")
                .build();
    }

    private static DocumentEntity receivedDocument() {
        return DocumentEntity.builder()
                .id(11L)
                .partnerCode("NWD")
                .poNumber("PO-1")
                .docType(EdiEnum.DocType.PO_850)
                .status(EdiEnum.DocumentStatus.RECEIVED)
                .contentJson("{\"poNumber\":\"PO-1\"}")
                .build();
    }
}
