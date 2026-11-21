package com.yt.ai.inventory846;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.as2.As2Runtime;
import com.yt.ai.config.As2Settings;
import com.yt.ai.domain.inventory846.adapter.repository.IInventory846Repository;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.domain.workflow.adapter.repository.IWorkflowRepository;
import com.yt.ai.domain.workflow.model.WorkflowGraph;
import com.yt.ai.infrastructure.adapter.repository.Inventory846Repository;
import com.yt.ai.infrastructure.adapter.repository.WorkflowPortLogRepository;
import com.yt.ai.infrastructure.dao.Inventory846Mapper;
import com.yt.ai.infrastructure.dao.WorkflowPortLogMapper;
import com.yt.ai.infrastructure.storage.Inventory846Files;
import com.yt.ai.infrastructure.translation.StaediTranslationService;
import com.yt.ai.types.enums.EdiEnum;
import com.yt.ai.workflow.WorkflowPortArchive;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class Inventory846ServiceTest {
    @TempDir Path directory;
    Inventory846Service service;
    IInventory846Repository repository;
    Inventory846Files files;
    DriverManagerDataSource source;
    PartnerEntity partner;
    PartnerConfigurationService partners;
    As2Runtime as2;
    static final byte[] CSV =
            ("aces_part_name,description,stock_qty,Atlanta,California,Illinois,New"
                 + " Jersey,price,Retail Price\n"
                 + "SKU1,Test,23,1,0,0,0,1.00,2.00\n")
                    .getBytes(StandardCharsets.UTF_8);

    @BeforeEach
    void setup() throws Exception {
        source =
                new DriverManagerDataSource(
                        "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1",
                        "sa",
                        "");
        var json = new ObjectMapper();
        repository = new Inventory846Repository(new Inventory846Mapper(source, json, true));
        var settings = new As2Settings();
        settings.setDataDir(directory.toString());
        files = spy(new Inventory846Files(Path.of(settings.getDataDir()), repository));
        partners = mock(PartnerConfigurationService.class);
        partner = new PartnerEntity();
        partner.setPartnerCode("P");
        partner.setStatus(EdiEnum.PartnerStatus.ENABLED);
        partner.setSelfIsaQualifier("ZZ");
        partner.setSelfIsaId("SELF");
        partner.setIsaQualifier("ZZ");
        partner.setIsaId("PEER");
        partner.setUsageIndicator("T");
        partner.setSelfGsId("SELF");
        partner.setGsId("PEER");
        when(partners.get("P")).thenReturn(partner);
        var workflows = mock(IWorkflowRepository.class);
        var graph =
                new WorkflowGraph(
                        "Inventory",
                        "846",
                        List.of(new WorkflowGraph.Node("WEBHOOK", "WEBHOOK", "Webhook", 0, 0)),
                        List.of());
        when(workflows.get("P", "846"))
                .thenReturn(new IWorkflowRepository.Design("846", 1, graph, graph));
        var archive =
                new WorkflowPortArchive(
                        new WorkflowPortLogRepository(new WorkflowPortLogMapper(source, true)),
                        workflows);
        ReflectionTestUtils.invokeMethod(archive, "attachFiles", files, repository);
        var translation = new StaediTranslationService((p, d, t) -> 1);
        var persistence = new Inventory846ReceivePersistence(repository, files, partners, translation, workflows, archive, json);
        var persistenceProxy = new ProxyFactory(persistence);
        persistenceProxy.setProxyTargetClass(true);
        persistenceProxy.addAdvice(new TransactionInterceptor(
                new DataSourceTransactionManager(source),
                new AnnotationTransactionAttributeSource()));
        service =
                new Inventory846Service(
                        repository,
                        files,
                        partners,
                        translation,
                        workflows,
                        archive,
                        as2 = mock(As2Runtime.class),
                        json,
                        (Inventory846ReceivePersistence) persistenceProxy.getProxy(),
                        1024 * 1024);
        service.attach("P");
        var c = service.configuration("P");
        service.configure("P", c.revision(), true, true, false, c.profile());
    }

    @AfterEach
    void close() {
        service.close();
    }

    @Test
    void durableReceiptIdempotencyAndCompleteConversion() throws Exception {
        var first =
                service.receive(
                        "P",
                        "stock.csv",
                        "batch-001",
                        null,
                        CSV.length,
                        new ByteArrayInputStream(CSV));
        assertEquals("RECEIVED", first.status());
        var repeated =
                service.receive(
                        "P",
                        "stock.csv",
                        "batch-001",
                        first.sha256(),
                        CSV.length,
                        new ByteArrayInputStream(CSV));
        assertEquals(first.id(), repeated.id());
        ReflectionTestUtils.invokeMethod(service, "process", first);
        var complete = service.get("P", first.id());
        assertEquals("READY", complete.status());
        assertEquals(1, complete.items());
        assertNotNull(service.artifact("P", first.id(), "X12"));
        assertNotNull(service.artifact("P", first.id(), "MODEL"));
        assertThrows(
                ResponseStatusException.class,
                () ->
                        service.receive(
                                "P",
                                "other.csv",
                                "batch-001",
                                null,
                                CSV.length,
                                new ByteArrayInputStream(CSV)));
        assertThrows(IllegalArgumentException.class, () -> service.queue("P", first.id(), false));
        assertEquals("QUEUED", service.queue("P", first.id(), true).status());
    }

    @Test
    void partialChecksumAndOversizeRequestsDoNotCreateJobs() throws Exception {
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        service.receive(
                                "P",
                                "stock.csv",
                                "bad-hash-1",
                                "a".repeat(64),
                                CSV.length,
                                new ByteArrayInputStream(CSV)));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        service.receive(
                                "P",
                                "stock.csv",
                                "bad-size-1",
                                null,
                                CSV.length + 1,
                                new ByteArrayInputStream(CSV)));
        assertThrows(
                ResponseStatusException.class,
                () ->
                        service.receive(
                                "P",
                                "stock.csv",
                                "too-large",
                                null,
                                2 * 1024 * 1024,
                                new ByteArrayInputStream(CSV)));
        assertEquals(0, service.page("P", "", 1, 20).total());
    }

    @Test
    void restartNeverAutomaticallyResendsUncertainDelivery() throws Exception {
        var job =
                service.receive(
                        "P",
                        "stock.csv",
                        "restart-1",
                        null,
                        CSV.length,
                        new ByteArrayInputStream(CSV));
        repository.transition(job.id(), "RECEIVED", "SENDING", 1, "test", "send-event");
        repository.recover();
        assertEquals("UNCONFIRMED", service.get("P", job.id()).status());
        assertTrue(repository.pending().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> service.queue("P", job.id(), true));
    }

    @Test
    void downloadTicketsAreShortLivedSingleUse() throws Exception {
        var job =
                service.receive(
                        "P",
                        "stock.csv",
                        "download-1",
                        null,
                        CSV.length,
                        new ByteArrayInputStream(CSV));
        var a = service.artifact("P", job.id(), "CSV");
        var downloads = new InventoryFileDownloads();
        String url = downloads.issue(a);
        String ticket = url.substring(url.lastIndexOf('/') + 1);
        assertEquals(a, downloads.consume(ticket));
        assertThrows(NoSuchElementException.class, () -> downloads.consume(ticket));
        assertThrows(
                NoSuchElementException.class, () -> service.artifact("OTHER", job.id(), "CSV"));
    }
    @Test void uploadReadsOutsideTransactionAndArchivePersistsInsideShortTransaction() throws Exception {
        var readInTransaction = new AtomicBoolean();
        var readWithConnection = new AtomicBoolean();
        var archiveInTransaction = new AtomicBoolean();
        doAnswer(invocation -> {
            archiveInTransaction.set(TransactionSynchronizationManager.isActualTransactionActive());
            return invocation.callRealMethod();
        }).when(files).preview(any());
        var input = new ByteArrayInputStream(CSV) {
            @Override public synchronized int read(byte[] buffer, int offset, int count) {
                readInTransaction.compareAndSet(false, TransactionSynchronizationManager.isActualTransactionActive());
                readWithConnection.compareAndSet(false, TransactionSynchronizationManager.hasResource(source));
                return super.read(buffer, offset, count);
            }
        };
        var job = transactional().receive("P", "stock.csv", "r014-upload-001", null, CSV.length, input);
        assertFalse(readInTransaction.get(), "network reads must not hold a database transaction");
        assertFalse(readWithConnection.get(), "network reads must not hold a transaction-bound connection");
        assertTrue(archiveInTransaction.get(), "job, artifacts and port logs must still persist atomically");
        assertEquals("RECEIVED", job.status());
    }
    @Test void uploadSuspendsAndRestoresAnExistingCallerTransaction() {
        var reads = new AtomicInteger();
        var input = new ByteArrayInputStream(CSV) {
            @Override public synchronized int read(byte[] buffer, int offset, int count) {
                assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
                assertFalse(TransactionSynchronizationManager.hasResource(source));
                reads.incrementAndGet();
                return super.read(buffer, offset, count);
            }
        };
        var outer = new TransactionTemplate(
                new DataSourceTransactionManager(source));
        outer.executeWithoutResult(status -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            try {
                assertEquals("RECEIVED", transactional().receive("P", "stock.csv", "r014-outer-001", null, CSV.length, input).status());
            } catch (Exception e) { throw new IllegalStateException(e); }
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
        });
        assertTrue(reads.get() > 0);
    }
    @Test void partnerDisabledDuringUploadCannotCreateTaskOrRetainFile() throws Exception {
        var input = new ByteArrayInputStream(CSV) {
            @Override public synchronized int read(byte[] buffer, int offset, int count) {
                partner.setStatus(EdiEnum.PartnerStatus.DISABLED);
                return super.read(buffer, offset, count);
            }
        };
        assertThrows(IllegalArgumentException.class, () -> transactional().receive("P", "stock.csv", "r014-disabled-001", null, CSV.length, input));
        assertEquals(0, new JdbcTemplate(source).queryForObject("SELECT COUNT(*) FROM edi_inventory846_job", Integer.class));
        try (var paths = Files.walk(directory.resolve("inventory846"))) { assertEquals(0, paths.filter(Files::isRegularFile).count()); }
    }
    Inventory846Service transactional() {
        var proxy = new ProxyFactory(service);
        proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(
                new DataSourceTransactionManager(source),
                new AnnotationTransactionAttributeSource()));
        return (Inventory846Service) proxy.getProxy();
    }
    @Test void checkedArchiveFailureRollsBackJobArtifactAndLogsThenSameKeyCanRetry() throws Exception {
        var tx = transactional();
        doCallRealMethod().doThrow(new IOException("injected preview failure")).when(files).preview(any());
        assertThrows(IOException.class, () -> tx.receive("P", "stock.csv", "rollback-001", null, CSV.length, new ByteArrayInputStream(CSV)));
        var jdbc = new JdbcTemplate(source);
        for (String table : List.of("edi_inventory846_job", "edi_inventory846_artifact", "edi_workflow_port_log", "edi_inventory846_file_link"))
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class), table);
        try (var paths = Files.walk(directory.resolve("inventory846"))) { assertEquals(0, paths.filter(Files::isRegularFile).count()); }
        doCallRealMethod().when(files).preview(any());
        var job = tx.receive("P", "stock.csv", "rollback-001", null, CSV.length, new ByteArrayInputStream(CSV));
        assertEquals("RECEIVED", job.status());
        assertTrue(Files.exists(files.path(service.artifact("P", job.id(), "CSV"))));
    }
    @Test void cleanupFailurePreservesPrimaryExceptionAndAlwaysReleasesUploadPermit() throws Exception {
        var tx = transactional();
        doAnswer(invocation -> { throw new IOException("primary archive failure"); }).when(files).preview(any());
        doAnswer(invocation -> { throw new IOException("cleanup failure"); }).when(files).delete(any());
        for (int i=0;i<3;i++) {
            var failure = assertThrows(IOException.class, () -> tx.receive("P", "stock.csv", "cleanup-001", null, CSV.length, new ByteArrayInputStream(CSV)));
            assertEquals("primary archive failure", failure.getMessage());
            assertEquals(1, failure.getSuppressed().length);
            assertEquals("cleanup failure", failure.getSuppressed()[0].getMessage());
        }
        assertEquals(0, service.page("P", "", 1, 20).total());
    }

    @ParameterizedTest
    @ValueSource(strings={"selfGsId","gsId","selfIsaQualifier","isaQualifier"})
    void changedGsOrQualifierBlocksFrozenInventoryBeforeQueueAndTransport(String field) throws Exception {
        var job=service.receive("P","stock.csv","identity-001",null,CSV.length,new ByteArrayInputStream(CSV));
        ReflectionTestUtils.invokeMethod(service,"process",job);
        assertEquals("READY",service.get("P",job.id()).status());
        ReflectionTestUtils.setField(partner,field,field.endsWith("Qualifier")?"01":"CHANGED");
        assertThrows(IllegalArgumentException.class,()->service.queue("P",job.id(),true));
        assertEquals("READY",service.get("P",job.id()).status());
        verifyNoInteractions(as2);
    }
    @Test void unchangedAndSerializerDefaultIdentityCanSendThroughMockTransport() throws Exception {
        partner.setSelfGsId(null);partner.setGsId(null);
        var job=service.receive("P","stock.csv","identity-ok-1",null,CSV.length,new ByteArrayInputStream(CSV));
        ReflectionTestUtils.invokeMethod(service,"process",job);
        var queued=service.queue("P",job.id(),true);
        when(as2.sendInventoryFile(anyString(),anyString(),any(),anyString(),any())).thenReturn(new As2Runtime.Event("event","P","OUT","m","MDN_VERIFIED","","valid mock","",1));
        ReflectionTestUtils.invokeMethod(service,"send",queued);
        assertEquals("SENT",service.get("P",job.id()).status());
        verify(as2).sendInventoryFile(eq("P"),anyString(),any(),anyString(),any());
    }
    @Test void actualAs2BoundaryRechecksNewPartnerIdentityBeforeMetadataOrChannelSetup() throws Exception {
        var envelope=new StaediTranslationService((p,d,t)->1).wrapOutbound(partner,EdiEnum.DocType.INVENTORY_846,List.of());
        partner.setGsId("CHANGED");
        var runtime=new As2Runtime(partners,new ObjectMapper(),directory.toString(),"isolated-test-password");
        var payload=directory.resolve("synthetic.bin");Files.writeString(payload,"synthetic inventory fixture");
        var event=runtime.sendInventoryFile("P","isolated-event",payload,"h",envelope);
        assertEquals("SEND_FAILED",event.status());
        assertTrue(event.detail().contains("冻结身份"));
        assertFalse(Files.exists(directory.resolve("metadata/isolated-event.json")));
    }

}
