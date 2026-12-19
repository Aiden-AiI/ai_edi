package com.yt.ai.infrastructure.transport.as2;

import com.helger.base.io.nonblocking.NonBlockingByteArrayOutputStream;
import com.helger.phase2.cert.PredefinedCertificateFactory;
import com.helger.phase2.client.AS2Client;
import com.helger.phase2.client.AS2ClientRequest;
import com.helger.phase2.client.AS2ClientResponse;
import com.helger.phase2.client.AS2ClientSettings;
import com.helger.phase2.crypto.BCCryptoHelper;
import com.helger.phase2.crypto.ECompressionType;
import com.helger.phase2.crypto.ECryptoAlgorithmCrypt;
import com.helger.phase2.crypto.ECryptoAlgorithmSign;
import com.helger.phase2.crypto.IMICMatchingHandler;
import com.helger.phase2.crypto.MIC;
import com.helger.phase2.disposition.AS2DispositionException;
import com.helger.phase2.disposition.DispositionType;
import com.helger.phase2.exception.AS2Exception;
import com.helger.phase2.message.AS2Message;
import com.helger.phase2.message.AS2MessageMDN;
import com.helger.phase2.message.IMessage;
import com.helger.phase2.message.IMessageMDN;
import com.helger.phase2.partner.AbstractPartnershipFactory;
import com.helger.phase2.partner.Partnership;
import com.helger.phase2.processor.DefaultMessageProcessor;
import com.helger.phase2.processor.module.AbstractProcessorModule;
import com.helger.phase2.processor.receiver.AS2ReceiverModule;
import com.helger.phase2.processor.receiver.net.AS2ReceiverHandler;
import com.helger.phase2.processor.sender.AS2SenderModule;
import com.helger.phase2.processor.sender.IProcessorSenderModule;
import com.helger.phase2.processor.storage.IProcessorStorageModule;
import com.helger.phase2.session.AS2Session;
import com.helger.phase2.util.AS2ResourceHelper;
import com.helger.phase2.util.dump.IHTTPIncomingDumper;
import com.helger.phase2.util.http.AS2HttpClient;
import com.helger.security.keystore.EKeyStoreType;
import com.yt.ai.types.enums.EdiEnum;
import jakarta.activation.DataHandler;
import jakarta.activation.FileDataSource;
import jakarta.mail.BodyPart;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetHeaders;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMultipart;
import jakarta.mail.util.ByteArrayDataSource;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import org.bouncycastle.mail.smime.SMIMESignedParser;
import org.bouncycastle.operator.bc.BcDigestCalculatorProvider;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.hc.core5.util.Timeout;
import org.bouncycastle.cms.jcajce.ZlibExpanderProvider;
import org.bouncycastle.mail.smime.SMIMECompressedParser;
import org.bouncycastle.mail.smime.SMIMEUtil;

/**
 * 支持同步/异步 MDN、流式大文件入站落盘与 ZLIB 解压炸弹拦截的 AS2 协议通道。
 *
 * <p>保留 {@link SynchronousAs2Channel} 原有 API 不变，供大文件流式接收与异步回执收发统一调用。
 */
public final class StreamingAs2Channel {

    public static final int MAX_MDN_WIRE_BYTES = 2 * 1024 * 1024;

    public record SelfKeyPair(PrivateKey privateKey, X509Certificate certificate) {}

    public record Settings(
            String selfId,
            String partnerId,
            PrivateKey selfKey,
            X509Certificate selfCertificate,
            X509Certificate partnerCertificate,
            List<X509Certificate> verifyCertificates,
            String signAlgorithm,
            String encryptAlgorithm,
            boolean compress,
            boolean compressBeforeSigning,
            boolean sendSigned,
            boolean sendEncrypted,
            boolean requireSigned,
            boolean requireEncrypted,
            EdiEnum.MdnMode mdnMode,
            boolean signedMdn,
            String asyncMdnCallbackUrl,
            int connectTimeoutMs,
            int responseTimeoutMs,
            long maxInboundBytes,
            long maxDecompressedBytes,
            String authorizationHeader,
            List<SelfKeyPair> fallbackSelfKeys) {
        public Settings {
            fallbackSelfKeys = fallbackSelfKeys == null ? List.of() : List.copyOf(fallbackSelfKeys);
        }

        public Settings(
                String selfId,
                String partnerId,
                PrivateKey selfKey,
                X509Certificate selfCertificate,
                X509Certificate partnerCertificate,
                List<X509Certificate> verifyCertificates,
                String signAlgorithm,
                String encryptAlgorithm,
                boolean compress,
                boolean compressBeforeSigning,
                boolean sendSigned,
                boolean sendEncrypted,
                boolean requireSigned,
                boolean requireEncrypted,
                EdiEnum.MdnMode mdnMode,
                boolean signedMdn,
                String asyncMdnCallbackUrl,
                int connectTimeoutMs,
                int responseTimeoutMs,
                long maxInboundBytes,
                long maxDecompressedBytes,
                String authorizationHeader) {
            this(selfId, partnerId, selfKey, selfCertificate, partnerCertificate, verifyCertificates,
                    signAlgorithm, encryptAlgorithm, compress, compressBeforeSigning, sendSigned, sendEncrypted,
                    requireSigned, requireEncrypted, mdnMode, signedMdn, asyncMdnCallbackUrl, connectTimeoutMs,
                    responseTimeoutMs, maxInboundBytes, maxDecompressedBytes, authorizationHeader, List.of());
        }

        public Settings(
                String selfId,
                String partnerId,
                PrivateKey selfKey,
                X509Certificate selfCertificate,
                X509Certificate partnerCertificate,
                List<X509Certificate> verifyCertificates,
                String signAlgorithm,
                String encryptAlgorithm,
                boolean compress,
                boolean compressBeforeSigning,
                boolean sendSigned,
                boolean sendEncrypted,
                boolean requireSigned,
                boolean requireEncrypted,
                EdiEnum.MdnMode mdnMode,
                boolean signedMdn,
                String asyncMdnCallbackUrl,
                int connectTimeoutMs,
                int responseTimeoutMs,
                long maxInboundBytes,
                long maxDecompressedBytes) {
            this(selfId, partnerId, selfKey, selfCertificate, partnerCertificate, verifyCertificates,
                    signAlgorithm, encryptAlgorithm, compress, compressBeforeSigning, sendSigned, sendEncrypted,
                    requireSigned, requireEncrypted, mdnMode, signedMdn, asyncMdnCallbackUrl, connectTimeoutMs,
                    responseTimeoutMs, maxInboundBytes, maxDecompressedBytes, null, List.of());
        }
    }

