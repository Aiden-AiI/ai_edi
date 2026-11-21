package com.yt.ai.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 公司 OA（统一身份）账号密码登录。
 *
 * <p>契约（**已用测试环境真实账号实测通过**）：
 * <ul>
 *   <li>{@code POST {base}/oa/signin/check} body {@code {"account","loginpw","xtoken":""}}
 *       其中 {@code loginpw = md5(cryptKey + password + cryptKey)} → {@code datas.sign}（JWT）与 {@code datas.user}</li>
 *   <li>{@code POST {base}/oa/api/core/signin/recheck} header {@code signature: <JWT>} → {@code datas.user}</li>
 * </ul>
 * 实测细节：字段名是 {@code loginpw} 而非 {@code password}（写成 password 会返回 code 1001）；
 * 显示名在 {@code user.nick}（如"徐凌"）而非 {@code name}；无令牌复核返回 code 9999。
 * 注意 {@code loginpw} 只是静态盐 MD5，属于 OA 侧既有约定，安全性等同于明文口令，因此本类
 * 绝不记录或回显该值。
 * OA 一律返回 HTTP 200，鉴权失败是业务码 {@code 9999}，因此不能只看状态码。
 *
 * <p><b>绝不自动重试</b>：OA 连续 5 次密码错误会锁定账号，重试会把用户锁死。
 */
public class OaAuthClient implements OaIdentityProvider {

    private static final Logger log = LoggerFactory.getLogger(OaAuthClient.class);

    /** OA 的鉴权失败业务码（9999），仅用于日志辨识。 */
    private static final String OA_UNAUTHORIZED = "9999";

    private final HttpClient http;
    private final ObjectMapper json;
    private final String baseUrl;
    /** OA 约定的口令加盐值；默认值来自 OA 既有前端实现，可通过配置覆盖。 */
    public static final String DEFAULT_CRYPT_KEY = "%^&*f1l5ds%3#cx";

