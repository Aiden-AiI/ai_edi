package com.yt.ai.domain.ai;

import static org.junit.jupiter.api.Assertions.*;

import com.yt.ai.domain.ai.model.AgentActionCard;
import com.yt.ai.domain.ai.service.AgentActionCardPolicy;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AgentActionCardTest {

    @Test
    void safeHashValidatorBlocksOpenRedirectsAndXssSchemes() {
        assertTrue(AgentActionCardPolicy.isSafeInternalHash("#/exceptions?id=abc-123"));
        assertTrue(AgentActionCardPolicy.isSafeInternalHash("#/inventory?partner=TARGET"));
        assertTrue(
                AgentActionCardPolicy.isSafeInternalHash(
                        "#/order-sync?partner=WALMART&query=PO123"));
        assertTrue(AgentActionCardPolicy.isSafeInternalHash("#/monitoring"));

        assertFalse(AgentActionCardPolicy.isSafeInternalHash("javascript:alert(1)"));
        assertFalse(AgentActionCardPolicy.isSafeInternalHash("https://evil.example.com/#/orders"));
        assertFalse(AgentActionCardPolicy.isSafeInternalHash("//evil.example.com/test"));
        assertFalse(AgentActionCardPolicy.isSafeInternalHash("#/unknown-route"));
        assertFalse(AgentActionCardPolicy.isSafeInternalHash("#/inventory/../etc/passwd"));
    }

    @Test
    void deriveFromContextGeneratesCardsFromReferencesToolsAndKeywords() {
        List<Map<String, String>> refs =
                List.of(
                        Map.of(
                                "label",
                                "订单 PO-900",
                                "url",
                                "#/order-sync?partner=TARGET&query=PO-900"),
                        Map.of("label", "外部来源", "url", "https://example.com/doc"));
        List<AgentActionCard> cards =
                AgentActionCardPolicy.deriveFromContext(
                        "TARGET",
                        "请检查订单 PO-900 为什么失败，并查看 846 拦截",
                        "订单出现 ERROR 异常，同时 846 被拦截",
                        refs,
                        List.of("get_order_status", "get_partner_config"));

        assertFalse(cards.isEmpty());
        assertTrue(
                cards.stream()
                        .anyMatch(
                                c ->
                                        "NAVIGATE_ORDER_SYNC".equals(c.type())
                                                && c.targetHash()
                                                        .startsWith("#/order-sync?partner=TARGET")));
        assertTrue(
                cards.stream()
                        .anyMatch(
                                c ->
                                        "NAVIGATE_PARTNERS".equals(c.type())
                                                && "#/partners?partner=TARGET".equals(c.targetHash())));
        assertTrue(
                cards.stream()
                        .anyMatch(
                                c ->
                                        "NAVIGATE_INVENTORY_846".equals(c.type())
                                                && "#/inventory?partner=TARGET".equals(c.targetHash())));
        assertTrue(
                cards.stream()
                        .anyMatch(
                                c ->
                                        "NAVIGATE_EXCEPTIONS".equals(c.type())
                                                && "#/exceptions?partner=TARGET".equals(c.targetHash())));
        assertTrue(cards.stream().noneMatch(c -> c.targetHash().startsWith("https://")));
    }

    @Test
    void degradedFallbackCardsProvideDeterministicNavigationTargets() {
        var cards = AgentActionCardPolicy.degradedFallbackCards("ACME");
        assertEquals(4, cards.size());
        assertTrue(cards.stream().allMatch(c -> AgentActionCardPolicy.isSafeInternalHash(c.targetHash())));
        assertEquals("#/exceptions?partner=ACME", cards.get(0).targetHash());
    }
}