    public record StreamReceived(
            String messageId,
            Path payloadFile,
            long payloadBytes,
            boolean signed,
            boolean encrypted,
            boolean asyncMdnRequested) {}

    public record OutboundResult(
            String messageId,
            String disposition,
            String mic,
            boolean signedMdn,
            boolean asyncPending) {}

    public record VerifiedAsyncMdn(
            String originalMessageId,
            String disposition,
            String receivedMic,
            String text,
            boolean signed) {}

    public static final class MdnVerificationException extends Exception {
        private final String errorCode;

        public MdnVerificationException(String errorCode, String message) {
            super(message);
            this.errorCode = errorCode;
        }

        public MdnVerificationException(String errorCode, String message, Throwable cause) {
            super(message, cause);
            this.errorCode = errorCode;
        }

        public String errorCode() {
            return errorCode;
        }
    }

    @FunctionalInterface
    public interface StreamReceiptSink {
        void persist(StreamReceived received) throws Exception;
    }

    @FunctionalInterface
    public interface AsyncMdnOutboxSink {
        void enqueue(String callbackUrl, Map<String, List<String>> headers, byte[] body) throws Exception;
    }

    public interface AsyncExchangeObserver {
        default void request(String messageId) {}

        default void pendingAsyncMdn(String messageId, String expectedMic) {}

        default void mdn(String messageId, SynchronousAs2Channel.HttpReply reply) {}
    }

    private final Settings settings;
    private final KeyStore keys;
    private final String temporaryPassword = UUID.randomUUID().toString();

    public StreamingAs2Channel(Settings settings) throws GeneralSecurityException {
        this.settings = Objects.requireNonNull(settings);
        for (String id : List.of(settings.selfId(), settings.partnerId())) {
            if (id == null || !id.matches("[!#-~]{1,128}")) {
                throw new IllegalArgumentException("Invalid AS2 ID");
            }
        }
        settings.selfCertificate().checkValidity();
        settings.partnerCertificate().checkValidity();
        signAlgorithm(settings.signAlgorithm());
        encryptAlgorithm(settings.encryptAlgorithm());
        if (settings.connectTimeoutMs() < 1000 || settings.responseTimeoutMs() < 1000) {
            throw new IllegalArgumentException("Timeout must be at least 1000ms");
        }
        if (settings.mdnMode() == EdiEnum.MdnMode.ASYNC
                && (settings.asyncMdnCallbackUrl() == null || settings.asyncMdnCallbackUrl().isBlank())) {
            throw new IllegalStateException("异步MDN模式必须先配置本方公网访问地址（publicBaseUrl）");
        }
        verifyKeyPair(settings.selfKey(), settings.selfCertificate(), "Private key does not match self certificate");
        for (SelfKeyPair fallback : settings.fallbackSelfKeys()) {
            if (fallback == null || fallback.privateKey() == null || fallback.certificate() == null) {
                throw new IllegalArgumentException("Fallback self key pair must not be null");
            }
            fallback.certificate().checkValidity();
            verifyKeyPair(fallback.privateKey(), fallback.certificate(), "Fallback private key does not match certificate");
        }
        keys = KeyStore.getInstance("PKCS12");
        try {
            keys.load(null, temporaryPassword.toCharArray());
        } catch (IOException e) {
            throw new GeneralSecurityException(e);
        }
        keys.setKeyEntry("self", settings.selfKey(), temporaryPassword.toCharArray(), new Certificate[] { settings.selfCertificate() });
        keys.setCertificateEntry("peer", settings.partnerCertificate());
    }

    private static void verifyKeyPair(PrivateKey key, X509Certificate certificate, String mismatchMessage)
            throws GeneralSecurityException {
        String keyAlg = Objects.requireNonNull(key, "Private key is required").getAlgorithm();
        // phase2-lib 6.2.0 签名算法枚举与 CMS KeyTrans 解密均固定依赖 RSA，禁止接受非 RSA 或弱密钥/弱摘要证书
        if (!"RSA".equalsIgnoreCase(keyAlg)) {
            throw new IllegalArgumentException("当前 AS2 传输实现（phase2-lib 6.2）仅支持 RSA 本方证书（>=2048位）");
        }
        if (!(certificate.getPublicKey() instanceof RSAPublicKey rsa) || rsa.getModulus().bitLength() < 2048) {
            throw new IllegalArgumentException("本方 RSA 证书密钥长度不能低于 2048 位");
        }
        String sigAlgUpper = Objects.toString(certificate.getSigAlgName(), "").toUpperCase(Locale.ROOT);
        if (sigAlgUpper.contains("MD2") || sigAlgUpper.contains("MD5")
                || sigAlgUpper.contains("SHA1") || sigAlgUpper.contains("SHA-1")) {
            throw new IllegalArgumentException("拒绝使用不安全摘要算法（MD2/MD5/SHA-1）签发的本方证书: " + certificate.getSigAlgName());
        }
        Signature proof = Signature.getInstance("SHA256withRSA");
        byte[] challenge = UUID.randomUUID().toString().getBytes(StandardCharsets.US_ASCII);
        proof.initSign(key);
        proof.update(challenge);
        byte[] sig = proof.sign();
        proof.initVerify(certificate);
        proof.update(challenge);
        if (!proof.verify(sig)) {
            throw new IllegalArgumentException(mismatchMessage);
        }
    }

