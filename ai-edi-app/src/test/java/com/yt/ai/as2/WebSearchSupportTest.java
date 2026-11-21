package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WebSearchSupportTest {
    final ObjectMapper json = new ObjectMapper();

    @Test void citationsPreferResultObjectsThenMarkdownAndDropTheRest() {
        String payload = """
                {"results":[
                  {"title":"832 Price/Sales Catalog","url":"https://x12.org/832"},
                  {"title":"","url":"http://example.com/a"},
                  {"title":"skip","url":"javascript:alert(1)"},
                  {"title":"dup","url":"https://x12.org/832"}
                ]}
                另见 [段表](https://spec.example/832)
                """;
        var cites = McpCitations.from(payload);
        assertEquals("832 Price/Sales Catalog", cites.get(0).get("label"));
        assertEquals("https://x12.org/832", cites.get(0).get("url"));
        assertEquals("http://example.com/a", cites.get(1).get("url"));
        assertEquals("段表", cites.get(2).get("label"));
        assertEquals(3, cites.size());
        var many = new StringBuilder("{\"results\":[");
        for (int i = 0; i < 9; i++) many.append(i == 0 ? "" : ",").append("{\"title\":\"n\",\"url\":\"https://e/").append(i).append("\"}");
        assertEquals(8, McpCitations.from(many.append("]}").toString()).size());
    }

    @Test void searchRejectsPartnerDataAndAllowsPublicQuestions() throws Exception {
        var args = json.readTree("{\"query\":\"X12 832 segment BAK\"}");
        SearchArgumentGuard.check(args, List.of("ACME", "Acme Foods", "edi.example.com"));
        var leaked = json.readTree("{\"query\":\"ACME 的 832 报文\"}");
        assertEquals(SearchArgumentGuard.MESSAGE,
                assertThrows(IllegalArgumentException.class, () -> SearchArgumentGuard.check(leaked, List.of("ACME", "edi.example.com"))).getMessage());
        var named = json.readTree("{\"query\":\"给 Acme Foods 设计 832\"}");
        assertThrows(IllegalArgumentException.class, () -> SearchArgumentGuard.check(named, List.of("Acme Foods")));
        var host = json.readTree("{\"urls\":[\"https://edi.example.com/as2\"]}");
        assertThrows(IllegalArgumentException.class, () -> SearchArgumentGuard.check(host, List.of("edi.example.com")));
        var shortCode = json.readTree("{\"query\":\"catalog segment layout\"}");
        SearchArgumentGuard.check(shortCode, List.of("po"));
        assertThrows(IllegalArgumentException.class, () -> SearchArgumentGuard.check(json.readTree("{\"query\":\"po 832\"}"), List.of("po")));
    }

    @Test void fourthSearchAndThirdExtractAreRefused() {
        var budget = new SearchCallBudget();
        budget.consume("mcp__tavily__tavily_search");
        budget.consume("mcp__tavily__tavily_search");
        budget.consume("mcp__tavily__tavily_search");
        assertTrue(assertThrows(IllegalArgumentException.class, () -> budget.consume("mcp__tavily__tavily-search")).getMessage().contains("3次"));
        budget.consume("mcp__tavily__tavily_extract");
        budget.consume("mcp__tavily__tavily_extract");
        assertTrue(assertThrows(IllegalArgumentException.class, () -> budget.consume("mcp__tavily__extract")).getMessage().contains("2次"));
    }

    @Test void onlyTavilySearchAndExtractAreReadOnlyWithoutAHint() {
        assertTrue(ExternalMcpService.readOnlyTool("https://mcp.tavily.com/mcp", "tavily_search", json.createObjectNode()));
        assertTrue(ExternalMcpService.readOnlyTool("https://mcp.tavily.com/mcp", "tavily-extract", json.createObjectNode()));
        assertFalse(ExternalMcpService.readOnlyTool("https://mcp.tavily.com/mcp", "tavily_crawl", json.createObjectNode()));
        assertFalse(ExternalMcpService.readOnlyTool("https://mcp.other.test/mcp", "tavily_search", json.createObjectNode()));
        var hinted = json.createObjectNode().put("readOnlyHint", true);
        assertTrue(ExternalMcpService.readOnlyTool("https://mcp.other.test/mcp", "web_search", hinted));
    }

    @Test void fixedTavilyEndpointAllowsOnlyReadOnlySearchAndExtract() {
        assertEquals("https://mcp.tavily.com/mcp/", ExternalMcpService.endpoint("https://mcp.tavily.com/mcp"));
        assertEquals("https://other.example/mcp", ExternalMcpService.endpoint("https://other.example/mcp"));
        var policy = new McpToolAuthorization();
        var server = new ExternalMcpService.Config("tavily", 1, "网页搜索", true,
                "https://mcp.tavily.com/mcp", "2025-06-18", "BEARER", "sealed", List.of("tavily_search"));
        var readOnly = new ExternalMcpService.Tool("tavily_search", "", json.createObjectNode(), true, false);
        assertTrue(policy.configured(server, "tavily_search"));
        assertTrue(policy.allows(server, readOnly, McpToolAuthorization.AccessMode.READ_ONLY));
        var canonical = new ExternalMcpService.Config("tavily", 1, "网页搜索", true,
                "https://mcp.tavily.com/mcp/", "2025-06-18", "BEARER", "sealed", List.of("tavily-search"));
        assertTrue(policy.configured(canonical, "tavily-search"));
        assertFalse(policy.configured(server, "tavily_crawl"));
        assertFalse(policy.allows(server, new ExternalMcpService.Tool("tavily_search", "", json.createObjectNode(), false, false), McpToolAuthorization.AccessMode.READ_ONLY));
        var lookalike = new ExternalMcpService.Config("tavily", 1, "网页搜索", true,
                "https://mcp.tavily.com.evil.test/mcp", "2025-06-18", "BEARER", "sealed", List.of());
        assertFalse(policy.configured(lookalike, "tavily_search"));
    }
}
