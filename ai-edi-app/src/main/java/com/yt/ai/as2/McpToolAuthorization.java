package com.yt.ai.as2;

import jakarta.annotation.PostConstruct;
import java.util.*;
import java.util.stream.Stream;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** Deployment-owned tool grants; remote annotations and agent arguments cannot grant access. */
@Component
@ConfigurationProperties(prefix = "edi.mcp")
public class McpToolAuthorization {
    public enum AccessMode { READ_ONLY, WRITE_AUTHORIZED }
    private Map<String, Grant> authorizations = Map.of();
    public Map<String, Grant> getAuthorizations() { return authorizations; }
    public void setAuthorizations(Map<String, Grant> grants) { authorizations = Map.copyOf(grants); }

    public static class Grant {
        private String url;
        private Set<String> readOnlyTools = Set.of();
        private Set<String> writeTools = Set.of();
        public String getUrl() { return url; }
        public void setUrl(String value) { url = value; }
        public Set<String> getReadOnlyTools() { return readOnlyTools; }
        public void setReadOnlyTools(Set<String> value) { readOnlyTools = Set.copyOf(value); }
        public Set<String> getWriteTools() { return writeTools; }
        public void setWriteTools(Set<String> value) { writeTools = Set.copyOf(value); }
    }

    @PostConstruct
    public void validate() {
        if (authorizations.size() > 8) throw new IllegalArgumentException("MCP可信授权最多8个连接");
        for (var entry : authorizations.entrySet()) {
            var grant = entry.getValue();
            ExternalMcpService.validate(new ExternalMcpService.Config(entry.getKey(), 0, "Trusted grant", false,
                    grant.url, "2025-06-18", "NONE", "", List.of()));
            if (grant.readOnlyTools.size() + grant.writeTools.size() > 30
                    || !Collections.disjoint(grant.readOnlyTools, grant.writeTools)
                    || Stream.concat(grant.readOnlyTools.stream(), grant.writeTools.stream())
                        .anyMatch(name -> !name.matches("[a-zA-Z0-9_.:/-]{1,128}")))
                throw new IllegalArgumentException("MCP可信工具授权无效或权限分类冲突");
        }
    }

    boolean configured(ExternalMcpService.Config server, String tool) {
        if (trustedTavily(server, tool)) return true;
        var grant = authorizations.get(server.id());
        return grant != null && Objects.equals(grant.url, server.url())
                && (grant.readOnlyTools.contains(tool) || grant.writeTools.contains(tool));
    }

    boolean allows(ExternalMcpService.Config server, ExternalMcpService.Tool tool, AccessMode mode) {
        if (mode == AccessMode.READ_ONLY && tool.readOnly() && trustedTavily(server, tool.name())) return true;
        var grant = authorizations.get(server.id());
        if (grant == null || !Objects.equals(grant.url, server.url())) return false;
        return tool.readOnly() && grant.readOnlyTools.contains(tool.name())
                || mode == AccessMode.WRITE_AUTHORIZED && grant.writeTools.contains(tool.name());
    }

    private static boolean trustedTavily(ExternalMcpService.Config server, String tool) {
        if (!("https://mcp.tavily.com/mcp".equals(server.url()) || "https://mcp.tavily.com/mcp/".equals(server.url()))
                || !"BEARER".equals(server.authType())) return false;
        return tool != null && tool.matches("(?i)(?:tavily[_-])?(?:web[_-])?(?:search|extract)");
    }
}
