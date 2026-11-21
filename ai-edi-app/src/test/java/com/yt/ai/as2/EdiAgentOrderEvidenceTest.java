package com.yt.ai.as2;

import com.yt.ai.domain.order.adapter.repository.IOrder850Repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class EdiAgentOrderEvidenceTest {
    @TempDir Path dir;
    private final ObjectMapper json = new ObjectMapper();
    private Order850Database db;
    private EdiAgentService agent;
    private AiModelService model;
    private Order850Runtime orders;
    private OpenObserveLogService logs;

    @BeforeEach void setup() {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        db = PersistenceTestSupport.orderDatabase(ds, json);
        var store = PersistenceTestSupport.evidence(ds, json, db, dir.toString());
        model = mock(AiModelService.class);
        orders = mock(Order850Runtime.class);
        logs = mock(OpenObserveLogService.class);
        agent = new EdiAgentService(store, model, db, orders,
                mock(PartnerConfigurationService.class), logs, mock(As2Runtime.class), json);
    }

    @AfterEach void close() { agent.stop(); }

    private Order850Runtime.Job seed(String id, String partner, String number, String status,
                                     Instant timestamp) throws Exception {
        var job = new Order850Runtime.Job(id, "source", partner, number, "T", "hash",
                null, status, "本方处理详情", timestamp.toString());
        db.insertJob(job);
        var attempts = List.of(new IOrder850Repository.Attempt("attempt", status, "", "", "", "", ""));
        when(orders.orderTrace(partner, id)).thenReturn(new Order850Runtime.OrderTrace(
                job, null, null, "", null, null, attempts, Map.of(), Map.of()));
        return job;
    }

    private EdiAgentService.Message query(String scope, String number) throws Exception {
        String intent = json.writeValueAsString(json.createObjectNode()
                .put("action", "search_order").put("orderId", number));
        when(model.completeForHost(anyString(), anyString(), anyString())).thenReturn(intent);
        var c = agent.create(scope);
        var pending = agent.send(c.id(), "查询订单链路");
        return assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            while (true) {
                var message = agent.messages(c.id()).stream()
                        .filter(m -> m.id().equals(pending.id())).findFirst().orElseThrow();
                if (Set.of("COMPLETED", "ERROR").contains(message.status())) return message;
                Thread.sleep(5);
            }
        });
    }

    private OpenObserveLogService.Result evidence(String number, String link,
                                                  List<OpenObserveLogService.Evidence> entries) {
        return new OpenObserveLogService.Result(number, 0, 1, "EVIDENCE_FOUND",
                "内部日志显示业务异常，需核对", entries, link, false);
    }

    @ParameterizedTest
    @ValueSource(strings = {"SYNCED", "ERROR", "UNCONFIRMED"})
    void logEvidenceNeverRewritesHttpStatus(String status) throws Exception {
        seed("job", "P", "PO+1/TEST", status, Instant.now().minusSeconds(60));
        when(logs.search(anyString(), anyLong(), anyLong())).thenReturn(evidence("PO+1/TEST",
                "https://logs.example.com/order", List.of(
                        new OpenObserveLogService.Evidence("log", "time", "oms", "技术错误", "ERROR"))));
        var reply = query("P", "PO+1/TEST");
        assertEquals("COMPLETED", reply.status(), reply.text());
        assertTrue(reply.text().contains("HTTP处理状态 " + status + "；推送记录 1 次"));
        assertTrue(reply.text().contains("OMS核对：EVIDENCE_FOUND"));
        assertTrue(reply.text().contains("time · oms · 技术错误"));
        assertEquals(status, db.job("job").status());
        assertEquals(List.of(Map.of("label", "订单 PO+1/TEST",
                        "url", "#/order-sync?partner=P&query=PO%2B1%2FTEST"),
                Map.of("label", "内部日志 PO+1/TEST", "url", "https://logs.example.com/order")),
                reply.references());
    }

    @Test void absentOrderDoesNotSearchExternalLogs() throws Exception {
        var reply = query("", "MISSING");
        assertEquals("COMPLETED", reply.status());
        assertEquals("没有找到该完整订单号的订单任务，请核对交易伙伴；可在通信记录查看尚未转换的报文。", reply.text());
        assertTrue(reply.references().isEmpty());
        verifyNoInteractions(orders, logs);
    }

    @Test void substringMatchIsNotAnExactOrderMatch() throws Exception {
        seed("other", "P", "PREFIX-PO1-SUFFIX", "ERROR", Instant.now());
        var reply = query("P", "PO1");
        assertEquals("COMPLETED", reply.status());
        assertTrue(reply.text().startsWith("没有找到该完整订单号"));
        verify(orders, never()).orderTrace(anyString(), anyString());
        verifyNoInteractions(logs);
    }

    @Test void partnerScopeFiltersSameOrderNumber() throws Exception {
        seed("p", "P", "PO1", "ERROR", Instant.now());
        seed("q", "Q", "PO1", "SYNCED", Instant.now());
        when(logs.search(anyString(), anyLong(), anyLong())).thenReturn(evidence("PO1", "", List.of()));
        var reply = query("P", "PO1");
        assertEquals("COMPLETED", reply.status());
        assertTrue(reply.text().contains("P · PO1"));
        assertFalse(reply.text().contains("Q · PO1"));
        verify(orders, never()).orderTrace("Q", "q");
        assertEquals(1, reply.references().size());
    }

    @Test void globalScopeShowsAllExactPartnerMatches() throws Exception {
        seed("p", "P", "PO1", "ERROR", Instant.now());
        seed("q", "Q", "PO1", "SYNCED", Instant.now());
        when(logs.search(anyString(), anyLong(), anyLong())).thenReturn(evidence("PO1", "", List.of()));
        var reply = query("", "PO1");
        assertTrue(reply.text().contains("P · PO1"));
        assertTrue(reply.text().contains("Q · PO1"));
        assertEquals(2, reply.references().size());
        verify(logs, times(2)).search(eq("PO1"), anyLong(), anyLong());
    }

    @Test void externalLogFailureKeepsOrderAndPendingVerificationAdvice() throws Exception {
        seed("job", "P", "PO1", "UNCONFIRMED", Instant.now());
        when(logs.search(anyString(), anyLong(), anyLong())).thenThrow(new IllegalStateException("private endpoint detail"));
        var reply = query("P", "PO1");
        assertEquals("COMPLETED", reply.status());
        assertTrue(reply.text().contains("HTTP处理状态 UNCONFIRMED"));
        assertTrue(reply.text().contains("OMS核对：QUERY_ERROR · 日志查询失败；HTTP处理结果保留，OMS结果待核对。"));
        assertFalse(reply.text().contains("private endpoint detail"));
        assertEquals(1, reply.references().size());
        assertEquals("UNCONFIRMED", db.job("job").status());
    }

    @Test void evidenceOutputIsLimitedToTenEntries() throws Exception {
        seed("job", "P", "PO1", "ERROR", Instant.now());
        var entries = IntStream.rangeClosed(1, 12).mapToObj(n ->
                new OpenObserveLogService.Evidence("id" + n, "time", "oms", "entry-" + n + "-end", "ERROR")).toList();
        when(logs.search(anyString(), anyLong(), anyLong())).thenReturn(evidence("PO1", "", entries));
        var reply = query("P", "PO1");
        assertTrue(reply.text().contains("entry-10-end"));
        assertFalse(reply.text().contains("entry-11-end"));
        assertFalse(reply.text().contains("entry-12-end"));
    }

    @Test void enabledGatewayHandlesLogQueryWithoutDirectRequest() throws Exception {
        seed("job", "P", "PO1", "ERROR", Instant.ofEpochMilli(120000));
        var gateway = mock(McpReadToolsService.class);
        when(gateway.view()).thenReturn(new McpReadToolsService.View(1, true, "", "", "", false));
        when(gateway.call(eq("edi_search_order_logs"), anyMap()))
                .thenReturn(json.valueToTree(evidence("PO1", "", List.of())));
        agent.attachGateway(gateway);
        var reply = query("P", "PO1");
        assertEquals("COMPLETED", reply.status());
        verify(gateway).call("edi_search_order_logs", Map.of("order", "PO1", "start", 0L, "end", 1920000L));
        verifyNoInteractions(logs);
    }

    @Test void disabledGatewayUsesDirectLogQueryWithEndCappedAtNow() throws Exception {
        var time = Instant.now().minusSeconds(60);
        seed("job", "P", "PO1", "ERROR", time);
        var gateway = mock(McpReadToolsService.class);
        when(gateway.view()).thenReturn(new McpReadToolsService.View(1, false, "", "", "", false));
        agent.attachGateway(gateway);
        when(logs.search(anyString(), anyLong(), anyLong())).thenReturn(evidence("PO1", "", List.of()));
        long before = System.currentTimeMillis();
        assertEquals("COMPLETED", query("P", "PO1").status());
        long after = System.currentTimeMillis();
        verify(gateway, never()).call(anyString(), anyMap());
        verify(logs).search(eq("PO1"), eq(time.toEpochMilli() - 300000),
                longThat(end -> end >= before && end <= after));
    }

    @Test void gatewayFailureDoesNotSilentlySwitchToDirectLogs() throws Exception {
        seed("job", "P", "PO1", "ERROR", Instant.now());
        var gateway = mock(McpReadToolsService.class);
        when(gateway.view()).thenReturn(new McpReadToolsService.View(1, true, "", "", "", false));
        when(gateway.call(anyString(), anyMap())).thenThrow(new IllegalStateException("gateway error"));
        agent.attachGateway(gateway);
        var reply = query("P", "PO1");
        assertEquals("COMPLETED", reply.status());
        assertTrue(reply.text().contains("OMS核对：QUERY_ERROR"));
        verifyNoInteractions(logs);
    }

    @Test void invalidOrderNumbersKeepValidationMessage() throws Exception {
        for (String number : List.of("", "x".repeat(129))) {
            var reply = query("", number);
            assertEquals("ERROR", reply.status());
            assertEquals("请提供完整订单号", reply.text());
        }
        verifyNoInteractions(logs, orders);
    }

    @Test void traceFailureStillFailsRequestBeforeQueryingExternalLogs() throws Exception {
        seed("job", "P", "PO1", "ERROR", Instant.now());
        when(orders.orderTrace("P", "job")).thenThrow(new IllegalStateException("trace unavailable"));
        var reply = query("P", "PO1");
        assertEquals("ERROR", reply.status());
        assertEquals("trace unavailable", reply.text());
        verifyNoInteractions(logs);
    }
}