    /** 供测试断言：不得把明文口令放进请求体。 */
    static String loginpw(String cryptKey, String password) {
        try {
            byte[] digest = MessageDigest.getInstance("MD5")
                    .digest((cryptKey + password + cryptKey).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception unavailable) {
            throw new IllegalStateException("MD5 不可用", unavailable);
        }
    }

    private final Duration readTimeout;
    private final boolean recheckEnabled;
    private final String cryptKey;

    public OaAuthClient(ObjectMapper json, String baseUrl, int connectTimeoutMs, int readTimeoutMs,
                        boolean recheckEnabled, String cryptKey) {
        this(json, HttpClient.newBuilder().connectTimeout(Duration.ofMillis(connectTimeoutMs)).build(),
                baseUrl, readTimeoutMs, recheckEnabled, cryptKey);
    }

    public OaAuthClient(ObjectMapper json, String baseUrl, int connectTimeoutMs, int readTimeoutMs, boolean recheckEnabled) {
        this(json, baseUrl, connectTimeoutMs, readTimeoutMs, recheckEnabled, DEFAULT_CRYPT_KEY);
    }

    public OaAuthClient(ObjectMapper json, HttpClient http, String baseUrl, int readTimeoutMs,
                        boolean recheckEnabled, String cryptKey) {
        this.json = json;
        this.http = http;
        this.baseUrl = baseUrl == null ? "" : baseUrl.replaceAll("/+$", "");
        this.readTimeout = Duration.ofMillis(readTimeoutMs);
        this.recheckEnabled = recheckEnabled;
        this.cryptKey = cryptKey == null || cryptKey.isBlank() ? DEFAULT_CRYPT_KEY : cryptKey;
    }

    /** 登录成功后的身份。signature 仅在内部用于复核，不返回前端。 */
    public record Identity(String account, String displayName) {}

    /** OA 明确拒绝了这次登录（账号/密码错误、账号锁定等）。 */
    public static class OaRejectedException extends RuntimeException {
        public OaRejectedException(String message) { super(message); }
    }

    /** 网络不可达、超时、协议异常——**不是**密码错，必须与用户输错区分。 */
    public static class OaUnavailableException extends RuntimeException {
        public OaUnavailableException(String message, Throwable cause) { super(message, cause); }
        public OaUnavailableException(String message) { super(message); }
    }

    @Override
    public Identity signIn(String account, String password) {
        ObjectNode payload = json.createObjectNode();
        payload.put("account", account);
        payload.put("loginpw", loginpw(cryptKey, password));
        payload.put("xtoken", "");

        JsonNode signed = post("/oa/signin/check", payload, null, "登录");
        return verifiedIdentity(signed);
    }

    @Override
    public String dingTalkClientId() {
        JsonNode result = post("/oa/signin/ddclientid", null, null, "获取钉钉配置");
        requireOk(result, "获取钉钉配置", false);
        String clientId = text(result.path("datas").path("client_id"));
        if (clientId.isBlank()) throw new OaUnavailableException("OA 未返回钉钉 Client ID");
        return clientId;
    }

    @Override
    public Identity signInWithDingTalk(String authCode) {
        ObjectNode payload = json.createObjectNode();
        payload.put("auth_code", authCode);
        return verifiedIdentity(post("/oa/signin/ddauth", payload, null, "钉钉登录"));
    }

    private Identity verifiedIdentity(JsonNode signed) {
        requireOk(signed, "登录", true);
        String signature = text(signed.path("datas").path("sign"));
        if (signature.isBlank()) throw new OaUnavailableException("OA 未返回登录签名");

        JsonNode user = signed.path("datas").path("user");
        if (recheckEnabled) {
            JsonNode rechecked = post("/oa/api/core/signin/recheck", null, signature, "复核");
            // 复核失败只可能是签名/契约问题，不是用户输错密码，因此按"服务不可用"处理。
            requireOk(rechecked, "复核", false);
            JsonNode authoritative = rechecked.path("datas").path("user");
            if (authoritative.isObject() && !authoritative.isEmpty()) user = authoritative;
        }
        Identity identity = identityOf(user);
        if (identity.account().isBlank())
            throw new OaUnavailableException("OA 返回的用户信息缺少账号");
        log.info("Admin OA sign-in succeeded account={}", identity.account());
        return identity;
    }

    private JsonNode post(String path, JsonNode body, String signature, String stage) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(readTimeout)
                .header("Accept", "application/json, text/plain, */*")
                .POST(body == null
                        ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body.toString()));
        if (body != null) builder.header("Content-Type", "application/json");
        if (signature != null && !signature.isBlank()) builder.header("signature", signature);

        HttpResponse<String> response;
        try {
            response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new OaUnavailableException("OA " + stage + "被中断", interrupted);
        } catch (Exception failure) {
            throw new OaUnavailableException("OA " + stage + "请求失败", failure);
        }
        if (response.statusCode() / 100 != 2)
            throw new OaUnavailableException("OA " + stage + "返回 HTTP " + response.statusCode());
        try {
            return json.readTree(response.body());
        } catch (Exception malformed) {
            throw new OaUnavailableException("OA " + stage + "响应无法解析", malformed);
        }
    }

    /**
     * 业务码校验：OA 恒返回 HTTP 200，只有 code==0 才算成功。
     *
     * @param userFacing true 表示这次调用是用户可直接纠正的（账号/密码错误）；
     *                   false 表示内部环节（复核），失败应按服务不可用处理。
     */
    private void requireOk(JsonNode body, String stage, boolean userFacing) {
        String code = text(body.path("code"));
        if ("0".equals(code)) return;
        String message = text(body.path("msg"));
        if (message.isBlank()) message = "OA " + stage + "失败";
        if (userFacing) throw new OaRejectedException(message);
        throw new OaUnavailableException("OA " + stage + "未通过: " + message);
    }

    private static Identity identityOf(JsonNode user) {
        String account = firstText(user, "account", "oaId", "userId", "id", "userName");
        String display = firstText(user, "nick", "name", "realName", "userName", "english", "account");
        return new Identity(account, display.isBlank() ? account : display);
    }

    private static String firstText(JsonNode node, String... fields) {
        for (String field : fields) {
            String value = text(node.path(field));
            if (!value.isBlank()) return value;
        }
        return "";
    }

    private static String text(JsonNode node) {
        return node == null || node.isMissingNode() || node.isNull() ? "" : node.asText("").trim();
    }
}