    private static ECryptoAlgorithmSign signAlgorithm(String value) {
        return switch (value) {
            case "SHA-256" -> ECryptoAlgorithmSign.DIGEST_SHA_256;
            case "SHA-384" -> ECryptoAlgorithmSign.DIGEST_SHA_384;
            case "SHA-512" -> ECryptoAlgorithmSign.DIGEST_SHA_512;
            default -> throw new IllegalArgumentException("Unsupported signature algorithm");
        };
    }

    private static ECryptoAlgorithmCrypt encryptAlgorithm(String value) {
        return switch (value) {
            case "AES128_CBC" -> ECryptoAlgorithmCrypt.CRYPT_AES128_CBC;
            case "AES256_CBC" -> ECryptoAlgorithmCrypt.CRYPT_AES256_CBC;
            case "3DES" -> ECryptoAlgorithmCrypt.CRYPT_3DES;
            default -> throw new IllegalArgumentException("Unsupported encryption algorithm");
        };
    }

    private static String header(Map<String, List<String>> headers, String key) {
        List<String> values = headers.entrySet().stream()
                .filter(e -> e.getKey().equalsIgnoreCase(key))
                .flatMap(e -> e.getValue().stream())
                .toList();
        if (values.size() != 1 || values.get(0).isBlank()) {
            throw new IllegalArgumentException("Missing or duplicate " + key);
        }
        return values.get(0);
    }

    public static String optionalHeader(Map<String, List<String>> headers, String key) {
        List<String> values = headers.entrySet().stream()
                .filter(e -> e.getKey().equalsIgnoreCase(key))
                .flatMap(e -> e.getValue().stream())
                .filter(v -> v != null && !v.isBlank())
                .toList();
        if (values.isEmpty()) {
            return null;
        }
        if (values.size() > 1) {
            throw new IllegalArgumentException("Duplicate " + key);
        }
        return values.get(0).trim();
    }

    private static String unquote(String id) {
        return id.startsWith("\"") && id.endsWith("\"") ? id.substring(1, id.length() - 1) : id;
    }

    /**
     * 流式入站 AS2 处理：输入来自受限临时文件 {@code wireFile}，ZLIB 解压受 {@code maxDecompressedBytes} 保护，
     * 解密验签后的业务载荷流式落入临时文件交由 {@code sink} 持久化，并同时支持同步 MDN 与异步 MDN 投递入队。
     */
    public SynchronousAs2Channel.HttpReply receiveStream(
            Map<String, List<String>> headers,
            Path wireFile,
            StreamReceiptSink sink,
            AsyncMdnOutboxSink asyncMdnSink) throws Exception {
        Objects.requireNonNull(wireFile, "wireFile");
        Objects.requireNonNull(sink, "sink");
        long wireBytes = Files.size(wireFile);
        if (wireBytes <= 0 || wireBytes > settings.maxInboundBytes()) {
            throw new BoundedInputStream.PayloadTooLargeException(settings.maxInboundBytes());
        }
        if (!settings.partnerId().equals(unquote(header(headers, "AS2-From")))
                || !settings.selfId().equals(unquote(header(headers, "AS2-To")))) {
            throw new IllegalArgumentException("Unknown AS2 identity pair");
        }
        String messageId = header(headers, "Message-ID");
        if (!messageId.matches("<[^<>\\s]{1,254}>")) {
            throw new IllegalArgumentException("Invalid Message-ID");
        }
        String contentType = header(headers, "Content-Type");
        String asyncOption = optionalHeader(headers, "Receipt-Delivery-Option");
        boolean asyncRequested = asyncOption != null;
        if (asyncRequested && asyncMdnSink == null) {
            throw new UnsupportedOperationException("Async MDN sink is not configured");
        }

        List<X509Certificate> candidates = buildVerifyCandidateList();
        if (candidates.isEmpty()) {
            throw new AS2Exception("No valid partner verification certificate available");
        }
        return receiveStreamWithCerts(
                headers, wireFile, contentType, messageId, asyncRequested, candidates, sink, asyncMdnSink);
    }

