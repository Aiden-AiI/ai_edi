package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.helger.mail.cte.EContentTransferEncoding;
import com.helger.phase2.crypto.BCCryptoHelper;
import com.helger.phase2.crypto.ECompressionType;
import com.helger.phase2.crypto.ECryptoAlgorithmCrypt;
import com.helger.phase2.crypto.ECryptoAlgorithmSign;
import com.helger.phase2.processor.sender.AS2SenderModule;
import com.sun.net.httpserver.HttpServer;
import com.yt.ai.config.As2Settings;
import com.yt.ai.config.OpsSettings;
import com.yt.ai.domain.as2.model.As2AsyncMdnModels.AsyncMdnStatus;
import com.yt.ai.domain.as2.model.As2AsyncMdnModels.MdnOutboxStatus;
import com.yt.ai.domain.as2.service.As2CallbackUrlPolicy;
import com.yt.ai.domain.partner.adapter.repository.IPartnerRepository;
import com.yt.ai.domain.partner.model.entity.CertificateEntity;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.infrastructure.adapter.repository.AlertRepository;
import com.yt.ai.infrastructure.adapter.repository.As2AsyncMdnRepository;
import com.yt.ai.infrastructure.adapter.repository.ExceptionHubRepository;
import com.yt.ai.infrastructure.dao.AlertMapper;
import com.yt.ai.infrastructure.dao.As2AsyncMdnMapper;
import com.yt.ai.infrastructure.dao.ExceptionHubMapper;
import com.yt.ai.ops.AlertDispatchService;
import com.yt.ai.ops.As2AsyncMdnCoordinator;
import com.yt.ai.ops.ExceptionHubService;
import com.yt.ai.types.enums.EdiEnum;
import jakarta.mail.internet.InternetHeaders;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMultipart;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.Enumeration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class As2AsyncMdnAndStreamingTest {

    @TempDir
    Path tempDir;

    private final ObjectMapper json = new ObjectMapper();
    private DriverManagerDataSource dataSource;
    private As2AsyncMdnRepository asyncMdnRepo;
    private ExceptionHubRepository exceptionRepo;
    private ExceptionHubService exceptionHub;
    private AlertDispatchService alertService;
    private IPartnerRepository partnerRepo;
    private PartnerConfigurationService partnerService;
    private As2Settings settings;
    private As2Runtime runtime;
    private As2Controller controller;
    private HttpServer partnerServer;

    private KeyPair partnerActiveKey;
    private X509Certificate partnerActiveCert;
    private String partnerActiveFp;
    private KeyPair partnerParallelKey;
    private X509Certificate partnerParallelCert;
    private String partnerParallelFp;

    private final AtomicReference<Map<String, List<String>>> capturedPartnerHeaders = new AtomicReference<>();
    private final AtomicReference<byte[]> capturedMdnCallbackBody = new AtomicReference<>();
    private final AtomicInteger mdnCallbackCount = new AtomicInteger();

    private PartnerEntity currentPartner;
    private final List<CertificateEntity> partnerCerts = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:as2_p01_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa",
                "");
        var mdnMapper = new As2AsyncMdnMapper(dataSource, json, true);
        asyncMdnRepo = new As2AsyncMdnRepository(mdnMapper);
        var excMapper = new ExceptionHubMapper(dataSource, true);
        exceptionRepo = new ExceptionHubRepository(excMapper);
        var alertMapper = new AlertMapper(dataSource, true);
        var alertRepo = new AlertRepository(alertMapper);
        var vault = new AiSecretVault("0123456789abcdef0123456789abcdef");
        alertService = new AlertDispatchService(alertRepo, List.of(), vault, json, new OpsSettings());
        exceptionHub = new ExceptionHubService(exceptionRepo, alertService);

        partnerActiveKey = generateRsaKeyPair();
        partnerActiveCert = selfSigned(partnerActiveKey, "CN=Partner Active");
        partnerActiveFp = sha256Hex(partnerActiveCert.getEncoded());

        partnerParallelKey = generateRsaKeyPair();
        partnerParallelCert = selfSigned(partnerParallelKey, "CN=Partner Parallel");
        partnerParallelFp = sha256Hex(partnerParallelCert.getEncoded());

        partnerServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        partnerServer.createContext("/as2/receive", exchange -> {
            Map<String, List<String>> hdrs = new LinkedHashMap<>();
            exchange.getRequestHeaders().forEach((k, v) -> hdrs.put(k, new ArrayList<>(v)));
            capturedPartnerHeaders.set(hdrs);
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(202, -1);
            exchange.close();
        });
        partnerServer.createContext("/partner/mdn", exchange -> {
            capturedMdnCallbackBody.set(exchange.getRequestBody().readAllBytes());
            mdnCallbackCount.incrementAndGet();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        partnerServer.start();
        int port = partnerServer.getAddress().getPort();

        currentPartner = PartnerEntity.builder()
                .partnerCode("ACME")
                .partnerName("ACME Retail")
                .status(EdiEnum.PartnerStatus.ENABLED)
                .mode(EdiEnum.PartnerMode.LIVE)
                .as2Id("ACME_AS2")
                .selfAs2Id("YT_SELF")
                .as2Url("http://127.0.0.1:" + port + "/as2/receive")
                .mdnMode(EdiEnum.MdnMode.ASYNC)
                .mdnSigned(true)
                .signAlgorithm("SHA-256")
                .encryptAlgorithm("AES256_CBC")
                .compress(true)
                .connectTimeoutMs(5000)
                .readTimeoutMs(5000)
                .isaQualifier("ZZ")
                .isaId("ACMEISA")
                .gsId("ACMEGS")
                .selfIsaQualifier("ZZ")
                .selfIsaId("YTSELFISA")
                .selfGsId("YTSELFGS")
                .x12Version("00401")
                .gsVersion("004010")
                .usageIndicator("T")
                .elementSeparator('*')
                .segmentTerminator('~')
                .componentSeparator('>')
                .build();

        partnerCerts.add(CertificateEntity.builder()
                .id(1L)
                .partnerCode("ACME")
                .usage(EdiEnum.CertUsage.PARTNER_PUBLIC)
                .status(EdiEnum.CertStatus.ACTIVE)
                .fingerprintSha256(partnerActiveFp)
                .certPem(toPem(partnerActiveCert))
                .build());
        partnerCerts.add(CertificateEntity.builder()
                .id(2L)
                .partnerCode("ACME")
                .usage(EdiEnum.CertUsage.PARTNER_PUBLIC)
                .status(EdiEnum.CertStatus.PARALLEL)
                .fingerprintSha256(partnerParallelFp)
                .certPem(toPem(partnerParallelCert))
                .build());

        partnerService = mock(PartnerConfigurationService.class);
        when(partnerService.get("ACME")).thenAnswer(inv -> currentPartner);
        when(partnerService.list()).thenAnswer(inv -> List.of(currentPartner));
        when(partnerService.certificates("ACME")).thenAnswer(inv -> new ArrayList<>(partnerCerts));

        settings = new As2Settings();
        settings.setDataDir(tempDir.resolve("as2-data").toString());
        settings.setKeystorePassword("0123456789abcdef0123456789abcdef");
        settings.setReceiveConcurrency(4);
        settings.setAsyncMdnTimeoutMinutes(15);
        settings.setMaxInboundBytes(256 * 1024);
        settings.setMaxDecompressedBytes(512 * 1024);

        runtime = new As2Runtime(partnerService, json, settings);
        runtime.attachAsyncMdnRepository(asyncMdnRepo);
        runtime.attachExceptionHub(exceptionHub);
        runtime.create("YT_SELF", "https://edi.yt.example", null, null);
        runtime.savePolicy("ACME", new As2Runtime.Policy(
                true,
                true,
                true,
                true,
                true,
                partnerActiveFp,
                List.of("127.0.0.1/32"),
                List.of("http://127.0.0.1:" + port + "/partner/mdn"),
                512L * 1024));
        controller = new As2Controller(runtime, settings, null);
    }

    @AfterEach
    void tearDown() {
        if (partnerServer != null) {
            partnerServer.stop(0);
        }
    }

    @Test
    void outboundAsyncMdnLifecycleWithParallelCertAndIdempotentCallback() throws Exception {
        byte[] sampleX12 = com.yt.ai.domain.translation.service.X12TestMessageGenerator.generate(
                        currentPartner, com.yt.ai.domain.translation.service.X12TestMessageGenerator.Direction.OUTBOUND)
                .content()
                .getBytes(StandardCharsets.UTF_8);

        AtomicReference<String> upstreamState = new AtomicReference<>("");
        runtime.registerUpstreamListener((partnerCode, eventId, verified, targetJobStatus, detail) ->
                upstreamState.set(targetJobStatus));

        var sendEvent = runtime.send("ACME", sampleX12, true);
        assertEquals("WAITING_MDN", sendEvent.status());
        assertNotNull(sendEvent.messageId());

        // Outbound HTTP included Receipt-Delivery-Option pointing to /api/as2/mdn
        String rdo = capturedPartnerHeaders.get().entrySet().stream()
                .filter(e -> e.getKey().equalsIgnoreCase("Receipt-Delivery-Option"))
                .flatMap(e -> e.getValue().stream())
                .findFirst()
                .orElse("");
        assertEquals("https://edi.yt.example/api/as2/mdn", rdo);

        var pending = asyncMdnRepo.findByEventId(sendEvent.id()).orElseThrow();
        assertEquals(AsyncMdnStatus.WAITING_MDN, pending.status());
        assertFalse(pending.expectedMic().isBlank());

        // 1) Unsigned MDN when partner requires signed MDN -> rejected 400 and keeps WAITING_MDN intact!
        var unsignedMdn = buildRawMdn(
                pending.messageId(),
                "automatic-action/MDN-sent-automatically; processed",
                pending.expectedMic(),
                null,
                null);
        var badUnsigned = postMdnToController(unsignedMdn, "127.0.0.1");
        assertEquals(400, badUnsigned.getStatusCode().value());
        assertEquals(AsyncMdnStatus.WAITING_MDN, asyncMdnRepo.findByEventId(sendEvent.id()).orElseThrow().status());

        // 2) Signed with PARALLEL rotated partner certificate -> accepted 200 and transitions to MDN_VERIFIED + SENT!
        var parallelSignedMdn = buildRawMdn(
                pending.messageId(),
                "automatic-action/MDN-sent-automatically; processed",
                pending.expectedMic(),
                partnerParallelCert,
                partnerParallelKey.getPrivate());
        var okResp = postMdnToController(parallelSignedMdn, "127.0.0.1");
        assertEquals(200, okResp.getStatusCode().value());
        assertEquals(AsyncMdnStatus.MDN_VERIFIED, asyncMdnRepo.findByEventId(sendEvent.id()).orElseThrow().status());
        assertEquals("MDN_VERIFIED", runtime.event("ACME", sendEvent.id()).status());
        assertEquals("SENT", upstreamState.get());

        // 3) Duplicate callback replay -> idempotent 200 OK
        upstreamState.set("UNCHANGED");
        var replayResp = postMdnToController(parallelSignedMdn, "127.0.0.1");
        assertEquals(200, replayResp.getStatusCode().value());
        assertEquals("UNCHANGED", upstreamState.get());
    }

    @Test
    void tamperedMicAndTimeoutTransitionFailClosedWithoutAutoResend() throws Exception {
        byte[] sampleX12 = com.yt.ai.domain.translation.service.X12TestMessageGenerator.generate(
                        currentPartner, com.yt.ai.domain.translation.service.X12TestMessageGenerator.Direction.OUTBOUND)
                .content()
                .getBytes(StandardCharsets.UTF_8);

        // Case A: Tampered MIC
        var send1 = runtime.send("ACME", sampleX12, true);
        var pending1 = asyncMdnRepo.findByEventId(send1.id()).orElseThrow();
        var badMicMdn = buildRawMdn(
                pending1.messageId(),
                "automatic-action/MDN-sent-automatically; processed",
                "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=, sha-256",
                partnerActiveCert,
                partnerActiveKey.getPrivate());
        var resp = postMdnToController(badMicMdn, "127.0.0.1");
        assertEquals(200, resp.getStatusCode().value());
        assertEquals(AsyncMdnStatus.MDN_NEGATIVE, asyncMdnRepo.findByEventId(send1.id()).orElseThrow().status());
        assertEquals("MDN_NEGATIVE", runtime.event("ACME", send1.id()).status());

        // Case B: Timeout scanner marks WAITING_MDN -> MDN_TIMEOUT and UNCONFIRMED
        var send2 = runtime.send("ACME", sampleX12, true);
        Clock futureClock = Clock.fixed(Instant.now().plus(Duration.ofMinutes(20)), ZoneOffset.UTC);
        var coordinator = new As2AsyncMdnCoordinator(
                asyncMdnRepo, runtime, exceptionHub, alertService, java.net.http.HttpClient.newHttpClient(), futureClock);
        int expired = coordinator.scanExpiredWaitingMdns();
        assertEquals(1, expired);
        assertEquals(AsyncMdnStatus.MDN_TIMEOUT, asyncMdnRepo.findByEventId(send2.id()).orElseThrow().status());
        assertEquals("UNCONFIRMED", runtime.event("ACME", send2.id()).status());
    }

    @Test
    void inboundAsyncMdnEnforcesSsrfAllowlistAndDeliversViaOutbox() throws Exception {
        // SSRF unit checks
        assertThrows(SecurityException.class, () ->
                As2CallbackUrlPolicy.validateAllowedCallback("http://169.254.169.254/latest/meta-data", List.of("http://169.254.169.254/")));
        assertThrows(SecurityException.class, () ->
                As2CallbackUrlPolicy.validateAllowedCallback("https://evil.example/as2/mdn", List.of("https://partner.example/as2/mdn")));

        X509Certificate selfCert = parsePem(new String(runtime.publicCertificate(), StandardCharsets.US_ASCII));
        byte[] inboundPayload = com.yt.ai.domain.translation.service.X12TestMessageGenerator.generate(
                        currentPartner, com.yt.ai.domain.translation.service.X12TestMessageGenerator.Direction.INBOUND)
                .content()
                .getBytes(StandardCharsets.UTF_8);

        // 1) Unallowlisted callback URL is blocked with HTTP 403
        var blockedPacket = buildInboundAs2Packet(
                inboundPayload,
                "<ssrf-test-1@acme.test>",
                "https://attacker.evil.invalid/mdn",
                partnerActiveCert,
                partnerActiveKey.getPrivate(),
                selfCert,
                true);
        var blockedResp = postInboundToController(blockedPacket);
        assertEquals(403, blockedResp.getStatusCode().value());

        // 2) Allowlisted callback URL returns HTTP 200 immediately and delivers signed MDN via outbox worker
        int port = partnerServer.getAddress().getPort();
        String allowedUrl = "http://127.0.0.1:" + port + "/partner/mdn";
        var validPacket = buildInboundAs2Packet(
                inboundPayload,
                "<async-in-1@acme.test>",
                allowedUrl,
                partnerActiveCert,
                partnerActiveKey.getPrivate(),
                selfCert,
                true);
        var okResp = postInboundToController(validPacket);
        assertEquals(200, okResp.getStatusCode().value());

        var coordinator = new As2AsyncMdnCoordinator(asyncMdnRepo, runtime, exceptionHub, alertService);
        int delivered = coordinator.deliverOutboundAsyncMdns();
        assertEquals(1, delivered);
        assertEquals(1, mdnCallbackCount.get());
        assertNotNull(capturedMdnCallbackBody.get());
        assertTrue(new String(capturedMdnCallbackBody.get(), StandardCharsets.ISO_8859_1).contains("Original-Message-ID: <async-in-1@acme.test>"));
        var dueAfter = asyncMdnRepo.findDueOutbox(System.currentTimeMillis() + 600_000, 10);
        assertTrue(dueAfter.isEmpty());
        var outboxRow = asyncMdnRepo.findOutboxByEventId(
                com.yt.ai.infrastructure.transport.as2.As2FileStore.hash("ACME\n<async-in-1@acme.test>".getBytes(StandardCharsets.UTF_8)))
                .orElseThrow();
        assertEquals(MdnOutboxStatus.SENT, outboxRow.status());
    }

    @Test
    void streamingInboundBlocksZlibDecompressionBombWithHttp413() throws Exception {
        X509Certificate selfCert = parsePem(new String(runtime.publicCertificate(), StandardCharsets.US_ASCII));
        // 1.2 MiB highly repetitive data compresses to ~2 KiB (< 512 KiB wire limit)
        // but expands to 1.2 MiB (> 512 KiB maxDecompressedBytes limit)!
        byte[] bombPayload = "ISA*00*          *00*          *ZZ*ACMEISA        *ZZ*YTSELFISA      *260101*1200*U*00401*000000001*0*T*>~"
                .repeat(12_000)
                .getBytes(StandardCharsets.US_ASCII);
        assertTrue(bombPayload.length > 1_000_000);

        var bombPacket = buildInboundAs2Packet(
                bombPayload,
                "<zlib-bomb-1@acme.test>",
                null,
                partnerActiveCert,
                partnerActiveKey.getPrivate(),
                selfCert,
                true);
        assertTrue(bombPacket.body.length < 64 * 1024, "Compressed wire size should be tiny: " + bombPacket.body.length);

        var resp = postInboundToController(bombPacket);
        assertEquals(413, resp.getStatusCode().value());
    }

    private record RawHttpPacket(Map<String, String> headers, byte[] body) {}

    private org.springframework.http.ResponseEntity<byte[]> postMdnToController(RawHttpPacket packet, String remoteIp) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/as2/mdn");
        req.setRemoteAddr(remoteIp);
        packet.headers.forEach(req::addHeader);
        req.setContent(packet.body);
        return controller.receiveAsyncMdn(req);
    }

    private org.springframework.http.ResponseEntity<byte[]> postInboundToController(RawHttpPacket packet) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/as2/receive");
        req.setRemoteAddr("127.0.0.1");
        packet.headers.forEach(req::addHeader);
        req.setContent(packet.body);
        return controller.receive(req);
    }

    private RawHttpPacket buildInboundAs2Packet(
            byte[] payload,
            String messageId,
            String receiptDeliveryOption,
            X509Certificate senderCert,
            PrivateKey senderKey,
            X509Certificate receiverCert,
            boolean compress) throws Exception {
        InternetHeaders ih = new InternetHeaders();
        ih.setHeader("Content-Type", "application/edi-x12");
        MimeBodyPart dataPart = new MimeBodyPart(ih, payload);
        MimeBodyPart secured = AS2SenderModule.secureMimeBodyPart(
                dataPart,
                EContentTransferEncoding.BINARY,
                compress ? ECompressionType.ZLIB : null,
                true,
                part -> {},
                ECryptoAlgorithmSign.DIGEST_SHA_256,
                senderCert,
                senderKey,
                true,
                false,
                false,
                ECryptoAlgorithmCrypt.CRYPT_AES256_CBC,
                receiverCert,
                null);
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        secured.writeTo(raw);
        // Strip top MIME headers from body and pass them as HTTP headers
        byte[] fullMime = raw.toByteArray();
        int split = findHeaderBodySplit(fullMime);
        InternetHeaders topHeaders = new InternetHeaders(new java.io.ByteArrayInputStream(fullMime, 0, split));
        byte[] wireBody = java.util.Arrays.copyOfRange(fullMime, split, fullMime.length);

        Map<String, String> httpHeaders = new LinkedHashMap<>();
        httpHeaders.put("AS2-Version", "1.2");
        httpHeaders.put("AS2-From", "ACME_AS2");
        httpHeaders.put("AS2-To", "YT_SELF");
        httpHeaders.put("Message-ID", messageId);
        if (receiptDeliveryOption != null) {
            httpHeaders.put("Receipt-Delivery-Option", receiptDeliveryOption);
            httpHeaders.put("Disposition-Notification-To", "as2@acme.test");
            httpHeaders.put("Disposition-Notification-Options",
                    "signed-receipt-protocol=required, pkcs7-signature; signed-receipt-micalg=required, sha-256");
        }
        Enumeration<jakarta.mail.Header> en = topHeaders.getAllHeaders();
        while (en.hasMoreElements()) {
            var h = en.nextElement();
            httpHeaders.put(h.getName(), h.getValue().replaceAll("\\r?\\n[ \\t]+", " ").trim());
        }
        return new RawHttpPacket(httpHeaders, wireBody);
    }

    private RawHttpPacket buildRawMdn(
            String originalMessageId,
            String disposition,
            String mic,
            X509Certificate signerCert,
            PrivateKey signerKey) throws Exception {
        MimeMultipart report = new MimeMultipart("report; report-type=disposition-notification");
        MimeBodyPart textPart = new MimeBodyPart();
        textPart.setText("AS2 Async MDN Receipt", StandardCharsets.UTF_8.name());
        report.addBodyPart(textPart);

        String dispFields = "Reporting-UA: ACME-AS2\r\n"
                + "Original-Recipient: rfc822; YT_SELF\r\n"
                + "Final-Recipient: rfc822; YT_SELF\r\n"
                + "Original-Message-ID: " + originalMessageId + "\r\n"
                + "Disposition: " + disposition + "\r\n"
                + (mic == null ? "" : "Received-Content-MIC: " + mic + "\r\n");
        InternetHeaders dispPartHeaders = new InternetHeaders();
        dispPartHeaders.setHeader("Content-Type", "message/disposition-notification");
        dispPartHeaders.setHeader("Content-Transfer-Encoding", "7bit");
        MimeBodyPart dispPart = new MimeBodyPart(dispPartHeaders, dispFields.getBytes(StandardCharsets.US_ASCII));
        report.addBodyPart(dispPart);

        MimeBodyPart reportBodyPart = new MimeBodyPart();
        reportBodyPart.setContent(report);
        reportBodyPart.setHeader("Content-Type", report.getContentType());

        MimeBodyPart finalPart = reportBodyPart;
        if (signerCert != null && signerKey != null) {
            finalPart = new BCCryptoHelper().sign(
                    reportBodyPart,
                    signerCert,
                    signerKey,
                    ECryptoAlgorithmSign.DIGEST_SHA_256,
                    true,
                    false,
                    false,
                    EContentTransferEncoding.BINARY);
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        finalPart.writeTo(out);
        byte[] full = out.toByteArray();
        int split = findHeaderBodySplit(full);
        InternetHeaders parsedHeaders = new InternetHeaders(new java.io.ByteArrayInputStream(full, 0, split));
        byte[] body = java.util.Arrays.copyOfRange(full, split, full.length);

        Map<String, String> httpHeaders = new LinkedHashMap<>();
        httpHeaders.put("AS2-Version", "1.2");
        httpHeaders.put("AS2-From", "ACME_AS2");
        httpHeaders.put("AS2-To", "YT_SELF");
        httpHeaders.put("Message-ID", "<mdn-" + UUID.randomUUID() + "@acme.test>");
        Enumeration<jakarta.mail.Header> en = parsedHeaders.getAllHeaders();
        while (en.hasMoreElements()) {
            var h = en.nextElement();
            httpHeaders.put(h.getName(), h.getValue().replaceAll("\\r?\\n[ \\t]+", " ").trim());
        }
        return new RawHttpPacket(httpHeaders, body);
    }

    private static int findHeaderBodySplit(byte[] mime) {
        for (int i = 0; i + 3 < mime.length; i++) {
            if (mime[i] == '\r' && mime[i + 1] == '\n' && mime[i + 2] == '\r' && mime[i + 3] == '\n') {
                return i + 4;
            }
            if (mime[i] == '\n' && mime[i + 1] == '\n') {
                return i + 2;
            }
        }
        throw new IllegalStateException("MIME header/body separator not found");
    }

    private static KeyPair generateRsaKeyPair() throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        return gen.generateKeyPair();
    }

    private static X509Certificate selfSigned(KeyPair pair, String dn) throws Exception {
        X500Name subject = new X500Name(dn);
        var builder = new JcaX509v3CertificateBuilder(
                subject,
                new BigInteger(128, new SecureRandom()).add(BigInteger.ONE),
                Date.from(Instant.now().minusSeconds(300)),
                Date.from(Instant.now().plusSeconds(365L * 86400)),
                subject,
                pair.getPublic());
        return new JcaX509CertificateConverter()
                .getCertificate(builder.build(new JcaContentSignerBuilder("SHA256withRSA").build(pair.getPrivate())));
    }

    private static String sha256Hex(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }

    private static String toPem(X509Certificate cert) throws Exception {
        return "-----BEGIN CERTIFICATE-----\n"
                + Base64.getMimeEncoder(64, new byte[] { 10 }).encodeToString(cert.getEncoded())
                + "\n-----END CERTIFICATE-----\n";
    }

    private static X509Certificate parsePem(String pem) throws Exception {
        return (X509Certificate) java.security.cert.CertificateFactory.getInstance("X.509")
                .generateCertificate(new java.io.ByteArrayInputStream(pem.getBytes(StandardCharsets.US_ASCII)));
    }
}
