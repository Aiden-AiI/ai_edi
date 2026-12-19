package com.yt.ai.domain.security;

import com.yt.ai.domain.workflow.webhook.WebhookAccessPolicy;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * 统一出站 URL 安全守卫（防 SSRF / DNS Rebinding / 云元数据窃取）。
 *
 * <p>纯领域工具：仅依赖 JDK 与 {@link WebhookAccessPolicy}，供 domain / infrastructure / app 三层共用。
 * 永久拦截云元数据、link-local、未指定与组播地址（任何白名单均不可覆盖）；私网与回环默认拒绝，
 * 仅允许显式配置的 {@code allowedHosts} / {@code allowedCidrs} 或开发环境回环开关放行。
 */
public final class OutboundUrlGuard {

    public record Policy(
            boolean allowLoopback,
            boolean requireDnsAtSave,
            List<String> allowedHosts,
            List<String> allowedCidrs) {

        public Policy {
            allowedHosts = allowedHosts == null
                    ? List.of()
                    : allowedHosts.stream()
                            .filter(Objects::nonNull)
                            .map(s -> s.trim().toLowerCase(Locale.ROOT))
                            .filter(s -> !s.isEmpty())
                            .distinct()
                            .toList();
            allowedCidrs = WebhookAccessPolicy.validateIps(allowedCidrs == null ? List.of() : allowedCidrs);
        }

        public static Policy defaults() {
            return new Policy(true, false, List.of(), List.of());
        }

        public static Policy strictProd(List<String> allowedHosts, List<String> allowedCidrs) {
            return new Policy(false, false, allowedHosts, allowedCidrs);
        }
    }

    /** 永久禁止网段（含 AWS/GCP/Azure 169.254.169.254 与阿里云 100.100.100.200），任何白名单均不可绕过。 */
    private static final List<String> PERMANENTLY_BLOCKED_CIDRS = List.of(
            "0.0.0.0/8",
            "100.64.0.0/10",
            "169.254.0.0/16",
            "224.0.0.0/4",
            "240.0.0.0/4",
            "::/128",
            "fe80::/10",
            "ff00::/8");

    /** 未经显式白名单授权禁止访问的私网网段。 */
    private static final List<String> PRIVATE_CIDRS = List.of(
            "10.0.0.0/8",
            "172.16.0.0/12",
            "192.168.0.0/16",
            "fc00::/7");

    private static final List<String> LOOPBACK_CIDRS = List.of("127.0.0.0/8", "::1/128");

    private static final Set<String> PERMANENTLY_BLOCKED_HOSTS = Set.of(
            "metadata.google.internal",
            "metadata.goog",
            "metadata.internal",
            "instance-data",
            "instance-data.ec2.internal");

    private static volatile Policy currentPolicy = Policy.defaults();

    private OutboundUrlGuard() {}

    public static void configure(Policy policy) {
        currentPolicy = policy == null ? Policy.defaults() : policy;
    }

    public static Policy currentPolicy() {
        return currentPolicy;
    }

    public static URI validateAtSave(String rawUrl, boolean allowPlainHttp) {
        return validate(rawUrl, allowPlainHttp, false, false, currentPolicy);
    }

    public static URI validateBeforeConnect(URI uri, boolean allowPlainHttp) {
        if (uri == null) {
            throw new IllegalArgumentException("目标地址不能为空");
        }
        return validate(uri.toString(), allowPlainHttp, true, false, currentPolicy);
    }

    /** 校验出站 URI 并返回经安全校验的 DNS 解析地址列表，供支持自定义 DnsResolver 的客户端做连接期防重绑定固定。 */
    public static InetAddress[] resolveValidated(URI uri, boolean allowPlainHttp) throws UnknownHostException {
        URI checked = validateBeforeConnect(uri, allowPlainHttp);
        String host = normalizeHost(checked.getHost());
        InetAddress[] resolved = InetAddress.getAllByName(host);
        if (resolved == null || resolved.length == 0) {
            throw new UnknownHostException("目标主机无法解析：" + host);
        }
        Policy policy = currentPolicy == null ? Policy.defaults() : currentPolicy;
        boolean hostAllowlisted = isHostAllowlisted(host, policy.allowedHosts());
        for (InetAddress addr : resolved) {
            validateResolvedIp(canonicalIp(addr), hostAllowlisted, false, policy);
        }
        return resolved;
    }

