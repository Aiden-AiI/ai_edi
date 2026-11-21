package com.yt.ai.as2;

import com.yt.ai.cases.inbound.*;
import com.yt.ai.domain.document.adapter.repository.IDocumentRepository;
import com.yt.ai.domain.mapping.service.DefaultPurchaseOrderMapping;
import com.yt.ai.domain.monitor.adapter.repository.IMessageRepository;
import com.yt.ai.domain.monitor.model.entity.MessageEntity;
import com.yt.ai.domain.monitor.service.MessageNoGenerator;
import com.yt.ai.domain.partner.adapter.repository.IPartnerRepository;
import com.yt.ai.domain.storage.adapter.port.IFileStoragePort;
import com.yt.ai.domain.task.adapter.repository.ITaskRepository;
import com.yt.ai.domain.translation.adapter.repository.IControlNumberRepository;
import com.yt.ai.domain.translation.service.X12TestMessageGenerator;
import com.yt.ai.infrastructure.translation.StaediTranslationService;
import com.yt.ai.types.enums.EdiEnum;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LegacyInboundTransactionTest {
    @TempDir Path directory;
    final Order850RuntimeTest helper = new Order850RuntimeTest();
    JdbcTemplate jdbc;
    InboundMessageService service;
    IMessageRepository messages;
    ITaskRepository tasks;
    MessageNoGenerator generator;
    final List<Path> committedFiles = new ArrayList<>();

    @BeforeEach void setup() throws Exception {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(ds); jdbc.execute("CREATE TABLE tx_probe(kind VARCHAR(24))");
        messages = mock(IMessageRepository.class);
        var documents = mock(IDocumentRepository.class);
        tasks = mock(ITaskRepository.class);
        var partners = mock(IPartnerRepository.class);
        when(partners.findByCode("TEST")).thenReturn(Optional.of(helper.partner()));
        AtomicLong sequence = new AtomicLong();
        when(messages.save(any())).thenAnswer(invocation -> {
            write("message"); return sequence.incrementAndGet();
        });
        when(messages.saveInterchange(any())).thenAnswer(invocation -> { write("interchange"); return sequence.incrementAndGet(); });
        doAnswer(invocation -> { write("log"); return null; }).when(messages).appendLog(any(), anyString(), anyString(), nullable(String.class));
        when(documents.save(any())).thenAnswer(invocation -> { write("document"); return sequence.incrementAndGet(); });
        when(tasks.enqueue(any(), anyString(), anyString())).thenAnswer(invocation -> { write("task"); return null; });
        generator = mock(MessageNoGenerator.class);
        when(generator.newMessage(anyString(), any(), anyBoolean())).thenAnswer(invocation -> message(
                invocation.getArgument(1), invocation.getArgument(1) == EdiEnum.Direction.INBOUND ? "TEST-IN" : "TEST-ACK"));
        var files = mock(IFileStoragePort.class);
        when(files.createTempFile(anyString())).thenAnswer(invocation -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return Files.createTempFile(directory, "legacy-", ".tmp");
        });
        when(files.commit(anyString(), anyString(), any())).thenAnswer(invocation -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            Path committed = directory.resolve(UUID.randomUUID() + ".x12");
            Files.move(invocation.getArgument(2), committed); committedFiles.add(committed); return committed.toString();
        });
        var numbers = mock(IControlNumberRepository.class);
        when(numbers.next(anyString(), any(), any())).thenAnswer(invocation -> sequence.incrementAndGet());
        var translator = spy(new StaediTranslationService(numbers));
        doAnswer(invocation -> { assertFalse(TransactionSynchronizationManager.isActualTransactionActive()); return invocation.callRealMethod(); })
                .when(translator).parse(any(InputStream.class));
        doAnswer(invocation -> { assertFalse(TransactionSynchronizationManager.isActualTransactionActive()); return invocation.callRealMethod(); })
                .when(translator).writeTo(any(), any());
        var mapping = spy(new DefaultPurchaseOrderMapping());
        doAnswer(invocation -> { assertFalse(TransactionSynchronizationManager.isActualTransactionActive()); return invocation.callRealMethod(); })
                .when(mapping).toOrder(any());
        var writer = new InboundPersistence(messages, tasks, documents);
        var proxy = new ProxyFactory(writer); proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(new DataSourceTransactionManager(ds), new AnnotationTransactionAttributeSource()));
        service = new InboundMessageService(partners, messages, tasks, documents, files, translator, mapping, generator,
                (InboundPersistence) proxy.getProxy());
    }
    MessageEntity message(EdiEnum.Direction direction, String number) {
        return MessageEntity.builder().partnerCode("TEST").direction(direction).messageNo(number).status(EdiEnum.MessageStatus.RECEIVED).build();
    }
    void write(String kind) {
        assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
        jdbc.update("INSERT INTO tx_probe VALUES(?)", kind);
    }
    InputStream raw() {
        return new ByteArrayInputStream(X12TestMessageGenerator.generate(helper.partner(), X12TestMessageGenerator.Direction.INBOUND)
                .content().getBytes(StandardCharsets.UTF_8));
    }
    @Test void preparationRunsOutsideTransactionAndPreparedRowsCommitTogether() {
        var result = service.ingestX12("TEST", raw(), "legacy-as2");
        assertEquals("A", result.ackStatus()); assertEquals(1, result.poNumbers().size()); assertTrue(result.errors().isEmpty());
        assertEquals(2, committedFiles.size()); assertEquals(9, jdbc.queryForObject("SELECT COUNT(*) FROM tx_probe", Integer.class));
    }
    @Test void ackPersistenceFailureRollsBackAllRowsAndRetainsPreparedFilesForDiagnosis() {
        doAnswer(invocation -> {
            MessageEntity message = invocation.getArgument(0);
            write("message");
            if (message.getDirection() == EdiEnum.Direction.OUTBOUND) throw new IllegalStateException("injected ACK row failure");
            return 1L;
        }).when(messages).save(any());
        assertThrows(IllegalStateException.class, () -> service.ingestX12("TEST", raw(), "legacy-as2"));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM tx_probe", Integer.class));
        assertEquals(2, committedFiles.size()); assertTrue(committedFiles.stream().allMatch(Files::exists));
    }
    @Test void ackNumberCannotReuseTheUncommittedInboundNumber() {
        when(generator.newMessage(anyString(), eq(EdiEnum.Direction.OUTBOUND), anyBoolean()))
                .thenReturn(message(EdiEnum.Direction.OUTBOUND, "TEST-IN"), message(EdiEnum.Direction.OUTBOUND, "TEST-ACK"));
        service.ingestX12("TEST", raw(), "legacy-as2");
        verify(generator, times(2)).newMessage(anyString(), eq(EdiEnum.Direction.OUTBOUND), anyBoolean());
    }
    @Test void outboxFailureRollsBackOrderAndMessageThenSameMessageCanRetry() {
        doThrow(new IllegalStateException("injected outbox failure")).when(tasks).enqueue(any(), anyString(), anyString());
        assertThrows(IllegalStateException.class, () -> service.ingestX12("TEST", raw(), "legacy-as2"));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM tx_probe", Integer.class));
        doAnswer(invocation -> { write("task"); return null; }).when(tasks).enqueue(any(), anyString(), anyString());
        var retried = service.ingestX12("TEST", raw(), "legacy-as2");
        assertTrue(retried.errors().isEmpty());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM tx_probe WHERE kind='task'", Integer.class));
        assertEquals(9, jdbc.queryForObject("SELECT COUNT(*) FROM tx_probe", Integer.class));
    }

}
