package com.yt.ai.domain.as2.service;

import java.net.InetAddress;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * 入站异步 MDN 回调地址（Receipt-Delivery-Option）白名单校验策略。
 *
 * <p>防 SSRF 强制规则：绝不无条件向报文请求头指定的任意 URL 发起回推；必须在交易伙伴策略显式配置的
 * {@code allowedAsyncMdnUrls} 白名单内且通过协议/主机边界检查，否则一律拒绝。
 */
public final class As2CallbackUrlPolicy {

    private As2CallbackUrlPolicy() {}

    public static URI validateAllowedCallback(String rawUrl, List<String> allowedAsyncMdnUrls) {
        URI target = parseSafeHttpUri(rawUrl, "Receipt-Delivery-Option");
        rejectMetadataOrAnyAddress(target.getHost());
        if (allowedAsyncMdnUrls == null || allowedAsyncMdnUrls.isEmpty()) {
            throw new SecurityException("伙伴未配置异步MDN回调白名单（allowedAsyncMdnUrls），拒绝入站异步MDN请求");
        }
        for (String rule : allowedAsyncMdnUrls) {
            if (rule == null || rule.isBlank()) {
                continue;
            }
            URI allowed = parseSafeHttpUri(rule, "异步MDN白名单地址");
            if (matchesOriginAndPathPrefix(target, allowed)) {
                return target;
            }
        }
        throw new SecurityException("Receipt-Delivery-Option 不在伙伴允许的异步MDN回调白名单内");
    }

    public static void validateAllowlistEntries(List<String> allowedAsyncMdnUrls) {
        if (allowedAsyncMdnUrls == null) {
            return;
        }
        if (allowedAsyncMdnUrls.size() > 32) {
            throw new IllegalArgumentException("异步MDN回调白名单最多支持32条");
        }
        for (String entry : allowedAsyncMdnUrls) {
            URI uri = parseSafeHttpUri(entry, "异步MDN回调白名单");
            rejectMetadataOrAnyAddress(uri.getHost());
        }
    }

    public static URI parseSafeHttpUri(String raw, String label) {
        if (raw == null || raw.isBlank() || raw.length() > 512) {
            throw new IllegalArgumentException(label + " 不能为空且长度不超过512字符");
        }
        URI uri;
        try {
            uri = URI.create(raw.trim());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(label + " URL 格式无效");
        }
        String scheme = Objects.toString(uri.getScheme(), "").toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new IllegalArgumentException(label + " 仅支持 http 或 https 协议");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new IllegalArgumentException(label + " 缺少有效主机名");
        }
        if (uri.getUserInfo() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException(label + " 禁止包含用户信息或片段（fragment）");
        }
        int port = uri.getPort();
        if (port == 0 || port > 65535) {
            throw new IllegalArgumentException(label + " 端口无效");
        }
        return uri;
    }

    private static boolean matchesOriginAndPathPrefix(URI target, URI allowed) {
        String targetScheme = target.getScheme().toLowerCase(Locale.ROOT);
        String allowedScheme = allowed.getScheme().toLowerCase(Locale.ROOT);
        if (!targetScheme.equals(allowedScheme)) {
            return false;
        }
        if (!normalizeHost(target.getHost()).equals(normalizeHost(allowed.getHost()))) {
            return false;
        }
        if (effectivePort(target) != effectivePort(allowed)) {
            return false;
        }
        String allowedPath = normalizePath(allowed.getRawPath());
        String targetPath = normalizePath(target.getRawPath());
        if ("/".equals(allowedPath)) {
            return true;
        }
        if (targetPath.equals(allowedPath)) {
            return true;
        }
        String prefix = allowedPath.endsWith("/") ? allowedPath : allowedPath + "/";
        return targetPath.startsWith(prefix);
    }

    private static String normalizeHost(String host) {
        String h = host.trim().toLowerCase(Locale.ROOT);
        if (h.startsWith("[") && h.endsWith("]")) {
            return h.substring(1, h.length() - 1);
        }
        return h;
    }

    private static int effectivePort(URI uri) {
        if (uri.getPort() > 0) {
            return uri.getPort();
        }
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    private static String normalizePath(String path) {
        if (path == null || path.isEmpty()) {
            return "/";
        }
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.contains("..") || lower.contains("%2e") || lower.contains("\\")) {
            throw new SecurityException("异步MDN回调路径包含非法跳转字符");
        }
        return path;
    }

    private static void rejectMetadataOrAnyAddress(String host) {
        String clean = normalizeHost(host);
        if ("0.0.0.0".equals(clean) || "::".equals(clean) || "169.254.169.254".equals(clean)
                || "metadata.google.internal".equals(clean)) {
            throw new SecurityException("禁止将云元数据或通配地址作为异步MDN回调目标");
        }
        // Reject non-canonical numeric IPv4 literals (decimal / octal / hex)
        if (clean.matches("[0-9]+") || clean.matches("0[xX][0-9a-fA-F]+")) {
            throw new SecurityException("禁止使用非标准数字IP作为异步MDN回调目标");
        }
        boolean literalIp = clean.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}") || clean.contains(":");
        try {
            InetAddress[] resolved = InetAddress.getAllByName(clean);
            for (InetAddress addr : resolved) {
                if (addr.isAnyLocalAddress() || addr.isLinkLocalAddress() || addr.isMulticastAddress()) {
                    throw new SecurityException("禁止将链路本地或组播地址作为异步MDN回调目标");
                }
                byte[] raw = addr.getAddress();
                byte[] b = com.yt.ai.domain.security.OutboundUrlGuard.unwrapIpv4Bytes(addr, raw);
                if (b.length == 4) {
                    int b0 = b[0] & 0xFF;
                    int b1 = b[1] & 0xFF;
                    if (b0 == 0 || (b0 == 169 && b1 == 254) || (b0 == 100 && (b1 & 0xC0) == 64)) {
                        throw new SecurityException("禁止将保留/云元数据/CGNAT网段作为异步MDN回调目标");
                    }
                    if (!literalIp && (b0 == 127 || b0 == 10 || (b0 == 172 && b1 >= 16 && b1 <= 31) || (b0 == 192 && b1 == 168))) {
                        throw new SecurityException("域名解析命中环回或内网私网地址，拒绝异步MDN回调");
                    }
                } else if (b.length == 16 && (b[0] & 0xFE) == 0xFC) {
                    throw new SecurityException("禁止将IPv6 ULA私网/云元数据地址(fc00::/7)作为异步MDN回调目标");
                }
                if (!literalIp && (addr.isLoopbackAddress() || addr.isSiteLocalAddress())) {
                    throw new SecurityException("域名解析命中环回或内网私网地址，拒绝异步MDN回调");
                }
            }
        } catch (SecurityException se) {
            throw se;
        } catch (Exception ignored) {
            if (literalIp) {
                throw new SecurityException("无法解析IP回调目标");
            }
        }
    }
}
