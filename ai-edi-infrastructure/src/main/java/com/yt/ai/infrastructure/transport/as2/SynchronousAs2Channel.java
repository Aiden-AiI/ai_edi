package com.yt.ai.infrastructure.transport.as2;

import com.helger.base.io.nonblocking.NonBlockingByteArrayOutputStream;
import com.helger.phase2.cert.PredefinedCertificateFactory;
import com.helger.phase2.client.*;
import com.helger.phase2.crypto.*;
import com.helger.phase2.exception.AS2Exception;
import com.helger.phase2.message.*;
import com.helger.phase2.partner.*;
import com.helger.phase2.processor.DefaultMessageProcessor;
import com.helger.phase2.processor.module.AbstractProcessorModule;
import com.helger.phase2.processor.receiver.AS2ReceiverModule;
import com.helger.phase2.processor.receiver.net.AS2ReceiverHandler;
import com.helger.phase2.processor.sender.AS2SenderModule;
import com.helger.phase2.processor.storage.IProcessorStorageModule;
import com.helger.phase2.session.AS2Session;
import com.helger.phase2.util.AS2ResourceHelper;
import com.helger.phase2.util.dump.IHTTPIncomingDumper;
import com.helger.phase2.util.http.AS2HttpClient;
import com.helger.security.keystore.EKeyStoreType;
import jakarta.activation.DataHandler;
import jakarta.activation.FileDataSource;
import jakarta.mail.util.ByteArrayDataSource;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.*;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.hc.core5.util.Timeout;

/**
 * Small-file protocol adapter. HTTP integration is provided by the application facade.
 * The caller must authorize the destination, enforce source IP policy and durably
 * persist/deduplicate in the sink before acknowledging. Async MDN and large-file
 * transport require separate implementations; phase2 6.2 reads incoming MIME into memory.
 */
public final class SynchronousAs2Channel {

    public static final int MAX_BYTES = 8 * 1024 * 1024;

    private final Settings settings;

    private final KeyStore keys;

    private final String temporaryPassword = UUID.randomUUID().toString();

    private final List<String> peerAliases;

    public record Settings(String selfId, String partnerId, PrivateKey selfKey, X509Certificate selfCertificate, X509Certificate partnerCertificate, String signAlgorithm, String encryptAlgorithm, boolean compress, boolean compressBeforeSigning, boolean sendSigned, boolean sendEncrypted, boolean requireSigned, boolean requireEncrypted, boolean signedMdn, int connectTimeoutMs, int responseTimeoutMs, List<X509Certificate> verifyCertificates, String authorizationHeader) {
        public Settings(String selfId, String partnerId, PrivateKey selfKey, X509Certificate selfCertificate, X509Certificate partnerCertificate, String signAlgorithm, String encryptAlgorithm, boolean compress, boolean compressBeforeSigning, boolean sendSigned, boolean sendEncrypted, boolean requireSigned, boolean requireEncrypted, boolean signedMdn, int connectTimeoutMs, int responseTimeoutMs, List<X509Certificate> verifyCertificates) {
            this(selfId, partnerId, selfKey, selfCertificate, partnerCertificate, signAlgorithm, encryptAlgorithm, compress, compressBeforeSigning, sendSigned, sendEncrypted, requireSigned, requireEncrypted, signedMdn, connectTimeoutMs, responseTimeoutMs, verifyCertificates, null);
        }
        public Settings(String selfId, String partnerId, PrivateKey selfKey, X509Certificate selfCertificate, X509Certificate partnerCertificate, String signAlgorithm, String encryptAlgorithm, boolean compress, boolean compressBeforeSigning, boolean sendSigned, boolean sendEncrypted, boolean requireSigned, boolean requireEncrypted, boolean signedMdn, int connectTimeoutMs, int responseTimeoutMs) {
            this(selfId, partnerId, selfKey, selfCertificate, partnerCertificate, signAlgorithm, encryptAlgorithm, compress, compressBeforeSigning, sendSigned, sendEncrypted, requireSigned, requireEncrypted, signedMdn, connectTimeoutMs, responseTimeoutMs, List.of(partnerCertificate), null);
        }
    }

    public record Received(String messageId, byte[] payload, boolean signed, boolean encrypted) {
    }

    public record HttpReply(int status, Map<String, List<String>> headers, byte[] body) {
    }

    public record SendResult(String messageId, String disposition, String mic, boolean signedMdn) {
    }

