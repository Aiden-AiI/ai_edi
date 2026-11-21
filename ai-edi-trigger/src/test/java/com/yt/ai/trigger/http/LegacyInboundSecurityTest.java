package com.yt.ai.trigger.http;

import com.yt.ai.cases.inbound.IInboundMessageService;
import com.yt.ai.cases.inbound.InboundMessageService;
import com.yt.ai.domain.document.adapter.repository.IDocumentRepository;
import com.yt.ai.domain.mapping.service.IPurchaseOrderMapping;
import com.yt.ai.domain.monitor.adapter.repository.IMessageRepository;
import com.yt.ai.domain.monitor.model.entity.MessageEntity;
import com.yt.ai.domain.monitor.service.MessageNoGenerator;
import com.yt.ai.domain.partner.adapter.repository.IPartnerRepository;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.storage.adapter.port.IFileStoragePort;
import com.yt.ai.domain.task.adapter.repository.ITaskRepository;
import com.yt.ai.domain.translation.service.ITranslationService;
import com.yt.ai.types.enums.EdiEnum;
import jakarta.servlet.Filter;
import jakarta.servlet.ServletInputStream;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.annotation.*;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;
import org.springframework.mock.web.*;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Real MVC routing/advice with mock business ports; never sends AS2 or contacts a database. */
class LegacyInboundSecurityTest {
    static final String TOKEN = "local-test-token-0123456789abcdef";
    final List<Path> tempFiles = new CopyOnWriteArrayList<>();
    AnnotationConfigWebApplicationContext context;
    MockMvc mvc;
    IPartnerRepository partners;
    IInboundMessageService inbound;
    IFileStoragePort files;

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    @ComponentScan(basePackages = "com.yt.ai.trigger.http", useDefaultFilters = false,
            includeFilters = @ComponentScan.Filter(type = FilterType.REGEX,
                    pattern = "com.yt.ai.trigger.http.(As2ReceiveController|ShadowInboundController|LegacyInboundAccess|LegacyInboundErrors|LegacyInboundFilter|GlobalExceptionHandler)"))
    static class TestConfiguration {
        @Bean static PropertySourcesPlaceholderConfigurer properties() { return new PropertySourcesPlaceholderConfigurer(); }
        @Bean IPartnerRepository partners() { return mock(IPartnerRepository.class); }
        @Bean IInboundMessageService inbound() { return mock(IInboundMessageService.class); }
        @Bean IFileStoragePort files() { return mock(IFileStoragePort.class); }
    }