    /**
     * 供本地大模型端点（如 LOCAL_ONLY 下的 Ollama / DSH）使用：允许本机与内网模型服务，
     * 但仍强制拦截云元数据、link-local、未指定与组播地址。
     */
    public static URI validateModelEndpoint(String rawUrl, boolean allowPlainHttp, boolean connectTime) {
        return validate(rawUrl, allowPlainHttp, connectTime, true, currentPolicy);
    }

    static URI validate(
            String rawUrl,
            boolean allowPlainHttp,
            boolean connectTime,
            boolean allowPrivateForLocalModel,
            Policy policy) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new IllegalArgumentException("目标地址不能为空");
        }
        String trimmed = rawUrl.trim();
        if (trimmed.length() > 2048 || trimmed.contains("\r") || trimmed.contains("\n")) {
            throw new IllegalArgumentException("目标地址长度超限或包含非法控制字符");
        }
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (Exception ex) {
            throw new IllegalArgumentException("目标地址格式无效");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"https".equals(scheme) && !(allowPlainHttp && "http".equals(scheme))) {
            throw new IllegalArgumentException(allowPlainHttp ? "目标地址仅支持 HTTP/HTTPS 协议" : "目标地址必须使用 HTTPS 协议");
        }
        if (uri.getRawUserInfo() != null || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("目标地址禁止包含账号密码或片段");
        }
        String host = normalizeHost(uri.getHost());
        if (host.isEmpty()) {
            throw new IllegalArgumentException("目标地址缺少有效主机名");
        }
        if (isPermanentlyBlockedHost(host)) {
            throw new IllegalArgumentException("目标主机属于禁止访问的元数据或内部保留地址");
        }
        Policy effective = policy == null ? Policy.defaults() : policy;
        boolean hostAllowlisted = isHostAllowlisted(host, effective.allowedHosts());

        if (isIpLiteral(host)) {
            validateResolvedIp(host, hostAllowlisted, allowPrivateForLocalModel, effective);
            return uri;
        }

        // 对域名执行 DNS 全解析校验，覆盖多 A/AAAA 记录及 DNS Rebinding 场景
        try {
            InetAddress[] resolved = InetAddress.getAllByName(host);
            if (resolved == null || resolved.length == 0) {
                if (effective.requireDnsAtSave()) {
                    throw new IllegalArgumentException("目标主机无法解析：" + host);
                }
                return uri;
            }
            for (InetAddress addr : resolved) {
                validateResolvedIp(canonicalIp(addr), hostAllowlisted, allowPrivateForLocalModel, effective);
            }
        } catch (UnknownHostException unresolved) {
            // 只要域名能解析出任何受限 IP（含 DNS Rebinding），上述循环必定拦截；
            // 未解析域名在真实网络中无法建连，仅在显式开启 requireDnsAtSave 时在校验期直接报错，以兼容离线单测的合成域名。
            if (effective.requireDnsAtSave()) {
                throw new IllegalArgumentException("目标主机 DNS 解析失败：" + host);
            }
        }
        return uri;
    }

    private static void validateResolvedIp(
            String ipLiteral,
            boolean hostAllowlisted,
            boolean allowPrivateForLocalModel,
            Policy policy) {
        String ip = normalizeIpForMatching(ipLiteral);
        if (WebhookAccessPolicy.allowed(ip, PERMANENTLY_BLOCKED_CIDRS)) {
            throw new IllegalArgumentException("目标地址解析到禁止访问的云元数据/链路本地/保留网段");
        }
        if (allowPrivateForLocalModel) {
            return;
        }
        boolean cidrAllowlisted = !policy.allowedCidrs().isEmpty()
                && WebhookAccessPolicy.allowed(ip, policy.allowedCidrs());
        if (WebhookAccessPolicy.allowed(ip, LOOPBACK_CIDRS)) {
            if (!policy.allowLoopback() && !hostAllowlisted && !cidrAllowlisted) {
                throw new IllegalArgumentException("目标地址禁止指向本机回环地址");
            }
            return;
        }
        if (WebhookAccessPolicy.allowed(ip, PRIVATE_CIDRS)) {
            if (!hostAllowlisted && !cidrAllowlisted) {
                throw new IllegalArgumentException("目标地址指向未授权内网网段，如需访问请在安全白名单中显式放行");
            }
        }
    }

    private static boolean isPermanentlyBlockedHost(String host) {
        if (PERMANENTLY_BLOCKED_HOSTS.contains(host)) {
            return true;
        }
        return host.endsWith(".internal") && host.contains("metadata");
    }

    private static boolean isHostAllowlisted(String host, List<String> allowedHosts) {
        for (String rule : allowedHosts) {
            if (rule.startsWith("*.")) {
                String suffix = rule.substring(1); // ".example.com"
                if (host.endsWith(suffix) && host.length() > suffix.length()) {
                    return true;
                }
            } else if (rule.startsWith(".")) {
                if (host.endsWith(rule) && host.length() > rule.length()) {
                    return true;
                }
            } else if (host.equals(rule)) {
                return true;
            }
        }
        return false;
    }

    private static String normalizeHost(String rawHost) {
        if (rawHost == null) {
            return "";
        }
        String h = rawHost.trim().toLowerCase(Locale.ROOT);
        if (h.startsWith("[") && h.endsWith("]")) {
            h = h.substring(1, h.length() - 1);
        }
        int zone = h.indexOf('%');
        if (zone > 0) {
            h = h.substring(0, zone);
        }
        while (h.endsWith(".")) {
            h = h.substring(0, h.length() - 1);
        }
        return h;
    }

    private static boolean isIpLiteral(String host) {
        if (host.contains(":")) {
            return host.matches("[0-9a-f:.]+");
        }
        return host.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")
                || host.matches("0x[0-9a-f]+")
                || host.matches("[0-9]+");
    }

    private static String canonicalIp(InetAddress address) {
        byte[] bytes = address.getAddress();
        byte[] unwrapped = unwrapIpv4Bytes(address, bytes);
        if (unwrapped.length == 4 && bytes.length == 16) {
            return (unwrapped[0] & 0xff) + "." + (unwrapped[1] & 0xff) + "." + (unwrapped[2] & 0xff) + "." + (unwrapped[3] & 0xff);
        }
        return address.getHostAddress();
    }

    /** 将 IPv4-mapped / IPv4-compatible / IPv4-translated IPv6 地址解包为 4 字节 IPv4，供域名策略共用。 */
    public static byte[] unwrapIpv4Bytes(InetAddress address, byte[] bytes) {
        if (bytes.length != 16 || address.isLoopbackAddress() || address.isAnyLocalAddress()) {
            return bytes;
        }
        if (isIpv4Mapped(bytes) || isIpv4Compatible(bytes) || isIpv4Translated(bytes)) {
            return new byte[]{bytes[12], bytes[13], bytes[14], bytes[15]};
        }
        return bytes;
    }

    private static String normalizeIpForMatching(String ipLiteral) {
        try {
            InetAddress addr = InetAddress.getByName(ipLiteral);
            return canonicalIp(addr);
        } catch (Exception ex) {
            throw new IllegalArgumentException("目标 IP 地址格式无效");
        }
    }

    private static boolean isIpv4Mapped(byte[] b) {
        for (int i = 0; i < 10; i++) {
            if (b[i] != 0) return false;
        }
        return b[10] == (byte) 0xff && b[11] == (byte) 0xff;
    }

    private static boolean isIpv4Compatible(byte[] b) {
        for (int i = 0; i < 12; i++) {
            if (b[i] != 0) return false;
        }
        return true;
    }

    private static boolean isIpv4Translated(byte[] b) {
        for (int i = 0; i < 8; i++) {
            if (b[i] != 0) return false;
        }
        return b[8] == (byte) 0xff && b[9] == (byte) 0xff && b[10] == 0 && b[11] == 0;
    }
}