    @FunctionalInterface
    public interface ReceiptSink {

        void persist(Received received) throws Exception;
    }

    public SynchronousAs2Channel(Settings settings) throws GeneralSecurityException {
        this.settings = Objects.requireNonNull(settings);
        for (String id : List.of(settings.selfId(), settings.partnerId())) if (!id.matches("[!#-~]{1,128}"))
            throw new IllegalArgumentException("Invalid AS2 ID");
        settings.selfCertificate().checkValidity();
        settings.partnerCertificate().checkValidity();
        signAlgorithm(settings.signAlgorithm());
        encryptAlgorithm(settings.encryptAlgorithm());
        if (settings.connectTimeoutMs() < 1000 || settings.responseTimeoutMs() < 1000)
            throw new IllegalArgumentException("Timeout must be at least 1000ms");
        String proofAlg = "EC".equalsIgnoreCase(settings.selfKey().getAlgorithm()) ? "SHA256withECDSA" : "SHA256withRSA";
        Signature proof = Signature.getInstance(proofAlg);
        byte[] challenge = UUID.randomUUID().toString().getBytes(StandardCharsets.US_ASCII);
        proof.initSign(settings.selfKey());
        proof.update(challenge);
        byte[] signed = proof.sign();
        proof.initVerify(settings.selfCertificate());
        proof.update(challenge);
        if (!proof.verify(signed))
            throw new IllegalArgumentException("Private key does not match self certificate");
        keys = KeyStore.getInstance("PKCS12");
        try {
            keys.load(null, temporaryPassword.toCharArray());
        } catch (IOException e) {
            throw new GeneralSecurityException(e);
        }
        keys.setKeyEntry("self", settings.selfKey(), temporaryPassword.toCharArray(), new Certificate[] { settings.selfCertificate() });
        keys.setCertificateEntry("peer", settings.partnerCertificate());
        List<String> aliases = new ArrayList<>();
        aliases.add("peer");
        if (settings.verifyCertificates() != null) {
            int idx = 1;
            for (X509Certificate cert : settings.verifyCertificates()) {
                if (cert != null && !cert.equals(settings.partnerCertificate())) {
                    String alias = "peer-" + (idx++);
                    keys.setCertificateEntry(alias, cert);
                    aliases.add(alias);
                }
            }
        }
        this.peerAliases = List.copyOf(aliases);
    }

    private static ECryptoAlgorithmSign signAlgorithm(String value) {
        return switch(value) {
            case "SHA-256" ->
                ECryptoAlgorithmSign.DIGEST_SHA_256;
            case "SHA-384" ->
                ECryptoAlgorithmSign.DIGEST_SHA_384;
            case "SHA-512" ->
                ECryptoAlgorithmSign.DIGEST_SHA_512;
            default ->
                throw new IllegalArgumentException("Unsupported signature algorithm");
        };
    }

    private static ECryptoAlgorithmCrypt encryptAlgorithm(String value) {
        return switch(value) {
            case "AES128_CBC" ->
                ECryptoAlgorithmCrypt.CRYPT_AES128_CBC;
            case "AES256_CBC" ->
                ECryptoAlgorithmCrypt.CRYPT_AES256_CBC;
            case "3DES" ->
                ECryptoAlgorithmCrypt.CRYPT_3DES;
            default ->
                throw new IllegalArgumentException("Unsupported encryption algorithm");
        };
    }

    private static void checkSize(byte[] data) {
        if (data == null || data.length == 0 || data.length > MAX_BYTES)
            throw new IllegalArgumentException("This synchronous adapter accepts 1 byte to 8 MiB only");
    }

    private static String header(Map<String, List<String>> headers, String key) {
        List<String> values = headers.entrySet().stream().filter(e -> e.getKey().equalsIgnoreCase(key)).flatMap(e -> e.getValue().stream()).toList();
        if (values.size() != 1 || values.get(0).isBlank())
            throw new IllegalArgumentException("Missing or duplicate " + key);
        return values.get(0);
    }

    private static String unquote(String id) {
        return id.startsWith("\"") && id.endsWith("\"") ? id.substring(1, id.length() - 1) : id;
    }