    private SynchronousAs2Channel.HttpReply receiveStreamWithCerts(
            Map<String, List<String>> headers,
            Path wireFile,
            String contentType,
            String messageId,
            boolean asyncRequested,
            List<X509Certificate> verifyCerts,
            StreamReceiptSink sink,
            AsyncMdnOutboxSink asyncMdnSink) throws Exception {
        KeyStore roundKeys = KeyStore.getInstance("PKCS12");
        roundKeys.load(null, temporaryPassword.toCharArray());
        roundKeys.setKeyEntry("self", settings.selfKey(), temporaryPassword.toCharArray(), new Certificate[] { settings.selfCertificate() });
        roundKeys.setCertificateEntry("peer", verifyCerts.get(0));

        AS2Session session = new AS2Session();
        session.setCryptoVerifyUseCertificateInBodyPart(false);
        PredefinedCertificateFactory certs = new PredefinedCertificateFactory(roundKeys);
        certs.setPassword(temporaryPassword);
        certs.reinitKeyStore();
        session.setCertificateFactory(certs);

        AbstractPartnershipFactory partnerships = new AbstractPartnershipFactory() {};
        partnerships.initDynamicComponent(session, null);
        Partnership inbound = new Partnership("registered-inbound");
        inbound.setSenderAS2ID(settings.partnerId());
        inbound.setReceiverAS2ID(settings.selfId());
        inbound.setSenderX509Alias("peer");
        inbound.setReceiverX509Alias("self");
        inbound.setSigningAlgorithm(signAlgorithm(settings.signAlgorithm()));
        partnerships.addPartnership(inbound);
        session.setPartnershipFactory(partnerships);

        DefaultMessageProcessor processor = new DefaultMessageProcessor();
        processor.initDynamicComponent(session, null);
        session.setMessageProcessor(processor);

        AtomicReference<BoundedInputStream.PayloadTooLargeException> bombRef = new AtomicReference<>();

        AbstractProcessorModule storage = new AbstractProcessorModule() {
            @Override
            public boolean canHandle(String action, IMessage message, Map<String, Object> options) {
                return IProcessorStorageModule.DO_STORE.equals(action);
            }

            @Override
            public void handle(String action, IMessage message, Map<String, Object> options) throws AS2Exception {
                boolean signed = message.attrs().getAsBoolean(AS2Message.ATTRIBUTE_RECEIVED_SIGNED, false);
                boolean encrypted = message.attrs().getAsBoolean(AS2Message.ATTRIBUTE_RECEIVED_ENCRYPTED, false);
                if ((settings.requireSigned() && !signed) || (settings.requireEncrypted() && !encrypted)) {
                    throw new AS2Exception("Inbound message violates signature/encryption policy");
                }
                Path decodedTemp = null;
                try {
                    decodedTemp = Files.createTempFile("as2-decoded-", ".payload");
                    long copied;
                    try (InputStream bounded = new BoundedInputStream(
                                    message.getData().getInputStream(), settings.maxDecompressedBytes());
                            OutputStream out = Files.newOutputStream(decodedTemp)) {
                        copied = bounded.transferTo(out);
                    }
                    if (copied <= 0) {
                        throw new IllegalArgumentException("Empty decoded AS2 payload");
                    }
                    sink.persist(new StreamReceived(messageId, decodedTemp, copied, signed, encrypted, asyncRequested));
                } catch (BoundedInputStream.PayloadTooLargeException overflow) {
                    bombRef.set(overflow);
                    throw new AS2Exception("Decoded AS2 payload exceeded maxDecompressedBytes", overflow);
                } catch (Exception e) {
                    throw new AS2Exception("Payload persistence failed", e);
                } finally {
                    if (decodedTemp != null) {
                        try {
                            Files.deleteIfExists(decodedTemp);
                        } catch (IOException ignored) {
                        }
                    }
                }
            }
        };
        storage.initDynamicComponent(session, null);
        processor.addModule(storage);

        AtomicReference<Exception> outboxError = new AtomicReference<>();
        if (asyncRequested) {
            AbstractProcessorModule asyncSender = new AbstractProcessorModule() {
                @Override
                public boolean canHandle(String action, IMessage message, Map<String, Object> options) {
                    return IProcessorSenderModule.DO_SEND_ASYNC_MDN.equals(action) && message instanceof AS2Message;
                }

                @Override
                public void handle(String action, IMessage message, Map<String, Object> options) throws AS2Exception {
                    AS2Message as2Msg = (AS2Message) message;
                    IMessageMDN mdn = as2Msg.getMDN();
                    String callbackUrl = as2Msg.getAsyncMDNurl();
                    if (mdn == null || callbackUrl == null || callbackUrl.isBlank()) {
                        throw new AS2Exception("Missing generated async MDN or callback URL");
                    }
                    try {
                        Map<String, List<String>> mdnHeaders = new LinkedHashMap<>();
                        for (String line : mdn.headers().getAllHeaderLines(true)) {
                            line = line.replaceAll("\\r?\\n[ \\t]+", " ");
                            int colon = line.indexOf(':');
                            if (colon <= 0) continue;
                            String name = line.substring(0, colon).trim();
                            if ("Date".equalsIgnoreCase(name)) continue;
                            mdnHeaders.computeIfAbsent(name, k -> new ArrayList<>())
                                    .add(line.substring(colon + 1).trim());
                        }
                        mdnHeaders.put("Date", List.of(DateTimeFormatter.RFC_1123_DATE_TIME.format(ZonedDateTime.now(ZoneOffset.UTC))));
                        ByteArrayOutputStream raw = new ByteArrayOutputStream();
                        mdn.getData().writeTo(raw);
                        asyncMdnSink.enqueue(callbackUrl, mdnHeaders, raw.toByteArray());
                    } catch (Exception ex) {
                        outboxError.set(ex);
                        throw new AS2Exception("Failed to enqueue outbound async MDN", ex);
                    }
                }
            };
            asyncSender.initDynamicComponent(session, null);
            processor.addModule(asyncSender);
        }

        AS2ReceiverModule receiver = new AS2ReceiverModule();
        receiver.initDynamicComponent(session, null);

        List<SelfKeyPair> decryptCandidates = new ArrayList<>();
        decryptCandidates.add(new SelfKeyPair(settings.selfKey(), settings.selfCertificate()));
        decryptCandidates.addAll(settings.fallbackSelfKeys());

        AS2ReceiverHandler handler = new AS2ReceiverHandler(receiver) {
            @Override
            protected void decrypt(IMessage aMsg, AS2ResourceHelper aResHelper) throws AS2Exception {
                // 本方证书零停机轮换期间按 ACTIVE -> NEXT -> PREVIOUS 顺序尝试解密入站密文，
                // 确保伙伴切换新公钥前后的入站报文均不中断。
                BCCryptoHelper helper = new BCCryptoHelper();
                boolean disableDecrypt = aMsg.partnership().isDisableDecrypt();
                boolean forceDecrypt = aMsg.partnership().isForceDecrypt();
                boolean encrypted;
                try {
                    encrypted = helper.isEncrypted(aMsg.getData());
                } catch (Exception ex) {
                    throw new AS2DispositionException(
                            DispositionType.createError("decryption-failed"),
                            "Failed to inspect AS2 encryption envelope",
                            ex);
                }
                if ((encrypted && disableDecrypt) || (!encrypted && !forceDecrypt)) {
                    return;
                }
                Exception lastErr = null;
                for (SelfKeyPair candidate : decryptCandidates) {
                    try {
                        MimeBodyPart decrypted = helper.decrypt(
                                aMsg.getData(),
                                candidate.certificate(),
                                candidate.privateKey(),
                                forceDecrypt,
                                aResHelper);
                        aMsg.setData(decrypted);
                        aMsg.attrs().putIn(AS2Message.ATTRIBUTE_RECEIVED_ENCRYPTED, true);
                        return;
                    } catch (Exception ex) {
                        lastErr = ex;
                    }
                }
                throw new AS2DispositionException(
                        DispositionType.createError("decryption-failed"),
                        "Decryption failed against all ACTIVE/NEXT/PREVIOUS self certificates",
                        lastErr);
            }

            @Override
            protected void verify(IMessage aMsg, AS2ResourceHelper aResHelper) throws AS2DispositionException {
                BCCryptoHelper helper = new BCCryptoHelper();
                try {
                    if (!helper.isSigned(aMsg.getData())) {
                        return;
                    }
                    assertNonEmptyCmsSigners(aMsg.getData());
                } catch (Exception ex) {
                    throw new AS2DispositionException(
                            DispositionType.createError("integrity-check-failed"),
                            "Invalid or empty PKCS#7 signature",
                            ex);
                }
                Exception lastErr = null;
                for (X509Certificate candidate : verifyCerts) {
                    try {
                        MimeBodyPart verified = helper.verify(aMsg.getData(), candidate, false, true, null, null, aResHelper);
                        aMsg.setData(verified);
                        aMsg.attrs().putIn(AS2Message.ATTRIBUTE_RECEIVED_SIGNED, true);
                        return;
                    } catch (Exception ex) {
                        lastErr = ex;
                    }
                }
                throw new AS2DispositionException(
                        DispositionType.createError("integrity-check-failed"),
                        "Signature verification failed against all ACTIVE/PARALLEL partner certificates",
                        lastErr);
            }

            @Override
            protected void decompress(IMessage aMsg, AS2ResourceHelper aResHelper) throws AS2DispositionException {
                if (aMsg.partnership().isDisableDecompress()) {
                    return;
                }
                try {
                    SMIMECompressedParser compressedParser = new SMIMECompressedParser(aMsg.getData());
                    MimeBodyPart expanded = SMIMEUtil.toMimeBodyPart(
                            compressedParser.getContent(new ZlibExpanderProvider(settings.maxDecompressedBytes())),
                            aResHelper.createTempFile());
                    aMsg.setData(expanded);
                    aMsg.attrs().putIn(AS2Message.ATTRIBUTE_RECEIVED_COMPRESSED, true);
                } catch (Exception ex) {
                    if (isOverflow(ex)) {
                        bombRef.set(new BoundedInputStream.PayloadTooLargeException(settings.maxDecompressedBytes()));
                    }
                    throw new AS2DispositionException(
                            DispositionType.createError("decompression-failed"),
                            "Error decompressing received AS2 message (size cap or corrupt stream)",
                            ex);
                }
            }
        };

        AS2Message message = new AS2Message();
        headers.forEach((key, values) -> values.forEach(value -> message.headers().addHeader(key, value)));
        FileDataSource wireDataSource = new FileDataSource(wireFile.toFile()) {
            @Override
            public String getContentType() {
                return contentType;
            }
        };

        AtomicReference<SynchronousAs2Channel.HttpReply> reply = new AtomicReference<>();
        handler.handleIncomingMessage("registered-peer", wireDataSource, message, (status, responseHeaders, body) -> {
            Map<String, List<String>> response = new LinkedHashMap<>();
            for (String line : responseHeaders.getAllHeaderLines(true)) {
                line = line.replaceAll("\\r?\\n[ \\t]+", " ");
                int colon = line.indexOf(':');
                if (colon <= 0) continue;
                if (line.substring(0, colon).equalsIgnoreCase("Date")) continue;
                response.computeIfAbsent(line.substring(0, colon), k -> new ArrayList<>())
                        .add(line.substring(colon + 1).trim());
            }
            response.put("Date", List.of(DateTimeFormatter.RFC_1123_DATE_TIME.format(ZonedDateTime.now(ZoneOffset.UTC))));
            try (NonBlockingByteArrayOutputStream output = new NonBlockingByteArrayOutputStream()) {
                body.writeTo(output);
                reply.set(new SynchronousAs2Channel.HttpReply(status, response, output.toByteArray()));
            }
        });

        if (bombRef.get() != null) {
            throw bombRef.get();
        }
        if (outboxError.get() != null) {
            throw outboxError.get();
        }
        if (reply.get() == null) {
            throw new AS2Exception("Receiver did not produce an HTTP response");
        }
        return reply.get();
    }

