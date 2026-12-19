package com.yt.ai.infrastructure.transport.as2;

import com.helger.base.io.stream.CountingInputStream;
import com.helger.base.io.stream.StreamHelper;
import com.helger.http.EHttpMethod;
import com.helger.http.header.HttpHeaderMap;
import com.helger.mail.cte.EContentTransferEncoding;
import com.helger.phase2.exception.AS2Exception;
import com.helger.phase2.util.AS2IOHelper;
import com.helger.phase2.util.AS2ResourceHelper;
import com.helger.phase2.util.dump.IHTTPOutgoingDumper;
import com.helger.phase2.util.http.AS2HttpClient;
import com.yt.ai.domain.security.OutboundUrlGuard;
import jakarta.mail.MessagingException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MalformedURLException;
import java.net.Proxy;
import java.net.URI;
import java.net.URL;
import java.net.UnknownHostException;
import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.SSLContext;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.DefaultSchemePortResolver;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.impl.routing.DefaultProxyRoutePlanner;
import org.apache.hc.client5.http.routing.HttpRoutePlanner;
import org.apache.hc.client5.http.ssl.DefaultClientTlsStrategy;
import org.apache.hc.core5.http.ClassicHttpRequest;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.http.io.entity.AbstractHttpEntity;
import org.apache.hc.core5.http.io.support.ClassicRequestBuilder;
import org.apache.hc.core5.util.Timeout;

/**
 * 禁用 HTTP 3xx 自动重定向并在连接层强制执行 {@link OutboundUrlGuard} DNS 解析校验的 AS2 HTTP 客户端。
 *
 * <p>默认 {@code phase2-lib} {@link AS2HttpClient} 使用的 Apache HttpClient 5 会自动跟随 302/307/308 重定向，
 * 存在 SSRF 绕过风险；本实现彻底禁用重定向并在 TCP 建连前完成 DNS 安全校验与固定。
 */
public final class HardenedAs2HttpClient extends AS2HttpClient {

    private final ClassicRequestBuilder requestBuilder;
    private final CloseableHttpClient httpClient;
    private ClassicHttpResponse httpResponse;

    public HardenedAs2HttpClient(
            String url,
            Timeout connectTimeout,
            Timeout responseTimeout,
            EHttpMethod method,
            Proxy proxy,
            SSLContext sslContext,
            HostnameVerifier hostnameVerifier) {
        super(url, connectTimeout, responseTimeout, method, proxy, sslContext, hostnameVerifier);
        // 立即释放父类默认构造的 HttpClient，避免连接池句柄泄漏
        super.disconnect();

        URI parsed = OutboundUrlGuard.validateBeforeConnect(URI.create(url), true);
        String scheme = parsed.getScheme() == null ? "https" : parsed.getScheme();

        ConnectionConfig connConfig = ConnectionConfig.custom()
                .setConnectTimeout(connectTimeout)
                .build();
        DnsResolver validatedDns = new DnsResolver() {
            @Override
            public InetAddress[] resolve(String host) throws UnknownHostException {
                try {
                    return OutboundUrlGuard.resolveValidated(URI.create(scheme + "://" + formatHost(host)), true);
                } catch (IllegalArgumentException rejected) {
                    UnknownHostException uhe = new UnknownHostException("出站目标地址被安全策略拦截：" + rejected.getMessage());
                    uhe.initCause(rejected);
                    throw uhe;
                }
            }

            @Override
            public String resolveCanonicalHostname(String host) throws UnknownHostException {
                InetAddress[] resolved = resolve(host);
                return resolved.length == 0 ? host : resolved[0].getCanonicalHostName();
            }
        };

        PoolingHttpClientConnectionManagerBuilder cmBuilder = PoolingHttpClientConnectionManagerBuilder.create()
                .setDefaultConnectionConfig(connConfig)
                .setDnsResolver(validatedDns);
        if (sslContext != null) {
            cmBuilder.setTlsSocketStrategy(new DefaultClientTlsStrategy(sslContext, hostnameVerifier));
        }

        HttpRoutePlanner routePlanner = null;
        if (proxy != null && proxy.address() instanceof InetSocketAddress isa && isa.getAddress() != null) {
            routePlanner = new DefaultProxyRoutePlanner(
                    new HttpHost(isa.getAddress(), isa.getPort()),
                    DefaultSchemePortResolver.INSTANCE);
        }

        RequestConfig requestConfig = RequestConfig.custom()
                .setCookieSpec("strict")
                .setResponseTimeout(responseTimeout)
                .setRedirectsEnabled(false)
                .setCircularRedirectsAllowed(false)
                .build();

        HttpClientBuilder builder = HttpClientBuilder.create()
                .setDefaultRequestConfig(requestConfig)
                .disableRedirectHandling()
                .setConnectionManager(cmBuilder.build());
        if (routePlanner != null) {
            builder.setRoutePlanner(routePlanner);
        }
        this.httpClient = builder.build();
        this.requestBuilder = ClassicRequestBuilder.create(method.getName()).setUri(url);
    }