    public HttpReply receive(Map<String, List<String>> headers, byte[] wireData, ReceiptSink sink) throws Exception {
        checkSize(wireData);
        Objects.requireNonNull(sink);
        if (!settings.partnerId().equals(unquote(header(headers, "AS2-From"))) || !settings.selfId().equals(unquote(header(headers, "AS2-To"))))
            throw new IllegalArgumentException("Unknown AS2 identity pair");
        String messageId = header(headers, "Message-ID");
        if (!messageId.matches("<[^<>\\s]{1,254}>"))
            throw new IllegalArgumentException("Invalid Message-ID");
        header(headers, "Content-Type");
        if (headers.keySet().stream().anyMatch(k -> k.equalsIgnoreCase("Receipt-Delivery-Option")))
            throw new UnsupportedOperationException("Async MDN is not implemented by this adapter");
        HttpReply lastReply = null;
        Exception lastError = null;
        for (String alias : peerAliases) {
            AtomicBoolean persisted = new AtomicBoolean();
            try {
                HttpReply reply = receiveWithAlias(headers, wireData, received -> {
                    sink.persist(received);
                    persisted.set(true);
                }, alias, messageId);
                if (persisted.get()) {
                    return reply;
                }
                lastReply = reply;
            } catch (Exception ex) {
                if (persisted.get()) {
                    throw ex;
                }
                lastError = ex;
            }
        }
        if (lastReply != null) {
            return lastReply;
        }
        if (lastError != null) {
            throw lastError;
        }
        throw new AS2Exception("Receiver did not produce an HTTP response");
    }

    private HttpReply receiveWithAlias(Map<String, List<String>> headers, byte[] wireData, ReceiptSink sink, String peerAlias, String messageId) throws Exception {
        AS2Session session = new AS2Session();
        session.setCryptoVerifyUseCertificateInBodyPart(false);
        PredefinedCertificateFactory certs = new PredefinedCertificateFactory(keys);
        certs.setPassword(temporaryPassword);
        certs.reinitKeyStore();
        session.setCertificateFactory(certs);
        AbstractPartnershipFactory partnerships = new AbstractPartnershipFactory() {
        };
        partnerships.initDynamicComponent(session, null);
        Partnership inbound = new Partnership("registered-inbound");
        inbound.setSenderAS2ID(settings.partnerId());
        inbound.setReceiverAS2ID(settings.selfId());
        inbound.setSenderX509Alias(peerAlias);
        inbound.setReceiverX509Alias("self");
        inbound.setSigningAlgorithm(signAlgorithm(settings.signAlgorithm()));
        partnerships.addPartnership(inbound);
        session.setPartnershipFactory(partnerships);
        DefaultMessageProcessor processor = new DefaultMessageProcessor();
        processor.initDynamicComponent(session, null);
        session.setMessageProcessor(processor);
        AbstractProcessorModule storage = new AbstractProcessorModule() {

            public boolean canHandle(String action, IMessage message, Map<String, Object> options) {
                return IProcessorStorageModule.DO_STORE.equals(action);
            }

            public void handle(String action, IMessage message, Map<String, Object> options) throws AS2Exception {
                boolean signed = message.attrs().getAsBoolean(AS2Message.ATTRIBUTE_RECEIVED_SIGNED, false);
                boolean encrypted = message.attrs().getAsBoolean(AS2Message.ATTRIBUTE_RECEIVED_ENCRYPTED, false);
                if ((settings.requireSigned() && !signed) || (settings.requireEncrypted() && !encrypted))
                    throw new AS2Exception("Inbound message violates signature/encryption policy");
                try (var stream = message.getData().getInputStream()) {
                    byte[] content = stream.readNBytes(MAX_BYTES + 1);
                    checkSize(content);
                    sink.persist(new Received(messageId, content, signed, encrypted));
                } catch (Exception e) {
                    throw new AS2Exception("Payload persistence failed", e);
                }
            }
        };
        storage.initDynamicComponent(session, null);
        processor.addModule(storage);
        AS2ReceiverModule receiver = new AS2ReceiverModule();
        receiver.initDynamicComponent(session, null);
        AS2Message message = new AS2Message();
        headers.forEach((key, values) -> values.forEach(value -> message.headers().addHeader(key, value)));
        AtomicReference<HttpReply> reply = new AtomicReference<>();
        new AS2ReceiverHandler(receiver).handleIncomingMessage("registered-peer", new ByteArrayDataSource(wireData, header(headers, "Content-Type")), message, (status, responseHeaders, body) -> {
            Map<String, List<String>> response = new LinkedHashMap<>();
            for (String line : responseHeaders.getAllHeaderLines(true)) {
                line = line.replaceAll("\\r?\\n[ \\t]+", " ");
                int colon = line.indexOf(':');
                if (colon <= 0)
                    continue;
                // phase2 formats Date using the host locale; HTTP dates must be English/GMT.
                if (line.substring(0, colon).equalsIgnoreCase("Date"))
                    continue;
                response.computeIfAbsent(line.substring(0, colon), k -> new ArrayList<>()).add(line.substring(colon + 1).trim());
            }
            response.put("Date", List.of(DateTimeFormatter.RFC_1123_DATE_TIME.format(ZonedDateTime.now(ZoneOffset.UTC))));
            try (NonBlockingByteArrayOutputStream output = new NonBlockingByteArrayOutputStream()) {
                body.writeTo(output);
                reply.set(new HttpReply(status, response, output.toByteArray()));
            }
        });
        if (reply.get() == null)
            throw new AS2Exception("Receiver did not produce an HTTP response");
        return reply.get();
    }

