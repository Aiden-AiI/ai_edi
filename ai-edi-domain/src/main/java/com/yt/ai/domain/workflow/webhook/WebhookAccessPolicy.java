package com.yt.ai.domain.workflow.webhook;

import java.net.InetAddress;
import java.net.URI;
import java.util.List;
import java.util.Objects;

/** Numeric IP/CIDR only: access checks never perform hostname resolution. */
public final class WebhookAccessPolicy {
    private WebhookAccessPolicy() {}
    public static List<String> validateIps(List<String> entries) {
        if (entries == null) return List.of();
        if (entries.stream().anyMatch(Objects::isNull)) throw new IllegalArgumentException("IP白名单不可包含空值");
        if (entries.size() > 100) throw new IllegalArgumentException("IP白名单最多100条");
        return entries.stream().map(String::trim).filter(s -> !s.isEmpty()).distinct().peek(WebhookAccessPolicy::network).toList();
    }
    public static String baseUrl(String value) {
        if (value == null || value.isBlank()) return "";
        String normalized = value.trim().replaceAll("/+$", "");
        try {
            var uri = URI.create(normalized);
            if (normalized.length() > 500 || !List.of("http", "https").contains(uri.getScheme()) || uri.getHost() == null
                || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null)
                throw new IllegalArgumentException();
            return normalized;
        } catch (RuntimeException e) { throw new IllegalArgumentException("访问地址须为完整HTTP/HTTPS地址，可包含代理路径前缀，不可包含账号、查询或片段"); }
    }
    public static boolean allowed(String client, List<String> rules) {
        byte[] address;
        try { address = address(client); }
        catch (IllegalArgumentException e) { return false; }
        for (String rule : rules) {
            var network = network(rule);
            if (network.address.length != address.length) continue;
            boolean matches = true;
            for (int i = 0; i < address.length; i++) {
                int bits = Math.min(8, Math.max(0, network.bits - i * 8));
                int mask = (0xff << (8 - bits)) & 0xff;
                if ((address[i] & mask) != (network.address[i] & mask)) { matches = false; break; }
            }
            if (matches) return true;
        }
        return false;
    }
    public static String clientIp(String remote, String forwardedFor, List<String> trustedProxies) {
        if (trustedProxies.isEmpty() || !allowed(remote, trustedProxies) || forwardedFor == null || forwardedFor.isBlank()) return remote;
        if (forwardedFor.length() > 4096) throw new IllegalArgumentException("代理IP头过长");
        String[] chain = forwardedFor.split(",", -1);
        if (chain.length > 32) throw new IllegalArgumentException("代理IP链过长");
        String client = remote;
        for (int i = chain.length - 1; i >= 0 && allowed(client, trustedProxies); i--) {
            client = chain[i].trim();
            address(client);
        }
        return client;
    }
    private record Network(byte[] address, int bits) {}
    private static Network network(String value) {
        try {
            String[] parts = value.split("/", -1);
            if (parts.length > 2) throw new IllegalArgumentException();
            byte[] ip = address(parts[0]);
            int bits = parts.length == 2 ? Integer.parseInt(parts[1]) : ip.length * 8;
            if (bits < 0 || bits > ip.length * 8) throw new IllegalArgumentException();
            return new Network(ip, bits);
        } catch (RuntimeException e) { throw new IllegalArgumentException("IP或CIDR格式错误：" + value); }
    }
    private static byte[] address(String value) {
        if (value == null || value.length() > 45) throw new IllegalArgumentException("IP地址无效");
        if (value.contains(":")) {
            if (!value.matches("[0-9a-fA-F:.]+")) throw new IllegalArgumentException("IP地址无效");
        } else {
            if (!value.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")) throw new IllegalArgumentException("IP地址无效");
            for (String part : value.split("\\.")) if (Integer.parseInt(part) > 255) throw new IllegalArgumentException("IP地址无效");
        }
        try { return InetAddress.getByName(value).getAddress(); }
        catch (Exception e) { throw new IllegalArgumentException("IP地址无效"); }
    }
}
