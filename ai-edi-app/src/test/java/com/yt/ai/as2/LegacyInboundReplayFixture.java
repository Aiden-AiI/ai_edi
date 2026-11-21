package com.yt.ai.as2;

import com.yt.ai.cases.inbound.*;
import com.yt.ai.domain.document.adapter.repository.IDocumentRepository;
import com.yt.ai.domain.mapping.service.DefaultPurchaseOrderMapping;
import com.yt.ai.domain.monitor.adapter.repository.IMessageRepository;
import com.yt.ai.domain.monitor.model.entity.*;
import com.yt.ai.domain.monitor.service.MessageNoGenerator;
import com.yt.ai.domain.partner.adapter.repository.IPartnerRepository;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.storage.adapter.port.IFileStoragePort;
import com.yt.ai.domain.task.adapter.repository.ITaskRepository;
import com.yt.ai.domain.translation.adapter.repository.IControlNumberRepository;
import com.yt.ai.domain.translation.service.*;
import com.yt.ai.infrastructure.adapter.port.LocalFileStoragePort;
import com.yt.ai.infrastructure.translation.StaediTranslationService;
import com.yt.ai.trigger.http.*;
import com.yt.ai.types.enums.EdiEnum;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.springframework.dao.DuplicateKeyException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Java contract fixture; MySQL subclass replaces only repositories and transaction proxy. */
abstract class LegacyInboundReplayFixture {
    @TempDir Path directory;
    IMessageRepository messages;
    IDocumentRepository documents;
    ITaskRepository tasks;
    IPartnerRepository partners;
    IFileStoragePort files;
    MessageNoGenerator generator;
    InboundPersistence persistence;
    InboundMessageService service;
    PartnerEntity partner;
    byte[] payload;
    final AtomicLong sequence = new AtomicLong();
    final AtomicInteger collisions = new AtomicInteger();
    final List<String> preparedFiles = new CopyOnWriteArrayList<>();
    final List<InterchangeEntity> interchanges = new CopyOnWriteArrayList<>();
    final AtomicReference<MessageEntity> committed = new AtomicReference<>();

    @BeforeEach void fixture() throws Exception {
        partner = new Order850RuntimeTest().partner();
        partner.setAs2Id("PEER_AS2"); partner.setSelfAs2Id("SELF_AS2");
        payload = X12TestMessageGenerator.generate(partner, X12TestMessageGenerator.Direction.INBOUND)
                .content().getBytes(StandardCharsets.UTF_8);
        initializePersistence();
        partners = mock(IPartnerRepository.class);
        when(partners.findByCode("TEST")).thenReturn(Optional.of(partner));
        when(partners.findByAs2Pair("PEER_AS2", "SELF_AS2")).thenReturn(Optional.of(partner));
        generator = mock(MessageNoGenerator.class);
        when(generator.newMessage(anyString(), any(), anyBoolean())).thenAnswer(i -> MessageEntity.builder()
                .partnerCode("TEST").direction(i.getArgument(1)).messageNo("M-SQL002-" + sequence.incrementAndGet())
                .status(EdiEnum.MessageStatus.RECEIVED).shadow(true).build());
        files = spy(new LocalFileStoragePort(directory.toString()));
        doAnswer(i -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive(), "Files must be prepared outside a DB transaction");
            String path = (String)i.callRealMethod(); preparedFiles.add(path); return path;
        }).when(files).commit(anyString(), anyString(), any(Path.class));
        var numbers = mock(IControlNumberRepository.class);
        when(numbers.next(anyString(), any(), any())).thenAnswer(i -> sequence.incrementAndGet());
        service = new InboundMessageService(partners, messages, tasks, documents, files,
                new StaediTranslationService(numbers), new DefaultPurchaseOrderMapping(), generator, persistence);
    }
    void initializePersistence() throws Exception {
        messages = mock(IMessageRepository.class); documents = mock(IDocumentRepository.class); tasks = mock(ITaskRepository.class);
        var reserved = new AtomicReference<MessageEntity>(); var durable = new CountDownLatch(1);
        when(messages.findByAs2MessageId(anyString(), any(), anyString())).thenAnswer(i -> Optional.ofNullable(committed.get()));
        when(messages.save(any())).thenAnswer(i -> {
            MessageEntity m = i.getArgument(0);
            if(m.getDirection() == EdiEnum.Direction.INBOUND && !reserved.compareAndSet(null,m)) {
                assertTrue(durable.await(5,TimeUnit.SECONDS)); collisions.incrementAndGet();
                throw duplicate("uk_as2_message_id");
            }
            m.setId(sequence.incrementAndGet()); return m.getId();
        });
        when(messages.saveInterchange(any())).thenAnswer(i -> { InterchangeEntity x=i.getArgument(0);interchanges.add(x);return sequence.incrementAndGet(); });
        when(messages.listInterchanges(any())).thenAnswer(i -> List.copyOf(interchanges));
        when(documents.save(any())).thenReturn(1L);
        doAnswer(i -> { if("ACK_BUILT".equals(i.getArgument(1))) { committed.set(reserved.get()); durable.countDown(); } return null; })
                .when(messages).appendLog(any(),anyString(),anyString(),nullable(String.class));
        persistence = new InboundPersistence(messages,tasks,documents);
    }
    static DuplicateKeyException duplicate(String key) {
        return new DuplicateKeyException("duplicate",new SQLException("Duplicate entry 'test' for key 'edi_message."+key+"'","23000",1062));
    }
    IInboundMessageService.InboundResult ingest(String id,byte[] bytes) { return service.ingestX12("TEST",new ByteArrayInputStream(bytes),id); }
    byte[] changedPayload() { return new String(payload,StandardCharsets.UTF_8).replace("TESTSKU","OTHER_SKU").getBytes(StandardCharsets.UTF_8); }
    void synchronizeFirstQueries() {
        var barrier = new CyclicBarrier(2);var calls=new AtomicInteger();
        doAnswer(i -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive(), "Identity lookup/recovery must be outside the rolled-back transaction");
            Optional<MessageEntity> result;
            if(mockingDetails(messages).isSpy()) result=(Optional<MessageEntity>)i.callRealMethod(); else result=Optional.ofNullable(committed.get());
            if(calls.incrementAndGet()<=2) { assertTrue(result.isEmpty()); barrier.await(5,TimeUnit.SECONDS); }
            return result;
        }).when(messages).findByAs2MessageId(anyString(),any(),anyString());
    }
    <T> List<T> compete(Callable<T> first,Callable<T> second) throws Exception {
        var pool=Executors.newFixedThreadPool(2);
        try { var a=pool.submit(first);var b=pool.submit(second);return List.of(a.get(15,TimeUnit.SECONDS),b.get(15,TimeUnit.SECONDS)); }
        finally {pool.shutdownNow();assertTrue(pool.awaitTermination(5,TimeUnit.SECONDS));}
    }
    String mdn(String id,byte[] bytes) {
        var request=new MockHttpServletRequest();request.setRemoteAddr("127.0.0.1");request.setContent(bytes);
        request.addHeader("Authorization","Bearer SQL002-local-test-token-12345");request.addHeader("AS2-From","PEER_AS2");
        request.addHeader("AS2-To","SELF_AS2");request.addHeader("Message-ID",id);
        return new As2ReceiveController(partners,service,files,new LegacyInboundAccess(true,"SQL002-local-test-token-12345"))
                .receive(request).getBody();
    }
    long frozenFileCount() throws IOException {try(var stream=Files.walk(directory)){return stream.filter(p->Files.isRegularFile(p)&&p.toString().endsWith(".x12")).count();}}
}