    public OutboundResult sendBytes(URI destination, byte[] payload, AsyncExchangeObserver observer) throws Exception {
        if (payload == null || payload.length == 0 || payload.length > SynchronousAs2Channel.MAX_BYTES) {
            throw new IllegalArgumentException("Payload must be 1 byte to 8 MiB (use sendFile for larger payloads)");
        }
        return sendRequest(
                destination,
                new AS2ClientRequest("EDI payload").setData(payload).setContentType("application/edi-x12"),
                observer,
                null);
    }

    public OutboundResult sendFile(URI destination, Path payload, AsyncExchangeObserver observer) throws Exception {
        long size = Files.size(payload);
        if (!Files.isRegularFile(payload) || size <= 0 || size > 2L * 1024 * 1024 * 1024) {
            throw new IllegalArgumentException("AS2 file must be 1 byte to 2GiB");
        }
        FileDataSource source = new FileDataSource(payload.toFile()) {
            @Override
            public String getContentType() {
                return "application/edi-x12";
            }
        };
        return sendRequest(
                destination,
                new AS2ClientRequest("EDI file").setData(new DataHandler(source)).setContentType("application/edi-x12"),
                observer,
                null);
    }

    private OutboundResult sendRequest(
            URI destination,
            AS2ClientRequest request,
            AsyncExchangeObserver observer,
            String frozenMessageId) throws Exception {
        if (destination.getHost() == null
                || !Set.of("http", "https").contains(destination.getScheme())
                || destination.getUserInfo() != null
                || destination.getFragment() != null) {
            throw new IllegalArgumentException("Invalid destination URL");
        }
        com.yt.ai.domain.security.OutboundUrlGuard.validateBeforeConnect(destination, true);
        settings.selfCertificate().checkValidity();
        settings.partnerCertificate().checkValidity();
        byte[] keyBytes;
        try (var output = new ByteArrayOutputStream()) {
            keys.store(output, temporaryPassword.toCharArray());
            keyBytes = output.toByteArray();
        }
        AtomicBoolean micVerified = new AtomicBoolean();
        AtomicReference<String> calculatedMic = new AtomicReference<>("");
        boolean requestMdn = settings.mdnMode() != EdiEnum.MdnMode.NONE;
        boolean asyncMode = settings.mdnMode() == EdiEnum.MdnMode.ASYNC;

        AS2ClientSettings clientSettings = new AS2ClientSettings()
                .setPartnershipName("registered-outbound")
                .setKeyStore(EKeyStoreType.PKCS12, keyBytes, temporaryPassword)
                .setSaveKeyStoreChangesToFile(false)
                .setSenderData(settings.selfId(), "as2@example.invalid", "self")
                .setReceiverData(settings.partnerId(), "peer", destination.toString())
                .setEncryptAndSign(
                        settings.sendEncrypted() ? encryptAlgorithm(settings.encryptAlgorithm()) : null,
                        settings.sendSigned() ? signAlgorithm(settings.signAlgorithm()) : null)
                .setCompress(settings.compress() ? ECompressionType.ZLIB : null, settings.compressBeforeSigning())
                .setMDNRequested(requestMdn)
                .setMDNOptions(requestMdn && settings.signedMdn()
                        ? "signed-receipt-protocol=required, pkcs7-signature; signed-receipt-micalg=required, "
                                + signAlgorithm(settings.signAlgorithm()).getMICAlgorithmID()
                        : null)
                .setAsyncMDNUrl(asyncMode ? settings.asyncMdnCallbackUrl() : null)
                .setConnectTimeout(Timeout.ofMilliseconds(settings.connectTimeoutMs()))
                .setResponseTimeout(Timeout.ofMilliseconds(settings.responseTimeoutMs()))
                .setRetryCount(0)
                .setMICMatchingHandler(new IMICMatchingHandler() {
                    @Override
                    public void onMICMatch(IMessage message, String mic) {
                        micVerified.set(true);
                    }

                    @Override
                    public void onMICMismatch(IMessage message, String expected, String actual) throws AS2Exception {
                        throw new AS2Exception("MDN MIC is missing or does not match");
                    }
                });
        if (frozenMessageId != null) {
            clientSettings.setMessageIDFormat(frozenMessageId.substring(1, frozenMessageId.length() - 1));
        }

        AS2Client client = new AS2Client() {
            @Override
            protected void beforeSend(AS2ClientSettings cs, AS2Session session, IMessage message) {
                observer.request(message.getMessageID());
            }

            @Override
            protected AS2Session createSession() {
                AS2Session session = super.createSession();
                session.setCryptoVerifyUseCertificateInBodyPart(false);
                return session;
            }
        };

        client.setAS2SenderModuleFactory(() -> new AS2SenderModule() {
            @Override
            public com.helger.phase2.util.http.AS2HttpClient getHttpClient(
                    String url, com.helger.http.EHttpMethod method, java.net.Proxy proxy)
                    throws com.helger.phase2.exception.AS2Exception {
                try {
                    boolean ssl = isUseSSL(url);
                    return new HardenedAs2HttpClient(
                            url,
                            getConnectTimeout(),
                            getResponseTimeout(),
                            method,
                            proxy,
                            ssl ? createSSLContext() : null,
                            ssl ? createHostnameVerifier() : null);
                } catch (java.security.GeneralSecurityException ex) {
                    throw new com.helger.phase2.exception.AS2Exception("初始化 AS2 TLS 客户端失败", ex);
                }
            }

            @Override
            protected MIC calculateAndStoreMIC(AS2Message message) throws Exception {
                MIC mic = super.calculateAndStoreMIC(message);
                if (mic != null) {
                    calculatedMic.set(mic.getAsAS2String());
                }
                if (asyncMode) {
                    observer.pendingAsyncMdn(message.getMessageID(), calculatedMic.get());
                }
                return mic;
            }

            @Override
            protected void storePendingInfo(AS2Message message, MIC mic) {
                if (mic != null) {
                    calculatedMic.set(mic.getAsAS2String());
                }
            }

            @Override
            protected void receiveSyncMDN(
                    AS2Message message,
                    AS2HttpClient connection,
                    MIC mic,
                    IHTTPIncomingDumper dumper,
                    AS2ResourceHelper resources) throws AS2Exception, IOException {
                int status = connection.getResponseCode();
                super.receiveSyncMDN(message, connection, mic, (hdrs, body, stub) -> {
                    Map<String, List<String>> values = new LinkedHashMap<>();
                    for (String line : hdrs) {
                        int colon = line.indexOf(':');
                        if (colon > 0) {
                            values.computeIfAbsent(line.substring(0, colon).trim(), k -> new ArrayList<>())
                                    .add(line.substring(colon + 1).trim());
                        }
                    }
                    observer.mdn(message.getMessageID(), new SynchronousAs2Channel.HttpReply(status, values, body.clone()));
                    if (dumper != null) {
                        dumper.dumpIncomingRequest(hdrs, body, stub);
                    }
                }, resources);
            }

            @Override
            protected void onReceivedMDNError(AS2Message message, AS2Exception error) throws AS2Exception {
                throw error;
            }
        });

        clientSettings.customHeaders().setHeader(
                "Date", DateTimeFormatter.RFC_1123_DATE_TIME.format(ZonedDateTime.now(ZoneOffset.UTC)));
        if (settings.authorizationHeader() != null && !settings.authorizationHeader().isBlank()) {
            clientSettings.customHeaders().setHeader("Authorization", settings.authorizationHeader());
        }
        AS2ClientResponse response = client.sendSynchronous(clientSettings, request);
        if (response.hasException()) {
            throw new AS2Exception("AS2 send or MDN validation failed", response.getException());
        }
        if (asyncMode) {
            return new OutboundResult(response.getOriginalMessageID(), "WAITING_MDN", calculatedMic.get(), false, true);
        }
        if (!requestMdn) {
            return new OutboundResult(response.getOriginalMessageID(), "NONE", calculatedMic.get(), false, false);
        }
        if (!response.hasMDN()) {
            throw new AS2Exception("Requested synchronous MDN was not returned");
        }
        if (!micVerified.get()) {
            throw new AS2Exception("MDN MIC was not verified");
        }
        String originalId = response.getMDN().attrs().getAsString(AS2MessageMDN.MDNA_ORIG_MESSAGEID);
        if (!response.getOriginalMessageID().equals(originalId)) {
            throw new AS2Exception("MDN Original-Message-ID does not match");
        }
        boolean signedMdn = response.getMDN().attrs().getAsBoolean(AS2Message.ATTRIBUTE_RECEIVED_SIGNED, false);
        if (settings.signedMdn() && !signedMdn) {
            throw new AS2Exception("Requested signed MDN was not returned");
        }
        String disposition = response.getMDNDisposition();
        if (disposition == null || !disposition.matches("(?i).*;\\s*processed\\s*")) {
            throw new AS2Exception("Partner returned a negative or unsupported MDN disposition");
        }
        return new OutboundResult(
                response.getOriginalMessageID(),
                disposition,
                response.getMDN().attrs().getAsString(AS2MessageMDN.MDNA_MIC),
                signedMdn,
                false);
    }

