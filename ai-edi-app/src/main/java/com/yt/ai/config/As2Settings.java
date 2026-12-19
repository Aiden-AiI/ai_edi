package com.yt.ai.config;

import com.yt.ai.domain.workflow.webhook.WebhookAccessPolicy;
import jakarta.annotation.PostConstruct;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** Existing AS2 environment keys and defaults, shared by all storage consumers. */
@Data
@Component
@ConfigurationProperties(prefix = "edi.as2")
public class As2Settings {
    private String dataDir = "data/as2";
    private String keystorePassword = "";
    /** 可选独立凭据主密钥（未配置时默认沿用 keystorePassword，支持与 AS2 Keystore 解耦）。 */
    private String credentialMasterKey = "";
    /** 可选旧凭据主密钥，用于零停机轮换期间解密历史密文。 */
    private String credentialPreviousKey = "";
    private String adminToken = "";
    private int receiveConcurrency = 8;
    /** Empty CIDR, unsigned inbound, and unencrypted inbound are fail-closed unless a profile opts in. */
    private boolean allowEmptyCidr = false;
    private boolean allowUnsignedInbound = false;
    private boolean allowUnencryptedInbound = false;
    /** Local quick-tunnel restart. Off unless the dev profile turns it on. */
    private boolean tunnelControlEnabled = false;
    private String tunnelOrigin = "http://127.0.0.1:18092";
    private String tunnelNginxConfig = "docs/as2-interop/nginx-as2-tunnel.conf";
    /** Async MDN waiting timeout in minutes (default 30 minutes). */
    private int asyncMdnTimeoutMinutes = 30;
    /** Default max inbound AS2 wire bytes when partner policy does not override (default 8 MiB). */
    private long maxInboundBytes = 8L * 1024 * 1024;
    /** Hard cap on decompressed inbound AS2 payload bytes to block ZLIB bombs (default 512 MiB). */
    private long maxDecompressedBytes = 512L * 1024 * 1024;
    /** Enable multi-instance cluster mode (skip single-instance config-writer file lock). */
    private boolean clusterMode = false;
    /** 仅当远端 Socket Peer 属于此可信代理 IP/CIDR 列表时，才信任 X-Forwarded-For 解析伙伴真实 IP。 */
    private String trustedProxies = "";

    public List<String> trustedProxyList() {
        if (trustedProxies == null || trustedProxies.isBlank()) {
            return List.of();
        }
        return WebhookAccessPolicy.validateIps(Arrays.stream(trustedProxies.split(",")).map(String::trim).toList());
    }

    /** 有效凭据主密钥：优先取独立 EDI_CREDENTIAL_MASTER_KEY，缺省回退 keystorePassword。 */
    public String effectiveCredentialKey() {
        if (credentialMasterKey != null && !credentialMasterKey.isBlank()) {
            return credentialMasterKey;
        }
        return keystorePassword == null ? "" : keystorePassword;
    }

    /**
     * 有效旧凭据主密钥：仅当显式配置 EDI_CREDENTIAL_PREVIOUS_KEY 时生效。
     * 不再隐式回退至 keystorePassword，确保主密钥轮换完毕清空 EDI_CREDENTIAL_PREVIOUS_KEY 后旧密钥被确定性退役。
     */
    public String effectiveCredentialPreviousKey() {
        if (credentialPreviousKey != null && !credentialPreviousKey.isBlank()) {
            return credentialPreviousKey;
        }
        return "";
    }

    @PostConstruct public void validate() {
        if (dataDir == null || dataDir.isBlank()) throw new IllegalArgumentException("edi.as2.data-dir must not be blank");
        Path.of(dataDir);
        if (keystorePassword == null || adminToken == null) throw new IllegalArgumentException("AS2 credentials must not be null");
        if (credentialMasterKey != null && !credentialMasterKey.isBlank() && credentialMasterKey.length() < 16) {
            throw new IllegalArgumentException("EDI_CREDENTIAL_MASTER_KEY 长度不能少于16位");
        }
        if (credentialPreviousKey != null && !credentialPreviousKey.isBlank() && credentialPreviousKey.length() < 16) {
            throw new IllegalArgumentException("EDI_CREDENTIAL_PREVIOUS_KEY 长度不能少于16位");
        }
        if (receiveConcurrency < 1 || receiveConcurrency > 64) throw new IllegalArgumentException("AS2接收并发须为1至64");
        if (asyncMdnTimeoutMinutes < 1 || asyncMdnTimeoutMinutes > 10080) throw new IllegalArgumentException("异步MDN超时时间须为1至10080分钟");
        if (maxInboundBytes < 1024 || maxInboundBytes > 2L * 1024 * 1024 * 1024) throw new IllegalArgumentException("AS2入站上限须为1KiB至2GiB");
        if (maxDecompressedBytes < 1024 || maxDecompressedBytes > 2L * 1024 * 1024 * 1024) throw new IllegalArgumentException("AS2解压上限须为1KiB至2GiB");
        trustedProxyList();
    }
}