    void start(boolean enabled, int limit, int concurrency) throws Exception {
        context = new AnnotationConfigWebApplicationContext();
        context.setServletContext(new MockServletContext());
        TestPropertyValues.of("edi.legacy-inbound.enabled=" + enabled,
                "edi.legacy-inbound.token=" + TOKEN, "edi.legacy-inbound.max-bytes=" + limit,
                "edi.legacy-inbound.concurrency=" + concurrency).applyTo(context);
        context.register(TestConfiguration.class);
        context.refresh();
        partners = context.getBean(IPartnerRepository.class);
        inbound = context.getBean(IInboundMessageService.class);
        files = context.getBean(IFileStoragePort.class);
        when(partners.findByAs2Pair("PEER", "SELF")).thenAnswer(i -> Optional.of(partner));
        when(partners.findByCode("P")).thenAnswer(i -> Optional.of(partner));
        when(files.createTempFile(anyString())).thenAnswer(i -> {
            Path p = Files.createTempFile("legacy-security-", ".tmp"); tempFiles.add(p); return p;
        });
        when(inbound.ingestX12(anyString(), any(), any())).thenAnswer(i -> {
            ((InputStream) i.getArgument(1)).readAllBytes(); return result();
        });
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBeansOfType(Filter.class).values().toArray(Filter[]::new)).build();
    }

    PartnerEntity partner = PartnerEntity.builder().partnerCode("P").as2Id("PEER").selfAs2Id("SELF")
            .status(EdiEnum.PartnerStatus.ENABLED).mode(EdiEnum.PartnerMode.SHADOW).usageIndicator("T").build();
    static IInboundMessageService.InboundResult result() {
        return new IInboundMessageService.InboundResult("M1", List.of("PO1"), "A", List.of());
    }
    static byte[] body(int n) {
        byte[] b = new byte[n]; Arrays.fill(b, (byte) ' ');
        System.arraycopy("ISA*".getBytes(StandardCharsets.US_ASCII), 0, b, 0, 4); return b;
    }
    TrackingRequest request(String path, byte[] body, long length, boolean token) {
        var r = new TrackingRequest(path, body, length);
        r.setRemoteAddr("127.0.0.1"); r.addHeader("AS2-From", "PEER"); r.addHeader("AS2-To", "SELF");
        r.addHeader("Message-ID", "<local-test>"); r.addHeader("AS2-Message-ID", "<local-test>");
        r.addParameter("partnerCode", "P");
        if (token) r.addHeader("Authorization", "Bearer " + TOKEN);
        if (length < 0) r.addHeader("Transfer-Encoding", "chunked");
        return r;
    }
    MockHttpServletResponse perform(TrackingRequest r) throws Exception { return mvc.perform(s -> r).andReturn().getResponse(); }

    @ParameterizedTest @ValueSource(strings = {"/as2", "/as2/receive", "/api/shadow/inbound"})
    void defaultDisabledBeforeReadingOrBusinessCalls(String path) throws Exception {
        start(false, 64, 2); var r = request(path, body(32), 32, true);
        assertEquals(403, perform(r).getStatus()); assertFalse(r.opened);
        verifyNoInteractions(partners, inbound, files);
    }

    @ParameterizedTest @ValueSource(strings = {"/as2", "/as2/receive", "/api/shadow/inbound"})
    void optInRequiresIndependentToken(String path) throws Exception {
        start(true, 64, 2); var r = request(path, body(32), 32, false);
        assertEquals(403, perform(r).getStatus()); assertFalse(r.opened);
        verifyNoInteractions(partners, inbound, files);
    }

    @ParameterizedTest @ValueSource(strings = {"/as2", "/api/shadow/inbound"})
    void rejectsLiveAndProductionAndDisabledPartners(String path) throws Exception {
        start(true, 64, 2);
        partner.setMode(EdiEnum.PartnerMode.LIVE); assertDeniedWithoutRead(path);
        partner.setMode(EdiEnum.PartnerMode.SHADOW); partner.setUsageIndicator("P"); assertDeniedWithoutRead(path);
        partner.setUsageIndicator("T"); partner.setStatus(EdiEnum.PartnerStatus.DISABLED); assertDeniedWithoutRead(path);
        verifyNoInteractions(inbound, files);
    }
    void assertDeniedWithoutRead(String path) throws Exception {
        var r = request(path, body(32), 32, true); assertEquals(403, perform(r).getStatus()); assertFalse(r.opened);
    }

    @ParameterizedTest @ValueSource(strings = {"/as2", "/api/shadow/inbound"})
    void rejectsRemoteAndForwardedRequestsEvenWithToken(String path) throws Exception {
        start(true, 64, 2);
        var remote = request(path, body(32), 32, true); remote.setRemoteAddr("203.0.113.8");
        assertEquals(403, perform(remote).getStatus()); assertFalse(remote.opened);
        for (String h : List.of("Forwarded", "X-Forwarded-For", "X-Real-IP", "X-Forwarded-Host")) {
            var r = request(path, body(32), 32, true); r.addHeader(h, "");
            assertEquals(403, perform(r).getStatus(), h); assertFalse(r.opened);
        }
        verifyNoInteractions(partners, inbound, files);
    }

    @Test void unknownAs2PartnerDoesNotReadOrCreateTemporaryFile() throws Exception {
        start(true, 64, 2); when(partners.findByAs2Pair("PEER", "SELF")).thenReturn(Optional.empty());
        var r = request("/as2/receive", body(32), -1, true); var response = perform(r);
        assertEquals(200, response.getStatus()); assertTrue(response.getContentAsString().contains("processed/error"));
        assertFalse(r.opened); verifyNoInteractions(files, inbound);
    }

    @ParameterizedTest @ValueSource(strings = {"/as2", "/as2/receive", "/api/shadow/inbound"})
    void declaredOversizeRejectedBeforeRead(String path) throws Exception {
        start(true, 32, 2); var r = request(path, body(40), 40, true);
        assertEquals(413, perform(r).getStatus()); assertFalse(r.opened); verifyNoInteractions(files, inbound);
    }

    @ParameterizedTest @ValueSource(strings = {"/as2", "/as2/receive", "/api/shadow/inbound"})
    void chunkedOversizeStopsAtLimitPlusOneAndCleansFiles(String path) throws Exception {
        start(true, 32, 2); var r = request(path, body(40), -1, true);
        assertEquals(413, perform(r).getStatus()); assertEquals(33, r.bytes);
        for (Path p : tempFiles) assertFalse(Files.exists(p));
        if (!path.equals("/api/shadow/inbound")) verifyNoInteractions(inbound);
        assertEquals(200, perform(request(path, body(32), -1, true)).getStatus(), "permit must be returned");
    }

    @ParameterizedTest @ValueSource(strings = {"/as2", "/as2/receive", "/api/shadow/inbound"})
    void exactLimitPreservesSuccessContract(String path) throws Exception {
        start(true, 32, 2); var r = request(path, body(32), -1, true); var response = perform(r);
        assertEquals(200, response.getStatus()); assertEquals(32, r.bytes);
        if (path.equals("/api/shadow/inbound")) {
            assertTrue(response.getContentAsString().contains("\"code\":\"0000\""));
            assertTrue(response.getContentAsString().contains("PO1"));
        } else {
            assertTrue(response.getContentType().startsWith("multipart/report"));
            assertEquals("SELF", response.getHeader("AS2-From")); assertEquals("PEER", response.getHeader("AS2-To"));
            assertTrue(response.getContentAsString().contains("Original-Message-ID: <local-test>"));
            assertTrue(response.getContentAsString().contains("; processed\r\n"));
        }
        for (Path p : tempFiles) assertFalse(Files.exists(p));
    }

    @Test void concurrencyBudgetIsSharedAcrossBothLegacyRoutesAndReleased() throws Exception {
        start(true, 64, 1); var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        doAnswer(i -> {
            ((InputStream) i.getArgument(1)).readAllBytes(); entered.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("test release timed out"); return result();
        }).when(inbound).ingestX12(anyString(), any(), any());
        var executor = Executors.newSingleThreadExecutor();
        try {
            var first = executor.submit(() -> perform(request("/as2", body(32), -1, true)));
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            var second = request("/api/shadow/inbound", body(32), -1, true);
            assertEquals(429, perform(second).getStatus()); assertFalse(second.opened);
            release.countDown(); assertEquals(200, first.get(3, TimeUnit.SECONDS).getStatus());
            assertEquals(200, perform(request("/api/shadow/inbound", body(32), -1, true)).getStatus());
        } finally { release.countDown(); executor.shutdownNow(); }
    }

    @Test void storageFailureReturnsAdmissionPermit() throws Exception {
        start(true, 64, 1); doThrow(new IOException("local simulated failure")).when(files).createTempFile(anyString());
        for (int i = 0; i < 3; i++) {
            var response = perform(request("/as2", body(32), -1, true));
            assertEquals(200, response.getStatus()); assertTrue(response.getContentAsString().contains("processed/error"));
        }
        verify(files, times(3)).createTempFile(anyString());
    }

    @ParameterizedTest @ValueSource(strings = {"/as2", "/api/shadow/inbound"})
    void wrongTokenRejectedWithoutLeakingConfiguredSecret(String path) throws Exception {
        start(true, 64, 2);
        var r = request(path, body(32), -1, false); r.addHeader("Authorization", "Bearer wrong-token");
        var response = perform(r);
        assertEquals(403, response.getStatus()); assertFalse(r.opened);
        assertFalse(response.getContentAsString().contains(TOKEN));
        verifyNoInteractions(partners, inbound, files);
    }

    @Test void invalidSafetyConfigurationFailsClosed() {
        assertThrows(IllegalArgumentException.class, () -> new LegacyInboundAccess(true, ""));
        assertThrows(IllegalArgumentException.class, () -> new LegacyInboundAccess(true, TOKEN, 8388609, 2));
        assertThrows(IllegalArgumentException.class, () -> new LegacyInboundAccess(true, TOKEN, 64, 0));
    }

    @Test void realShadowServiceDoesNotParseOrPersistAnOversizedStreamAndCleansItsFile() throws Exception {
        start(true, 32, 1);
        var messages = mock(IMessageRepository.class);
        var tasks = mock(ITaskRepository.class);
        var documents = mock(IDocumentRepository.class);
        var translation = mock(ITranslationService.class);
        var mapping = mock(IPurchaseOrderMapping.class);
        var generator = mock(MessageNoGenerator.class);
        when(generator.newMessage(anyString(), any(), anyBoolean())).thenReturn(
                MessageEntity.builder().messageNo("LOCAL-M1").build());
        var service = new InboundMessageService(partners, messages, tasks,
                documents, files, translation, mapping, generator);
        doAnswer(i -> service.ingestX12(i.getArgument(0), i.getArgument(1), i.getArgument(2)))
                .when(inbound).ingestX12(anyString(), any(), any());
        var request = request("/api/shadow/inbound", body(40), -1, true);
        assertEquals(413, perform(request).getStatus()); assertEquals(33, request.bytes);
        assertEquals(1, tempFiles.size()); assertFalse(Files.exists(tempFiles.get(0)));
        verifyNoInteractions(translation, mapping, tasks, documents);
        verify(files, never()).commit(anyString(), anyString(), any());
        verify(messages).findByAs2MessageId("P", EdiEnum.Direction.INBOUND, "<local-test>");
        verifyNoMoreInteractions(messages);
    }

    @Test void disabledGateRunsBeforeServletParameterParsing() throws Exception {
        start(false, 32, 1);
        var parsed = new AtomicBoolean();
        var r = new MockHttpServletRequest("POST", "/api/shadow/inbound") {
            @Override public String[] getParameterValues(String name) {
                parsed.set(true); return new String[]{"P"};
            }
        };
        r.setContentType("application/x-www-form-urlencoded"); r.setContent("partnerCode=P".getBytes());
        assertEquals(403, mvc.perform(s -> r).andReturn().getResponse().getStatus());
        assertFalse(parsed.get(), "disabled gate must precede lazy servlet parameter/body parsing");
        verifyNoInteractions(partners, inbound, files);
    }

    @ParameterizedTest @ValueSource(strings = {"application/x-www-form-urlencoded", "multipart/form-data; boundary=test"})
    void legacyRawIntakeRejectsFrameworkParsedBodiesBeforeDispatch(String type) throws Exception {
        start(true, 64, 1);
        var r = request("/as2", body(32), -1, true); r.setContentType(type);
        assertEquals(415, perform(r).getStatus()); assertFalse(r.opened);
        verifyNoInteractions(partners, inbound, files);
    }

    @AfterEach void close() throws IOException {
        if (context != null) context.close();
        for (Path p : tempFiles) Files.deleteIfExists(p);
    }
    static final class TrackingRequest extends MockHttpServletRequest {
        final long declared; boolean opened; int bytes;
        TrackingRequest(String path, byte[] body, long length) { super("POST", path); declared = length; setContent(body); }
        @Override public long getContentLengthLong() { return declared; }
        @Override public ServletInputStream getInputStream() {
            opened = true; var stream = super.getInputStream();
            return new DelegatingServletInputStream(new FilterInputStream(stream) {
                @Override public int read() throws IOException { int b = in.read(); if (b >= 0) bytes++; return b; }
                @Override public int read(byte[] b, int o, int n) throws IOException { int size = in.read(b, o, n); if (size > 0) bytes += size; return size; }
            });
        }
    }
}