    /**
     * 解析并严格验签入站异步 MDN（POST /api/as2/mdn）。
     *
     * <p>支持伙伴 {@code ACTIVE} 与 {@code PARALLEL} 证书并行期验签，强制禁用报文内嵌不受信任公钥验签。
     */
    public static VerifiedAsyncMdn verifyIncomingAsyncMdn(
            String expectedPartnerAs2Id,
            String expectedSelfAs2Id,
            Map<String, List<String>> headers,
            byte[] wireBytes,
            boolean requireSignedMdn,
            List<X509Certificate> partnerVerifyCerts) throws MdnVerificationException {
        if (wireBytes == null || wireBytes.length == 0 || wireBytes.length > MAX_MDN_WIRE_BYTES) {
            throw new MdnVerificationException("AS2_RECEIVE_REJECTED", "异步MDN报文大小异常");
        }
        String from;
        String to;
        String contentType;
        try {
            from = unquote(header(headers, "AS2-From"));
            to = unquote(header(headers, "AS2-To"));
            contentType = header(headers, "Content-Type");
        } catch (IllegalArgumentException ex) {
            throw new MdnVerificationException("AS2_MDN_REJECTED", "异步MDN缺少必要AS2请求头: " + ex.getMessage(), ex);
        }
        if (!Objects.equals(expectedPartnerAs2Id, from) || !Objects.equals(expectedSelfAs2Id, to)) {
            throw new MdnVerificationException("AS2_MDN_REJECTED", "异步MDN身份头与交易伙伴不匹配");
        }

        try (AS2ResourceHelper resHelper = new AS2ResourceHelper()) {
            InternetHeaders mimeHeaders = new InternetHeaders();
            headers.forEach((k, vals) -> {
                if (vals != null) {
                    vals.forEach(v -> mimeHeaders.addHeader(k, v));
                }
            });
            MimeBodyPart rootPart = new MimeBodyPart(mimeHeaders, wireBytes);
            BCCryptoHelper crypto = new BCCryptoHelper();
            boolean signed = crypto.isSigned(rootPart);
            if (requireSignedMdn && !signed) {
                throw new MdnVerificationException("AS2_SIGN_VERIFY_FAIL", "安全策略要求签名异步MDN，拒绝未签名回执");
            }

            MimeBodyPart reportPart = rootPart;
            if (signed) {
                if (partnerVerifyCerts == null || partnerVerifyCerts.isEmpty()) {
                    throw new MdnVerificationException("AS2_SIGN_VERIFY_FAIL", "伙伴未配置可用验签公钥（ACTIVE/PARALLEL）");
                }
                MimeBodyPart verifiedPart = null;
                Exception lastVerifyErr = null;
                try {
                    assertNonEmptyCmsSigners(rootPart);
                } catch (Exception emptySigErr) {
                    throw new MdnVerificationException(
                            "AS2_SIGN_VERIFY_FAIL",
                            "异步MDN签名不包含有效的签名者(SignerInfo)",
                            emptySigErr);
                }
                for (X509Certificate cert : partnerVerifyCerts) {
                    try {
                        cert.checkValidity();
                        verifiedPart = crypto.verify(rootPart, cert, false, true, null, null, resHelper);
                        break;
                    } catch (Exception verifyErr) {
                        lastVerifyErr = verifyErr;
                    }
                }
                if (verifiedPart == null) {
                    throw new MdnVerificationException(
                            "AS2_SIGN_VERIFY_FAIL",
                            "异步MDN签名校验未通过任何ACTIVE/PARALLEL伙伴公钥",
                            lastVerifyErr);
                }
                reportPart = verifiedPart;
            }

            String reportCt = Objects.toString(reportPart.getContentType(), contentType);
            MimeMultipart multipart = new MimeMultipart(new ByteArrayDataSource(partBytes(reportPart), reportCt));
            String humanText = "";
            InternetHeaders dispositionHeaders = null;
            for (int i = 0; i < multipart.getCount(); i++) {
                BodyPart bp = multipart.getBodyPart(i);
                String bpType = Objects.toString(bp.getContentType(), "").toLowerCase(Locale.ROOT);
                if (bpType.startsWith("text/")) {
                    humanText = new String(bp.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                } else if (bpType.startsWith("message/disposition-notification")) {
                    try (InputStream in = bp.getInputStream()) {
                        dispositionHeaders = new InternetHeaders(in);
                    }
                }
            }
            if (dispositionHeaders == null) {
                throw new MdnVerificationException("AS2_MDN_REJECTED", "异步MDN缺少 message/disposition-notification 段");
            }
            String origMsgId = singleDispositionField(dispositionHeaders, "Original-Message-ID");
            String disposition = singleDispositionField(dispositionHeaders, "Disposition");
            String receivedMic = singleDispositionField(dispositionHeaders, "Received-Content-MIC");
            if (origMsgId.isBlank() || disposition.isBlank()) {
                throw new MdnVerificationException("AS2_MDN_REJECTED", "异步MDN缺少 Original-Message-ID 或 Disposition");
            }
            return new VerifiedAsyncMdn(origMsgId, disposition, receivedMic, humanText, signed);
        } catch (MdnVerificationException mve) {
            throw mve;
        } catch (Exception ex) {
            throw new MdnVerificationException("AS2_MDN_REJECTED", "异步MDN报文结构解析失败: " + ex.getMessage(), ex);
        }
    }

    public static boolean micMatches(String expectedMic, String receivedMic) {
        if (expectedMic == null || expectedMic.isBlank()) {
            return true;
        }
        if (receivedMic == null || receivedMic.isBlank()) {
            return false;
        }
        try {
            MIC exp = MIC.parse(expectedMic.trim());
            MIC rec = MIC.parse(receivedMic.trim());
            return exp != null && exp.equals(rec);
        } catch (Exception ex) {
            return false;
        }
    }

    private static byte[] partBytes(MimeBodyPart part) throws Exception {
        Object content = part.getContent();
        if (content instanceof MimeMultipart mp) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            mp.writeTo(out);
            return out.toByteArray();
        }
        try (InputStream in = part.getInputStream()) {
            return in.readAllBytes();
        }
    }

