package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.ai.model.ToolOutcome;
import com.yt.ai.domain.order.adapter.repository.IOrder850Repository;
import com.yt.ai.domain.order.model.Order850Models;
import com.yt.ai.domain.order855.adapter.repository.IOrder855Repository;
import com.yt.ai.order855.Order855Service;
import com.yt.ai.order856.Order856Service;
import java.util.*;
import org.junit.jupiter.api.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class OrderLifecycleServiceTest {
    final ObjectMapper json = new ObjectMapper();
    Order850Database orders; Order855Service confirmations; Order856Service shipments;
    FunctionalAckQueryService acks; As2Runtime as2; OrderLifecycleService service;

    @BeforeEach void setup() {
        orders = mock(Order850Database.class); confirmations = mock(Order855Service.class);
        shipments = mock(Order856Service.class); acks = mock(FunctionalAckQueryService.class); as2 = mock(As2Runtime.class);
        service = new OrderLifecycleService(orders, confirmations, shipments, acks, as2, json);
    }

    Order850Models.Job job() throws Exception {
        return new Order850Models.Job("job-1", "src-1", "ACME", "PO-1001", "P", "h",
                json.readTree("{\"yt_order\":{\"orderNo\":\"PO-1001\",\"details\":[{\"sku\":\"A1\",\"qty\":\"2\"}]}}"),
                "SUCCESS", "", "2026-10-14T01:00:00Z");
    }

    @Test void reportsConfirmationMdnAckAndMissingShipment() throws Exception {
        var job = job();
        when(orders.jobs(isNull(), isNull(), eq("PO-1001"), eq(1), eq(100)))
                .thenReturn(new IOrder850Repository.Page<>(List.of(job), 1, 1, 100, Map.of()));
        when(orders.source("src-1")).thenReturn(new Order850Models.Source("src-1", "ACME", "msg-1", "OK", "", "", ""));
        when(as2.events("ACME")).thenReturn(List.of(new As2Runtime.Event("in-1", "ACME", "IN", "msg-1", "RECEIVED", "2026-10-14T01:00:00Z", "", "h", 10)));
        when(confirmations.currentStates(any())).thenReturn(Map.of("job-1",
                new Order855Service.CurrentState("已确认", "ACCEPTED", "SENT", "c-1", "", 1L)));
        var confirmation = mock(IOrder855Repository.Job.class);
        when(confirmation.eventId()).thenReturn("out-1");
        when(confirmations.get("ACME", "c-1")).thenReturn(confirmation);
        when(as2.event("ACME", "out-1")).thenReturn(new As2Runtime.Event("out-1", "ACME", "OUT", "m2", "MDN_VERIFIED", "2026-10-14T02:00:00Z", "", "h", 10));
        when(acks.events(List.of("out-1"))).thenReturn(Map.of("out-1", new FunctionalAckQueryService.View("ACK_RECEIVED", true, List.of())));
        when(shipments.currentStates(any())).thenReturn(Map.of());

        var result = service.lookup("PO-1001", "");

        assertEquals(ToolOutcome.Status.SUCCESS, result.outcome().status(), result.text());
        assertTrue(result.text().contains("855 确认**：已确认"));
        assertTrue(result.text().contains("855 MDN：已收到并验证通过"));
        assertTrue(result.text().contains("855 997：已收到，接受"));
        assertTrue(result.text().contains("856 发货**：尚未发货"));
        assertTrue(result.text().contains("入站 MDN**：已验签解密"));
        assertTrue(result.text().contains("sku=A1"));
        assertEquals("#/order-sync?partner=ACME&query=PO-1001", result.references().get(0).get("url"));
    }

    @Test void unreadableSectionMakesResultPartialWithoutHidingOthers() throws Exception {
        var job = job();
        when(orders.jobs(any(), any(), any(), anyInt(), anyInt())).thenReturn(new IOrder850Repository.Page<>(List.of(job), 1, 1, 100, Map.of()));
        when(orders.source("src-1")).thenThrow(new IllegalStateException("db"));
        when(confirmations.currentStates(any())).thenReturn(Map.of());
        when(shipments.currentStates(any())).thenReturn(Map.of());

        var result = service.lookup("PO-1001", "ACME");

        assertEquals(ToolOutcome.Status.PARTIAL, result.outcome().status());
        assertTrue(result.text().contains("入站MDN（IllegalStateException）"));
        assertTrue(result.text().contains("855 确认**：尚未生成"));
    }

    @Test void unknownOrderIsEmptyNotFailure() throws Exception {
        when(orders.jobs(any(), any(), any(), anyInt(), anyInt())).thenReturn(new IOrder850Repository.Page<>(List.of(), 0, 1, 100, Map.of()));
        var result = service.lookup("PO-404", "");
        assertEquals(ToolOutcome.Status.EMPTY, result.outcome().status());
        assertTrue(result.text().contains("没有找到订单号 PO-404"));
    }
}