    private static String formatHost(String host) {
        if (host != null && host.contains(":") && !host.startsWith("[")) {
            return "[" + host + "]";
        }
        return host;
    }

    @Override
    public void setHttpHeader(String name, String value) {
        requestBuilder.setHeader(name, value);
    }

    @Override
    public URL getURL() throws AS2Exception {
        URI uri = requestBuilder.getUri();
        try {
            return uri.toURL();
        } catch (MalformedURLException ex) {
            throw new AS2Exception(ex.getCause() != null ? ex.getCause() : ex);
        }
    }

    @Override
    public long send(
            InputStream input,
            EContentTransferEncoding cte,
            IHTTPOutgoingDumper outgoingDumper,
            AS2ResourceHelper resourceHelper) throws IOException {
        try (CountingInputStream cis = new CountingInputStream(input)) {
            HttpEntity streamingEntity = new AbstractHttpEntity(
                    (org.apache.hc.core5.http.ContentType) null, cte != null ? cte.getID() : null) {
                @Override
                public void close() {}

                @Override
                public InputStream getContent() {
                    throw new UnsupportedOperationException();
                }

                @Override
                public long getContentLength() {
                    return -1L;
                }

                @Override
                public boolean isStreaming() {
                    return true;
                }

                @Override
                public void writeTo(OutputStream outStream) throws IOException {
                    try (OutputStream dumped = outgoingDumper != null ? outgoingDumper.getDumpOS(outStream) : outStream;
                            OutputStream encoded = cte != null
                                    ? AS2IOHelper.getContentTransferEncodingAwareOutputStream(dumped, cte.getID())
                                    : dumped) {
                        StreamHelper.copyByteStream()
                                .from(cis)
                                .closeFrom(true)
                                .to(encoded)
                                .closeTo(false)
                                .build();
                    } catch (MessagingException ex) {
                        throw new IllegalStateException("Failed to encode CTE " + cte, ex);
                    }
                }
            };
            HttpEntity repeatable = resourceHelper.createRepeatableHttpEntity(streamingEntity);
            requestBuilder.setEntity(repeatable);
            ClassicHttpRequest request = requestBuilder.build();
            this.httpResponse = httpClient.executeOpen(null, request, null);
            return cis.getBytesRead();
        }
    }

    @Override
    public InputStream getInputStream() throws AS2Exception, IOException {
        if (httpResponse == null) {
            throw new AS2Exception("No response as message was yet sent");
        }
        return httpResponse.getEntity().getContent();
    }

    @Override
    public int getResponseCode() throws AS2Exception {
        if (httpResponse == null) {
            throw new AS2Exception("No response as message was yet sent");
        }
        return httpResponse.getCode();
    }

    @Override
    public String getResponseMessage() throws AS2Exception {
        if (httpResponse == null) {
            throw new AS2Exception("No response as message was yet sent");
        }
        return httpResponse.getReasonPhrase();
    }

    @Override
    public HttpHeaderMap getResponseHeaderFields() throws AS2Exception {
        if (httpResponse == null) {
            throw new AS2Exception("No response as message was yet sent");
        }
        HttpHeaderMap map = new HttpHeaderMap();
        Header[] headers = httpResponse.getHeaders();
        if (headers != null) {
            for (Header header : headers) {
                map.addHeader(header.getName(), header.getValue());
            }
        }
        return map;
    }

    @Override
    public void disconnect() {
        try {
            if (httpResponse != null) {
                httpResponse.close();
            }
            if (httpClient != null) {
                httpClient.close();
            }
        } catch (Exception ignored) {
        }
    }
}