    private static String singleDispositionField(InternetHeaders headers, String name) {
        String[] vals = headers.getHeader(name);
        if (vals == null || vals.length == 0 || vals[0] == null) {
            return "";
        }
        return vals[0].replaceAll("\\r?\\n[ \\t]+", " ").trim();
    }

    private List<X509Certificate> buildVerifyCandidateList() {
        List<X509Certificate> list = new ArrayList<>();
        list.add(settings.partnerCertificate());
        if (settings.verifyCertificates() != null) {
            for (X509Certificate cert : settings.verifyCertificates()) {
                if (cert != null && !list.contains(cert)) {
                    list.add(cert);
                }
            }
        }
        return list;
    }

    private static void assertNonEmptyCmsSigners(MimeBodyPart signedPart) throws Exception {
        Object content = signedPart.getContent();
        if (!(content instanceof MimeMultipart mp)) {
            throw new IllegalArgumentException("Signed AS2/MDN content is not multipart/signed");
        }
        SMIMESignedParser parser = new SMIMESignedParser(new BcDigestCalculatorProvider(), mp);
        if (parser.getSignerInfos() == null || parser.getSignerInfos().getSigners().isEmpty()) {
            throw new SecurityException("PKCS#7 SignedData contains 0 signers");
        }
    }

    private static boolean isOverflow(Throwable ex) {
        Throwable cur = ex;
        while (cur != null) {
            if (cur instanceof BoundedInputStream.PayloadTooLargeException
                    || cur.getClass().getSimpleName().contains("StreamOverflow")) {
                return true;
            }
            cur = cur.getCause();
        }
        return false;
    }

    @SuppressWarnings("unused")
    private static Session emptyMailSession() {
        return Session.getInstance(new Properties());
    }
}
