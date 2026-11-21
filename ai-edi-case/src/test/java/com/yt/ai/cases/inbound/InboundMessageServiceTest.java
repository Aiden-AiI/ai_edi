package com.yt.ai.cases.inbound;

import com.yt.ai.domain.document.adapter.repository.IDocumentRepository;
import com.yt.ai.domain.document.model.entity.DocumentEntity;
import com.yt.ai.domain.mapping.service.DefaultPurchaseOrderMapping;
import com.yt.ai.domain.monitor.adapter.repository.IMessageRepository;
import com.yt.ai.domain.monitor.model.entity.InterchangeEntity;
import com.yt.ai.domain.monitor.model.entity.MessageEntity;
import com.yt.ai.domain.monitor.service.MessageNoGenerator;
import com.yt.ai.domain.partner.adapter.repository.IPartnerRepository;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.storage.adapter.port.IFileStoragePort;
import com.yt.ai.domain.task.adapter.repository.ITaskRepository;
import com.yt.ai.domain.task.model.entity.TaskEntity;
import com.yt.ai.domain.translation.model.valobj.X12Delimiters;
import com.yt.ai.domain.translation.model.valobj.X12FunctionalGroup;
import com.yt.ai.domain.translation.model.valobj.X12Interchange;
import com.yt.ai.domain.translation.model.valobj.X12Segment;
import com.yt.ai.domain.translation.model.valobj.X12Transaction;
import com.yt.ai.domain.translation.model.valobj.X12ValidationError;
import com.yt.ai.domain.translation.service.ITranslationService;
import com.yt.ai.types.enums.EdiEnum;
import com.yt.ai.types.enums.ResponseCode;
import com.yt.ai.types.exception.AppException;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class InboundMessageServiceTest {

    @Mock
    private IPartnerRepository partnerRepository;
    @Mock
    private IMessageRepository messageRepository;
    @Mock
    private ITaskRepository taskRepository;
    @Mock
    private IDocumentRepository documentRepository;
    @Mock
    private IFileStoragePort fileStorage;
    @Mock
    private ITranslationService translationService;

    private InboundMessageService service;

    @BeforeEach
    void setUp() throws Exception {
        when(messageRepository.findByMessageNo(anyString())).thenReturn(Optional.empty());
        AtomicLong ids = new AtomicLong(1);
        when(messageRepository.save(any(MessageEntity.class))).thenAnswer(inv -> {
            MessageEntity message = inv.getArgument(0);
            long id = ids.getAndIncrement();
            message.setId(id);
            return id;
        });
        when(messageRepository.saveInterchange(any(InterchangeEntity.class))).thenReturn(10L);
        when(documentRepository.save(any(DocumentEntity.class))).thenReturn(20L);
        when(taskRepository.enqueue(any(), anyString(), anyString()))
                .thenReturn(TaskEntity.builder().id(30L).build());
        when(fileStorage.createTempFile(anyString())).thenAnswer(inv ->
                Files.createTempFile(inv.getArgument(0), ".tmp"));
        when(fileStorage.commit(anyString(), anyString(), any(Path.class))).thenAnswer(inv -> {
            Path temp = inv.getArgument(2);
            Files.deleteIfExists(temp);
            return inv.getArgument(0) + "/" + inv.getArgument(1);
        });
        when(translationService.wrapOutbound(any(), eq(EdiEnum.DocType.FUNCTIONAL_ACK_997), anyList()))
                .thenReturn(sampleInterchange());

        service = new InboundMessageService(
                partnerRepository,
                messageRepository,
                taskRepository,
                documentRepository,
                fileStorage,
                translationService,
                new DefaultPurchaseOrderMapping(),
                new MessageNoGenerator(messageRepository));
    }

    @Test
    void ingestX12_parses850_andPersistsShadowPipeline() throws Exception {
        stubEnabledPartner();
        when(translationService.parse(any(InputStream.class)))
                .thenReturn(new ITranslationService.ParseResult(sampleInterchange(), List.of()));

        IInboundMessageService.InboundResult result = service.ingestX12(
                "NWD", tinyX12(), "as2-msg-1");

        assertTrue(result.messageNo().startsWith("M-"));
        assertEquals(List.of("PO-778120"), result.poNumbers());
        assertEquals("A", result.ackStatus());
        assertTrue(result.errors().isEmpty());

        ArgumentCaptor<MessageEntity> messageCaptor = ArgumentCaptor.forClass(MessageEntity.class);
        verify(messageRepository, times(2)).save(messageCaptor.capture());
        MessageEntity inbound = messageCaptor.getAllValues().get(0);
        MessageEntity outbound = messageCaptor.getAllValues().get(1);
        assertEquals(EdiEnum.Direction.INBOUND, inbound.getDirection());
        assertEquals(EdiEnum.MessageStatus.PARSED, inbound.getStatus());
        assertFalse(inbound.isShadow());
        assertEquals("as2-msg-1", inbound.getAs2MessageId());
        assertEquals(64, inbound.getPayloadSha256().length());
        assertTrue(inbound.getPayloadPath().startsWith("x12/in/"));
        assertEquals(EdiEnum.Direction.OUTBOUND, outbound.getDirection());
        assertFalse(outbound.isShadow());
        assertTrue(outbound.getPayloadPath().startsWith("x12/out/"));

        ArgumentCaptor<InterchangeEntity> icCaptor = ArgumentCaptor.forClass(InterchangeEntity.class);
        verify(messageRepository).saveInterchange(icCaptor.capture());
        assertEquals("PO-778120", icCaptor.getValue().getPoNumber());
        assertEquals(EdiEnum.DocType.PO_850, icCaptor.getValue().getDocType());

        ArgumentCaptor<DocumentEntity> docCaptor = ArgumentCaptor.forClass(DocumentEntity.class);
        verify(documentRepository).save(docCaptor.capture());
        assertEquals(EdiEnum.DocumentStatus.RECEIVED, docCaptor.getValue().getStatus());
        assertEquals("PO-778120", docCaptor.getValue().getPoNumber());
        assertFalse(docCaptor.getValue().getContentJson().isBlank());

        verify(taskRepository).enqueue(eq(EdiEnum.TaskType.PUSH_ORDER), eq("NWD+PO-778120+0001"), anyString());
        verify(fileStorage).commit(eq("x12/in"), anyString(), any(Path.class));
        verify(fileStorage).commit(eq("x12/out"), anyString(), any(Path.class));
        verify(translationService).parse(any(InputStream.class));
        verify(translationService).wrapOutbound(any(), eq(EdiEnum.DocType.FUNCTIONAL_ACK_997), anyList());
        verify(translationService).writeTo(any(), any());
        verify(messageRepository).appendLog(any(), eq("STORED"), eq("OK"), nullable(String.class));
        verify(messageRepository).appendLog(any(), eq("PARSED"), eq("OK"), nullable(String.class));
        verify(messageRepository).appendLog(any(), eq("MAPPED"), eq("OK"), nullable(String.class));
        verify(messageRepository).appendLog(any(), eq("ACK_BUILT"), eq("OK"), nullable(String.class));
    }

    @Test
    void ingestX12_duplicateAs2MessageId_isIdempotent() throws Exception {
        stubEnabledPartner();
        byte[] frozen = tinyX12().readAllBytes();
        when(messageRepository.findByAs2MessageId("NWD", EdiEnum.Direction.INBOUND, "dup-1"))
                .thenReturn(Optional.of(MessageEntity.builder()
                        .id(9L)
                        .messageNo("M-EXIST")
                        .partnerCode("NWD").direction(EdiEnum.Direction.INBOUND).as2MessageId("dup-1")
                        .payloadPath("x12/in/existing.x12").payloadSize((long) frozen.length)
                        .payloadSha256(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(frozen)))
                        .build()));
        when(fileStorage.open("x12/in/existing.x12")).thenAnswer(inv -> new ByteArrayInputStream(frozen));
        when(messageRepository.listInterchanges(9L)).thenReturn(List.of(
                InterchangeEntity.builder()
                        .poNumber("PO-778120")
                        .ackStatus(EdiEnum.AckStatus.A)
                        .build()));

        IInboundMessageService.InboundResult result = service.ingestX12("NWD", tinyX12(), "dup-1");

        assertEquals("M-EXIST", result.messageNo());
        assertEquals(List.of("PO-778120"), result.poNumbers());
        assertEquals("A", result.ackStatus());
        verify(translationService, never()).parse(any());
        verify(fileStorage, never()).commit(anyString(), anyString(), any());
    }

    @Test
    void ingestX12_validationErrors_skipMappingButBuild997() throws Exception {
        stubEnabledPartner();
        when(translationService.parse(any(InputStream.class)))
                .thenReturn(new ITranslationService.ParseResult(sampleInterchange(),
                        List.of(new X12ValidationError(4, "BEG", "BEG03", "N", "PO missing"))));

        IInboundMessageService.InboundResult result = service.ingestX12("NWD", tinyX12(), null);

        assertEquals("R", result.ackStatus());
        assertEquals(List.of("PO-778120"), result.poNumbers());
        assertEquals(List.of("PO missing"), result.errors());
        verify(documentRepository, never()).save(any());
        verify(taskRepository, never()).enqueue(any(), anyString(), anyString());
        verify(fileStorage).commit(eq("x12/out"), anyString(), any(Path.class));
        verify(messageRepository).appendLog(any(), eq("PARSED"), eq("REJECTED"), any());
        verify(messageRepository).appendLog(any(), eq("MAPPED"), eq("SKIPPED"), any());
    }

    @Test
    void ingestX12_disabledPartner_throws() {
        when(partnerRepository.findByCode("NWD")).thenReturn(Optional.of(PartnerEntity.builder()
                .partnerCode("NWD")
                .status(EdiEnum.PartnerStatus.DISABLED)
                .mode(EdiEnum.PartnerMode.SHADOW)
                .build()));

        AppException ex = assertThrows(AppException.class,
                () -> service.ingestX12("NWD", tinyX12(), null));
        assertEquals(ResponseCode.PARTNER_DISABLED.getCode(), ex.getCode());
    }

    @Test
    void ingestX12_unknownPartner_throws() {
        when(partnerRepository.findByCode("NOPE")).thenReturn(Optional.empty());

        AppException ex = assertThrows(AppException.class,
                () -> service.ingestX12("NOPE", tinyX12(), null));
        assertEquals(ResponseCode.PARTNER_NOT_FOUND.getCode(), ex.getCode());
    }

    private void stubEnabledPartner() {
        when(partnerRepository.findByCode("NWD")).thenReturn(Optional.of(PartnerEntity.builder()
                .partnerCode("NWD")
                .status(EdiEnum.PartnerStatus.ENABLED)
                .mode(EdiEnum.PartnerMode.SHADOW)
                .build()));
    }

    private static InputStream tinyX12() {
        String x12 = "ISA*00*          *00*          *ZZ*NORTHWINDDIST  *ZZ*YTSUPPLY       *260930*1557*U*00401*000004521*0*P*>~"
                + "GS*PO*NWDIST*YTSUPPLY*20260930*1557*4521*X*004010~"
                + "ST*850*0001~BEG*00*SA*PO-778120**20260930~SE*4*0001~GE*1*4521~IEA*1*000004521~";
        return new ByteArrayInputStream(x12.getBytes(StandardCharsets.US_ASCII));
    }

    private static X12Interchange sampleInterchange() {
        X12Transaction tx = new X12Transaction("850", "0001", List.of(
                X12Segment.of("BEG", "00", "SA", "PO-778120", "", "20260930"),
                X12Segment.of("PO1", "1", "240", "EA", "12.50", "", "VP", "YT-AX200")));
        X12FunctionalGroup group = new X12FunctionalGroup(
                "PO", "NWDIST", "YTSUPPLY", "20260930", "1557", "4521", "004010", List.of(tx));
        return new X12Interchange(
                X12Delimiters.DEFAULT,
                "ZZ", "NORTHWINDDIST", "ZZ", "YTSUPPLY",
                "260930", "1557", "00401", "000004521",
                false, "P", List.of(group));
    }
}
