package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.helger.mail.cte.EContentTransferEncoding;
import com.helger.phase2.crypto.ECryptoAlgorithmCrypt;
import com.helger.phase2.crypto.ECryptoAlgorithmSign;
import com.helger.phase2.processor.sender.AS2SenderModule;
import com.yt.ai.config.As2Settings;
import com.yt.ai.config.GracefulExecutors;
import com.yt.ai.domain.partner.model.entity.CertificateEntity;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.types.enums.EdiEnum;
import jakarta.mail.internet.InternetHeaders;
import jakarta.mail.internet.MimeBodyPart;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import java.util.Enumeration;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class Pr4SelfCertRotationAndShutdownTest {

    @TempDir
    Path tempDir;

    @Test
    void selfCertificateZeroDowntimeRotationLifecycle() throws Exception {
        PartnerEntity partner = PartnerEntity.builder()
                .partnerCode("ACME")
                .partnerName("ACME Retail")
                .status(EdiEnum.PartnerStatus.ENABLED)
                .mode(EdiEnum.PartnerMode.LIVE)
                .as2Id("ACME_AS2")
                .selfAs2Id("YT_SELF")
                .as2Url("https://partner.example.com/as2")
                .mdnMode(EdiEnum.MdnMode.SYNC)
                .mdnSigned(true)
                .signAlgorithm("SHA-256")
                .encryptAlgorithm("AES256_CBC")
                .compress(false)
                .connectTimeoutMs(3000)
                .readTimeoutMs(5000)
                .build();

        KeyPair partnerKey = generateRsa();
        X509Certificate partnerCert = selfSignedRsa(partnerKey, "CN=Partner");
        String partnerFp = sha256Hex(partnerCert.getEncoded());
        CertificateEntity partnerCertEntity = CertificateEntity.builder()
                .id(1L)
                .partnerCode("ACME")
                .usage(EdiEnum.CertUsage.PARTNER_PUBLIC)
                .fingerprintSha256(partnerFp)
                .certPem(toPem(partnerCert))
                .status(EdiEnum.CertStatus.ACTIVE)
                .build();

        PartnerConfigurationService partnerService = mock(PartnerConfigurationService.class);
        when(partnerService.get("ACME")).thenReturn(partner);
        when(partnerService.list()).thenReturn(List.of(partner));
        when(partnerService.certificates("ACME")).thenReturn(List.of(partnerCertEntity));

        As2Settings settings = new As2Settings();
        settings.setDataDir(tempDir.toString());
        settings.setKeystorePassword("keystore-secret-password-123456");
        settings.setAllowUnsignedInbound(false);
        settings.setAllowUnencryptedInbound(false);
        As2Runtime runtime = new As2Runtime(partnerService, new ObjectMapper(), settings);
        As2Controller controller = new As2Controller(runtime);

        // 1. 初始化本方 ACTIVE 证书（v1）并配置伙伴策略
        As2Runtime.SelfView initial = runtime.create("YT_SELF", "https://self.example.com", null, null);
        X509Certificate selfCertV1 = parsePem(runtime.publicCertificate());
        runtime.savePolicy("ACME", new As2Runtime.Policy(
                false, true, true, true, true, partnerFp, List.of("127.0.0.1/32"), List.of(), null, null, null));

        // 使用 v1 公钥加密的入站报文成功解密
        var respV1 = postEncryptedInbound(controller, partnerKey, partnerCert, selfCertV1, "<rot-v1-a@acme.test>");
        assertEquals(200, respV1.getStatusCode().value());
        assertTrue(new String(respV1.getBody(), StandardCharsets.UTF_8).contains("processed"));

        // 2. Stage NEXT 证书（v2）：激活前，伙伴已提前用 v2 公钥加密仍可成功解密
        As2Runtime.SelfCertificatesView staged = runtime.stageSelfCertificate(null, null, "RSA");
        assertNotNull(staged.next());
        assertEquals("NEXT", staged.next().slot());
        assertNull(staged.previous());
        assertNotEquals(initial.fingerprint(), staged.next().fingerprint());
        X509Certificate selfCertV2 = parsePem(runtime.publicCertificate("next"));

        var respStagedNext = postEncryptedInbound(controller, partnerKey, partnerCert, selfCertV2, "<rot-v2-pre@acme.test>");
        assertEquals(200, respStagedNext.getStatusCode().value());
        assertTrue(new String(respStagedNext.getBody(), StandardCharsets.UTF_8).contains("processed"),
                "NEXT cert must decrypt inbound messages before activation");

        // 3. Activate NEXT -> ACTIVE（v1 自动降级到 PREVIOUS）：v1 与 v2 加密均可解密
        As2Runtime.SelfCertificatesView activated = runtime.activateStagedSelfCertificate();
        assertEquals(staged.next().fingerprint(), activated.active().fingerprint());
        assertNull(activated.next());
        assertNotNull(activated.previous());
        assertEquals(initial.fingerprint(), activated.previous().fingerprint());

        var respAfterActOld = postEncryptedInbound(controller, partnerKey, partnerCert, selfCertV1, "<rot-v1-prev@acme.test>");
        assertEquals(200, respAfterActOld.getStatusCode().value());
        assertTrue(new String(respAfterActOld.getBody(), StandardCharsets.UTF_8).contains("processed"),
                "PREVIOUS cert must still decrypt inbound messages during partner cutover");

        var respAfterActNew = postEncryptedInbound(controller, partnerKey, partnerCert, selfCertV2, "<rot-v2-act@acme.test>");
        assertEquals(200, respAfterActNew.getStatusCode().value());
        assertTrue(new String(respAfterActNew.getBody(), StandardCharsets.UTF_8).contains("processed"));

        // 4. Retire PREVIOUS：旧 v1 证书被彻底收回解密权限，v2 仍正常处理
        As2Runtime.SelfCertificatesView retired = runtime.retirePreviousSelfCertificate();
        assertNull(retired.previous());

        var respRetiredOld = postEncryptedInbound(controller, partnerKey, partnerCert, selfCertV1, "<rot-v1-retired@acme.test>");
        String retiredBody = respRetiredOld.getBody() == null ? "" : new String(respRetiredOld.getBody(), StandardCharsets.UTF_8);
        assertTrue(retiredBody.contains("decryption-failed") || respRetiredOld.getStatusCode().value() >= 400,
                "Retired PREVIOUS cert must fail decryption, got status=" + respRetiredOld.getStatusCode() + " body=" + retiredBody);

        var respAfterRetireNew = postEncryptedInbound(controller, partnerKey, partnerCert, selfCertV2, "<rot-v2-post@acme.test>");
        assertEquals(200, respAfterRetireNew.getStatusCode().value());
        assertTrue(new String(respAfterRetireNew.getBody(), StandardCharsets.UTF_8).contains("processed"));
    }

    @Test
    void weakAndUnsupportedSelfCertificatesRejectedFailClosed() throws Exception {
        PartnerConfigurationService partnerService = mock(PartnerConfigurationService.class);

        As2Settings settings = new As2Settings();
        settings.setDataDir(tempDir.resolve("fail-closed-certs").toString());
        settings.setKeystorePassword("keystore-secret-password-123456");
        As2Runtime runtime = new As2Runtime(partnerService, new ObjectMapper(), settings);

        // 1. phase2-lib 6.2.0 不支持 ECDSA 单证书签名/解密，自动生成 EC 必须 fail-closed 拒绝
        assertThrows(IllegalArgumentException.class,
                () -> runtime.create("YT_ECDSA", "https://self.example.com", null, null, "EC"));
        assertThrows(IllegalArgumentException.class,
                () -> runtime.create("YT_ECDSA", "https://self.example.com", null, null, "ECDSA"));

        // 2. 导入 1024-bit 弱 RSA PKCS12 必须拒绝
        byte[] weakRsaP12 = buildPkcs12(generateRsa(1024), "SHA256withRSA", "p12pass");
        assertThrows(IllegalArgumentException.class,
                () -> runtime.create("YT_WEAK_RSA", "https://self.example.com", weakRsaP12, "p12pass", "RSA"));

        // 3. 导入 SHA1withRSA 弱摘要证书必须拒绝
        byte[] sha1P12 = buildPkcs12(generateRsa(2048), "SHA1withRSA", "p12pass");
        assertThrows(IllegalArgumentException.class,
                () -> runtime.create("YT_SHA1", "https://self.example.com", sha1P12, "p12pass", "RSA"));

        // 4. 合法 RSA-3072 初始化后，stage 也同样拒绝弱证书与 EC
        runtime.create("YT_RSA_OK", "https://self.example.com", null, null, "RSA");
        assertThrows(IllegalArgumentException.class, () -> runtime.stageSelfCertificate(null, null, "EC"));
        assertThrows(IllegalArgumentException.class, () -> runtime.stageSelfCertificate(weakRsaP12, "p12pass", "RSA"));
        assertThrows(IllegalArgumentException.class, () -> runtime.stageSelfCertificate(sha1P12, "p12pass", "RSA"));

        // 5. Controller 拒绝通过 URL 查询串泄露 importPassword，也拒绝未上传文件时提供 importPassword
        As2Controller controller = new As2Controller(runtime);
        MockHttpServletRequest qsReq = new MockHttpServletRequest("POST", "/api/admin/as2/self/certificate/stage");
        qsReq.setQueryString("importPassword=leaked");
        assertThrows(IllegalArgumentException.class,
                () -> controller.stageSelfCertificate(null, "leaked", "RSA", qsReq));
        MockHttpServletRequest noFileReq = new MockHttpServletRequest("POST", "/api/admin/as2/self/certificate/stage");
        assertThrows(IllegalArgumentException.class,
                () -> controller.stageSelfCertificate(null, "orphan-pass", "RSA", noFileReq));
    }

    @Test
    void credentialKeyRotationDoesNotResurrectKeystorePasswordAndValidatesLength() {
        As2Settings settings = new As2Settings();
        settings.setKeystorePassword("keystore-secret-password-123456");
        settings.setCredentialMasterKey("dedicated-master-key-0123456789");
        settings.setCredentialPreviousKey("");
        assertEquals("dedicated-master-key-0123456789", settings.effectiveCredentialKey());
        assertEquals("", settings.effectiveCredentialPreviousKey(),
                "Clearing EDI_CREDENTIAL_PREVIOUS_KEY must deterministically retire old key without resurrecting keystorePassword");

        settings.setCredentialMasterKey("short");
        assertThrows(IllegalArgumentException.class, settings::validate);

        settings.setCredentialMasterKey("dedicated-master-key-0123456789");
        settings.setCredentialPreviousKey("short");
        assertThrows(IllegalArgumentException.class, settings::validate);
    }

    @Test
    void gracefulExecutorsDrainsMultiplePoolsConcurrentlyAndOrdersPostDrain() throws Exception {
        ExecutorService poolA = Executors.newSingleThreadExecutor();
        ExecutorService poolB = Executors.newSingleThreadExecutor();
        ExecutorService leasePool = Executors.newSingleThreadExecutor();
        CountDownLatch started = new CountDownLatch(2);
        AtomicBoolean aDone = new AtomicBoolean(false);
        AtomicBoolean bDone = new AtomicBoolean(false);
        AtomicBoolean leaseAliveDuringWork = new AtomicBoolean(false);

        poolA.submit(() -> {
            started.countDown();
            try {
                Thread.sleep(200L);
                leaseAliveDuringWork.set(!leasePool.isShutdown());
                aDone.set(true);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        poolB.submit(() -> {
            started.countDown();
            try {
                Thread.sleep(200L);
                bDone.set(true);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        assertTrue(started.await(2, TimeUnit.SECONDS));

        long startMs = System.currentTimeMillis();
        boolean clean = GracefulExecutors.drainAll(
                List.of(
                        GracefulExecutors.primary("pool-a", poolA),
                        GracefulExecutors.primary("pool-b", poolB),
                        GracefulExecutors.postDrain("lease-pool", leasePool)),
                5, 2);
        long elapsedMs = System.currentTimeMillis() - startMs;

        assertTrue(clean);
        assertTrue(aDone.get() && bDone.get());
        assertTrue(leaseAliveDuringWork.get(), "postDrain lease renewer must stay alive until primary workers finish");
        assertTrue(leasePool.isTerminated());
        assertTrue(elapsedMs < 1500L, "Concurrent drain should overlap pools rather than serialize");
    }

    @Test
    void deploymentAndDevConfigHardening() throws Exception {
        String startSh = Files.readString(Path.of("../docs/dev-ops/app/start.sh"));
        assertTrue(startSh.lines()
                        .filter(l -> !l.stripLeading().startsWith("#"))
                        .noneMatch(l -> l.contains("docker rm -f")),
                "start.sh must not SIGKILL via docker rm -f");
        assertTrue(startSh.contains("docker stop -t"), "start.sh must gracefully stop old container");
        assertTrue(startSh.contains("127.0.0.1"), "start.sh must default bind host to loopback");
        assertTrue(startSh.contains(":/data/edi"), "start.sh must persist /data/edi volume");
        assertTrue(startSh.contains("EDI_CREDENTIAL_MASTER_KEY"));

        String compose = Files.readString(Path.of("../docs/dev-ops/docker-compose-app.yml"));
        assertTrue(compose.contains("SPRING_PROFILES_ACTIVE=prod"));
        assertTrue(compose.contains("stop_grace_period: 120s"));
        assertTrue(compose.contains("127.0.0.1"));
        assertTrue(compose.contains(":/data/as2"));
        assertTrue(compose.contains(":/data/edi"));
        assertTrue(compose.contains("/readyz"));
        assertTrue(compose.contains("DB_PASSWORD:?"));
        assertTrue(compose.contains("EDI_AS2_KEYSTORE_PASSWORD:?"));

        String upgradeSql = Files.readString(Path.of("../docs/dev-ops/mysql/sql/upgrade-p0.sql"));
        assertTrue(upgradeSql.contains("inflight_idempotency"));
        assertTrue(upgradeSql.contains("fencing_token"));

        String applyScript = Files.readString(Path.of("../scripts/apply-mysql-schema.sh"));
        assertTrue(applyScript.contains("--defaults-extra-file="));
        assertTrue(applyScript.contains("env -u MYSQL_PWD mysql"));

        String devYml = Files.readString(Path.of("src/main/resources/application-dev.yml"));
        assertFalse(devYml.contains("193.112.200.12"), "application-dev.yml must not embed hardcoded public DB IP");
    }

    private org.springframework.http.ResponseEntity<byte[]> postEncryptedInbound(
            As2Controller controller,
            KeyPair partnerKey,
            X509Certificate partnerCert,
            X509Certificate receiverCert,
            String messageId) throws Exception {
        InternetHeaders ih = new InternetHeaders();
        ih.setHeader("Content-Type", "application/edi-x12");
        MimeBodyPart plain = new MimeBodyPart(ih, "ISA*00*          *00*          *ZZ*ACME*ZZ*YT*260101*0000*U*00401*000000001*0*P*>~".getBytes(StandardCharsets.US_ASCII));
        MimeBodyPart secured = AS2SenderModule.secureMimeBodyPart(
                plain,
                EContentTransferEncoding.BINARY,
                null,
                true,
                part -> {},
                ECryptoAlgorithmSign.DIGEST_SHA_256,
                partnerCert,
                partnerKey.getPrivate(),
                true,
                false,
                false,
                ECryptoAlgorithmCrypt.CRYPT_AES256_CBC,
                receiverCert,
                null);

        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        secured.writeTo(raw);
        byte[] fullMime = raw.toByteArray();
        int split = findHeaderBodySplit(fullMime);
        InternetHeaders topHeaders = new InternetHeaders(new ByteArrayInputStream(fullMime, 0, split));
        byte[] wireBody = Arrays.copyOfRange(fullMime, split, fullMime.length);

        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/as2/receive");
        req.setRemoteAddr("127.0.0.1");
        req.setContent(wireBody);
        req.addHeader("AS2-Version", "1.2");
        req.addHeader("AS2-From", "ACME_AS2");
        req.addHeader("AS2-To", "YT_SELF");
        req.addHeader("Message-ID", messageId);
        req.addHeader("Disposition-Notification-To", "as2@acme.test");
        req.addHeader("Disposition-Notification-Options",
                "signed-receipt-protocol=optional, pkcs7-signature; signed-receipt-micalg=optional, sha-256");
        Enumeration<jakarta.mail.Header> en = topHeaders.getAllHeaders();
        while (en.hasMoreElements()) {
            var h = en.nextElement();
            String value = h.getValue().replaceAll("\\r?\\n[ \\t]+", " ").trim();
            req.addHeader(h.getName(), value);
            if ("Content-Type".equalsIgnoreCase(h.getName())) {
                req.setContentType(value);
            }
        }
        return controller.receive(req);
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

    private static KeyPair generateRsa() throws Exception {
        return generateRsa(2048);
    }

    private static KeyPair generateRsa(int bits) throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(bits);
        return gen.generateKeyPair();
    }

    private static byte[] buildPkcs12(KeyPair kp, String sigAlg, String password) throws Exception {
        X500Name name = new X500Name("CN=Test Self");
        var builder = new JcaX509v3CertificateBuilder(
                name,
                new BigInteger(128, new SecureRandom()).add(BigInteger.ONE),
                Date.from(Instant.now().minusSeconds(300)),
                Date.from(Instant.now().plusSeconds(365L * 86400)),
                name,
                kp.getPublic());
        X509Certificate cert = new JcaX509CertificateConverter()
                .getCertificate(builder.build(new JcaContentSignerBuilder(sigAlg).build(kp.getPrivate())));
        java.security.KeyStore ks = java.security.KeyStore.getInstance("PKCS12");
        ks.load(null, password.toCharArray());
        ks.setKeyEntry("self", kp.getPrivate(), password.toCharArray(), new java.security.cert.Certificate[] { cert });
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ks.store(out, password.toCharArray());
        return out.toByteArray();
    }

    private static X509Certificate selfSignedRsa(KeyPair kp, String dn) throws Exception {
        X500Name name = new X500Name(dn);
        var builder = new JcaX509v3CertificateBuilder(
                name,
                new BigInteger(128, new SecureRandom()).add(BigInteger.ONE),
                Date.from(Instant.now().minusSeconds(300)),
                Date.from(Instant.now().plusSeconds(365L * 86400)),
                name,
                kp.getPublic());
        return new JcaX509CertificateConverter()
                .getCertificate(builder.build(new JcaContentSignerBuilder("SHA256withRSA").build(kp.getPrivate())));
    }

    private static X509Certificate parsePem(byte[] pem) throws Exception {
        return (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(pem));
    }

    private static String toPem(X509Certificate cert) throws Exception {
        return "-----BEGIN CERTIFICATE-----\n"
                + Base64.getMimeEncoder(64, new byte[] { 10 }).encodeToString(cert.getEncoded())
                + "\n-----END CERTIFICATE-----\n";
    }

    private static String sha256Hex(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }
}