    /**
     * Destination must already be approved by the caller. No automatic retries.
     */
    public interface ExchangeObserver {
        void request(String messageId);
        void mdn(String messageId, HttpReply reply);
    }
    public SendResult send(URI destination, byte[] payload) throws Exception {
        return send(destination, payload, new ExchangeObserver() {
            public void request(String messageId) {}
            public void mdn(String messageId, HttpReply reply) {}
        });
    }
    public SendResult send(URI destination, byte[] payload, ExchangeObserver observer) throws Exception {
        checkSize(payload);
        return sendRequest(destination,new AS2ClientRequest("EDI payload").setData(payload).setContentType("application/edi-x12"),observer);
    }

    /** FileDataSource streams MIME signing/encryption and HTTP; setData(File) in phase2 would read all bytes. */
    public SendResult sendFile(URI destination, Path payload, ExchangeObserver observer) throws Exception {
        long size=Files.size(payload);
        if(!Files.isRegularFile(payload) || size==0 || size>2L*1024*1024*1024)throw new IllegalArgumentException("AS2 file must be 1 byte to 2GiB");
        var source=new FileDataSource(payload.toFile()) {
            @Override public String getContentType() {return "application/edi-x12";}
        };
        return sendRequest(destination,new AS2ClientRequest("EDI file").setData(new DataHandler(source)).setContentType("application/edi-x12"),observer);
    }

