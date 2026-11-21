package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.nio.file.Path;
import java.time.*;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class EdiAgentOrderTimeQueryTest {
    @TempDir Path dir;
    private final ObjectMapper json = new ObjectMapper();
    private Order850Database db;
    private AiEvidenceRepository store;
    private EdiAgentService agent;
    private AiModelService model;
    private OpenObserveLogService logs;

    @BeforeEach void setup() {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        db = PersistenceTestSupport.orderDatabase(ds, json);
        store = PersistenceTestSupport.evidence(ds, json, db, dir.toString());
        model = mock(AiModelService.class);
        logs = mock(OpenObserveLogService.class);
        agent = new EdiAgentService(store, model, db, mock(Order850Runtime.class),
                mock(PartnerConfigurationService.class), logs, mock(As2Runtime.class), json);
    }

    @AfterEach void close() { agent.stop(); }

    private EdiAgentService.Message query(String conversation, String intent) throws Exception {
        when(model.completeForHost(anyString(), anyString(), anyString())).thenReturn(intent);
        var pending = agent.send(conversation, "查询订单");
        return assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            while (true) {
                var message = agent.messages(conversation).stream()
                        .filter(m -> m.id().equals(pending.id())).findFirst().orElseThrow();
                if (List.of("COMPLETED", "ERROR").contains(message.status())) return message;
                Thread.sleep(5);
            }
        });
    }

    private EdiAgentService.OrderQueryWindow window(String id) {
        return store.get("ORDER_QUERY", "order-query:" + id, EdiAgentService.OrderQueryWindow.class);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 60, 44640})
    void validRelativeRangesKeepExactMinuteWindow(int minutes) throws Exception {
        var c = agent.create("");
        long before = System.currentTimeMillis();
        var reply = query(c.id(), "{\"action\":\"search_orders\",\"lastMinutes\":" + minutes + "}");
        long after = System.currentTimeMillis();
        assertEquals("COMPLETED", reply.status(), reply.text());
        var w = window(c.id());
        assertEquals(minutes * 60000L, w.end() - w.start());
        assertTrue(w.end() >= before && w.end() <= after);
        assertEquals(1, w.page());
        assertEquals("", w.partner());
        assertTrue(reply.text().contains("共 0 条，第 1 页，本页 0 条（每页50条）"));
        assertTrue(reply.text().contains("该范围没有已转换的订单任务"));
        assertTrue(reply.references().isEmpty());
        verifyNoInteractions(logs);
    }

    @Test void defaultRangeIsOneHourWithoutOrderNumber() throws Exception {
        var c = agent.create("");
        assertEquals("COMPLETED", query(c.id(), "{\"action\":\"search_orders\"}").status());
        assertEquals(3600000, window(c.id()).end() - window(c.id()).start());
        assertEquals(60, window(c.id()).minutes());
    }

    @Test void todayUsesShanghaiMidnight() throws Exception {
        var c = agent.create("");
        var zone = ZoneId.of("Asia/Shanghai");
        long beforeMidnight = LocalDate.now(zone).atStartOfDay(zone).toInstant().toEpochMilli();
        var reply = query(c.id(), "{\"action\":\"search_orders\",\"period\":\"today\"}");
        long afterMidnight = LocalDate.now(zone).atStartOfDay(zone).toInstant().toEpochMilli();
        assertEquals("COMPLETED", reply.status(), reply.text());
        assertTrue(window(c.id()).start() == beforeMidnight || window(c.id()).start() == afterMidnight);
        assertEquals("today", window(c.id()).period());
    }

    @Test void matchingNextPageReusesPreviousWindow() throws Exception {
        var c = agent.create("P");
        var previous = new EdiAgentService.OrderQueryWindow("P", "ERROR", 1000, 2000, 60, "", 1);
        store.put("ORDER_QUERY", "order-query:" + c.id(), "P", previous);
        var reply = query(c.id(), "{\"action\":\"search_orders\",\"status\":\"ERROR\",\"page\":2}");
        assertEquals("COMPLETED", reply.status(), reply.text());
        var next = window(c.id());
        assertEquals(previous.start(), next.start());
        assertEquals(previous.end(), next.end());
        assertEquals(2, next.page());
        assertTrue(reply.text().contains("范围：P"));
    }

    @ParameterizedTest
    @CsvSource({"Q,ERROR,60,''", "P,SYNCED,60,''", "P,ERROR,30,''", "P,ERROR,60,today"})
    void changedCriteriaStartNewWindow(String partner, String status, int minutes, String period) throws Exception {
        var c = agent.create("P");
        store.put("ORDER_QUERY", "order-query:" + c.id(), "P",
                new EdiAgentService.OrderQueryWindow("P", "ERROR", 1000, 2000, 60, "", 1));
        var intent = json.createObjectNode().put("action", "search_orders").put("partner", partner)
                .put("status", status).put("lastMinutes", minutes).put("period", period).put("page", 2);
        var reply = query(c.id(), json.writeValueAsString(intent));
        assertEquals("COMPLETED", reply.status(), reply.text());
        var next = window(c.id());
        assertNotEquals(2000, next.end());
        assertEquals(partner, next.partner());
        assertEquals(status, next.status());
        assertEquals(minutes, next.minutes());
        assertEquals(period, next.period());
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, 44641})
    void invalidMinutesFailBeforePersistingWindow(int minutes) throws Exception {
        var c = agent.create("");
        var reply = query(c.id(), "{\"action\":\"search_orders\",\"lastMinutes\":" + minutes + "}");
        assertEquals("ERROR", reply.status());
        assertEquals("请查询1分钟至31天以内的订单", reply.text());
        assertNull(window(c.id()));
        verifyNoInteractions(logs);
    }

    @Test void invalidStatusFailsBeforePersistingWindow() throws Exception {
        var c = agent.create("");
        var reply = query(c.id(), "{\"action\":\"search_orders\",\"status\":\"UNKNOWN_STATUS\"}");
        assertEquals("ERROR", reply.status());
        assertEquals("不支持的订单状态筛选", reply.text());
        assertNull(window(c.id()));
    }


    @Test void resultsArePagedWithOrderLinksAndReceiptDuplicatesAreNotRepeated() throws Exception {
        var timestamp = Instant.now().minusSeconds(1).toString();
        for (int n = 0; n < 51; n++) {
            String order = "PO+" + n + "/TEST";
            db.insertJob(new Order850Runtime.Job("j" + n, "s" + n, "P", order, "T", "h",
                    null, "ERROR", "接口失败", timestamp));
            store.index(new As2Runtime.Event("e" + n, "P", "IN", "m" + n, "RECEIVED",
                            timestamp, "", "h", 42),
                    new As2Runtime.MessageMetadata(List.of("850"), List.of(order)));
        }
        store.index(new As2Runtime.Event("duplicate", "P", "IN", "m0", "DUPLICATE_RECEIVED",
                        timestamp, "", "h", 42),
                new As2Runtime.MessageMetadata(List.of("850"), List.of("PO+0/TEST")));
        var c = agent.create("P");
        var first = query(c.id(), "{\"action\":\"search_orders\",\"status\":\"ERROR\"}");
        assertEquals("COMPLETED", first.status(), first.text());
        assertEquals(50, first.references().size());
        assertTrue(first.text().contains("共 51 条"));
        assertTrue(first.text().contains("查询同一时间范围的第 2 页"));
        assertTrue(first.references().stream().allMatch(r ->
                r.get("url").startsWith("#/order-sync?partner=P&query=PO%2B")
                        && r.get("url").endsWith("%2FTEST")));
        var saved = window(c.id());
        var second = query(c.id(), "{\"action\":\"search_orders\",\"status\":\"ERROR\",\"page\":2}");
        assertEquals("COMPLETED", second.status(), second.text());
        assertEquals(1, second.references().size());
        assertEquals(saved.start(), window(c.id()).start());
        assertEquals(saved.end(), window(c.id()).end());
        assertFalse(second.text().contains("还有后续订单"));
        verifyNoInteractions(logs);
    }

    @Test void firstPageNeverReusesPreviousWindow() throws Exception {
        var c = agent.create("");
        store.put("ORDER_QUERY", "order-query:" + c.id(), "",
                new EdiAgentService.OrderQueryWindow("", "", 1000, 2000, 60, "", 2));
        assertEquals("COMPLETED", query(c.id(), "{\"action\":\"search_orders\",\"page\":1}").status());
        assertNotEquals(2000, window(c.id()).end());
    }
}