    /** Stable identity supplied by a durable workflow attempt; existing callers keep generated IDs. */
    public SendResult sendFrozen(URI destination, byte[] payload, String messageId, ExchangeObserver observer) throws Exception {
        checkSize(payload);
        if(messageId==null||!messageId.matches("<gw-[a-f0-9]{64}@test.invalid>"))throw new IllegalArgumentException("Invalid frozen workflow Message-ID");
        return sendRequest(destination,new AS2ClientRequest("EDI payload").setData(payload).setContentType("application/edi-x12"),observer,messageId);
    }
    private SendResult sendRequest(URI destination, AS2ClientRequest request, ExchangeObserver observer) throws Exception {
        return sendRequest(destination,request,observer,null);
    }
    private SendResult sendRequest(URI destination, AS2ClientRequest request, ExchangeObserver observer, String frozenMessageId) throws Exception {
        if (destination.getHost() == null || !Set.of("http", "https").contains(destination.getScheme()) || destination.getUserInfo() != null || destination.getFragment() != null)
            throw new IllegalArgumentException("Invalid destination URL");
        settings.selfCertificate().checkValidity();
        settings.partnerCertificate().checkValidity();
        byte[] keyBytes;
        AtomicBoolean micVerified = new AtomicBoolean();
        try (var output = new ByteArrayOutputStream()) {
            keys.store(output, temporaryPassword.toCharArray());
            keyBytes = output.toByteArray();
        }
        AS2ClientSettings clientSettings = new AS2ClientSettings().setPartnershipName("registered-outbound").setKeyStore(EKeyStoreType.PKCS12, keyBytes, temporaryPassword).setSaveKeyStoreChangesToFile(false).setSenderData(settings.selfId(), "as2@example.invalid", "self").setReceiverData(settings.partnerId(), "peer", destination.toString()).setEncryptAndSign(settings.sendEncrypted() ? encryptAlgorithm(settings.encryptAlgorithm()) : null, settings.sendSigned() ? signAlgorithm(settings.signAlgorithm()) : null).setCompress(settings.compress() ? ECompressionType.ZLIB : null, settings.compressBeforeSigning()).setMDNRequested(true).setMDNOptions(settings.signedMdn() ? "signed-receipt-protocol=required, pkcs7-signature; signed-receipt-micalg=required, " + signAlgorithm(settings.signAlgorithm()).getMICAlgorithmID() : null).setConnectTimeout(Timeout.ofMilliseconds(settings.connectTimeoutMs())).setResponseTimeout(Timeout.ofMilliseconds(settings.responseTimeoutMs())).setRetryCount(0).setMICMatchingHandler(new IMICMatchingHandler() {

            public void onMICMatch(IMessage message, String mic) {
                micVerified.set(true);
            }

            public void onMICMismatch(IMessage message, String expected, String actual) throws AS2Exception {
                throw new AS2Exception("MDN MIC is missing or does not match");
            }
        });
        if(frozenMessageId!=null)clientSettings.setMessageIDFormat(frozenMessageId.substring(1,frozenMessageId.length()-1));
        AS2Client client = new AS2Client() {

            @Override
            protected void beforeSend(AS2ClientSettings settings, AS2Session session, IMessage message) {
                observer.request(message.getMessageID());
            }
            protected AS2Session createSession() {
                AS2Session session = super.createSession();
                session.setCryptoVerifyUseCertificateInBodyPart(false);
                return session;
            }
        };
        // phase2's default sender logs and swallows MDN parsing/verification errors.
        // Propagate them so an invalid MDN can never become a successful send result.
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
            protected void receiveSyncMDN(AS2Message message, AS2HttpClient connection,
                    MIC mic, IHTTPIncomingDumper dumper,
                    AS2ResourceHelper resources) throws AS2Exception, IOException {
                int status = connection.getResponseCode();
                super.receiveSyncMDN(message, connection, mic, (headers, body, stub) -> {
                    Map<String,List<String>> values = new LinkedHashMap<>();
                    for (String line : headers) {
                        int colon = line.indexOf(':');
                        if (colon > 0) values.computeIfAbsent(line.substring(0,colon).trim(), k -> new ArrayList<>()).add(line.substring(colon+1).trim());
                    }
                    // Capture exact MIME bytes before any verification or parsing can fail.
                    observer.mdn(message.getMessageID(), new HttpReply(status, values, body.clone()));
                    if (dumper != null) dumper.dumpIncomingRequest(headers,body,stub);
                }, resources);
            }
            @Override
            protected void onReceivedMDNError(AS2Message message, AS2Exception error) throws AS2Exception {
                throw error;
            }
        });
        clientSettings.customHeaders().setHeader("Date", DateTimeFormatter.RFC_1123_DATE_TIME.format(ZonedDateTime.now(ZoneOffset.UTC)));
        if (settings.authorizationHeader() != null && !settings.authorizationHeader().isBlank()) {
            clientSettings.customHeaders().setHeader("Authorization", settings.authorizationHeader());
        }
        AS2ClientResponse response = client.sendSynchronous(clientSettings, request);
        if (response.hasException())
            throw new AS2Exception("AS2 send or MDN validation failed", response.getException());
        if (!response.hasMDN())
            throw new AS2Exception("Requested synchronous MDN was not returned");
        if (!micVerified.get())
            throw new AS2Exception("MDN MIC was not verified");
        String originalId = response.getMDN().attrs().getAsString(AS2MessageMDN.MDNA_ORIG_MESSAGEID);
        if (!response.getOriginalMessageID().equals(originalId))
            throw new AS2Exception("MDN Original-Message-ID does not match");
        boolean signedMdn = response.getMDN().attrs().getAsBoolean(AS2Message.ATTRIBUTE_RECEIVED_SIGNED, false);
        if (settings.signedMdn() && !signedMdn)
            throw new AS2Exception("Requested signed MDN was not returned");
        String disposition = response.getMDNDisposition();
        if (disposition == null || !disposition.matches("(?i).*;\\s*processed\\s*"))
            throw new AS2Exception("Partner returned a negative or unsupported MDN disposition");
        return new SendResult(response.getOriginalMessageID(), response.getMDNDisposition(), response.getMDN().attrs().getAsString(AS2MessageMDN.MDNA_MIC), signedMdn);
    }
}
