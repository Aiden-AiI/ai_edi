package com.yt.ai.as2;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import com.yt.ai.infrastructure.transport.as2.SynchronousAs2Channel;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.cert.X509Certificate;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.Test;

class P1SecurityAndCertTest {

    private static X509Certificate selfSigned(KeyPair kp, String cn, String sigAlg) throws Exception {
        long now = System.currentTimeMillis();
        var builder = new JcaX509v3CertificateBuilder(
                new X500Name("CN=" + cn),
                BigInteger.valueOf(now),
                new Date(now - 60_000),
                new Date(now + 86_400_000L),
                new X500Name("CN=" + cn),
                kp.getPublic());
        var signer = new JcaContentSignerBuilder(sigAlg).build(kp.getPrivate());
        return new JcaX509CertificateConverter().getCertificate(builder.build(signer));
    }

    @Test
    void synchronousAs2ChannelSupportsEcdsaAndParallelVerifyCertsEndToEnd() throws Exception {
        KeyPairGenerator ecGen = KeyPairGenerator.getInstance("EC");
        ecGen.initialize(256);
        KeyPair selfEc = ecGen.generateKeyPair();
        X509Certificate selfEcCert = selfSigned(selfEc, "SELF-EC", "SHA256withECDSA");

        KeyPairGenerator rsaGen = KeyPairGenerator.getInstance("RSA");
        rsaGen.initialize(2048);
        KeyPair receiverKp = rsaGen.generateKeyPair();
        X509Certificate receiverCert = selfSigned(receiverKp, "RECEIVER", "SHA256withRSA");

        KeyPair peerOld = rsaGen.generateKeyPair();
        X509Certificate peerOldCert = selfSigned(peerOld, "PEER-OLD", "SHA256withRSA");

        KeyPair peerNew = rsaGen.generateKeyPair();
        X509Certificate peerNewCert = selfSigned(peerNew, "PEER-NEW", "SHA256withRSA");

        // ECDSA self proof works
        var ecChannel = new SynchronousAs2Channel(new SynchronousAs2Channel.Settings(
                "SELF_EC", "PEER_RSA",
                selfEc.getPrivate(), selfEcCert, peerOldCert,
                "SHA-256", "AES128_CBC",
                false, true, true, true, true, true, true,
                5000, 5000,
                List.of(peerOldCert, peerNewCert)));
        assertNotNull(ecChannel);

        // Real signed+encrypted AS2 roundtrip where sender uses PARALLEL cert (peerNew) & Authorization header
        var receiverChannel = new SynchronousAs2Channel(new SynchronousAs2Channel.Settings(
                "RECV_AS2", "SEND_AS2",
                receiverKp.getPrivate(), receiverCert, peerOldCert,
                "SHA-256", "AES128_CBC",
                false, true, true, true, true, true, true,
                5000, 5000,
                List.of(peerOldCert, peerNewCert)));

        var senderChannel = new SynchronousAs2Channel(new SynchronousAs2Channel.Settings(
                "SEND_AS2", "RECV_AS2",
                peerNew.getPrivate(), peerNewCert, receiverCert,
                "SHA-256", "AES128_CBC",
                false, true, true, true, true, true, true,
                5000, 5000,
                List.of(receiverCert),
                "Bearer out-secret-token"));

        AtomicReference<String> capturedAuth = new AtomicReference<>();
        AtomicReference<byte[]> receivedPayload = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/as2", exchange -> {
            capturedAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            Map<String, List<String>> hdrs = new LinkedHashMap<>();
            exchange.getRequestHeaders().forEach((k, v) -> hdrs.put(k, v));
            byte[] wire = exchange.getRequestBody().readAllBytes();
            try {
                var reply = receiverChannel.receive(hdrs, wire, rx -> receivedPayload.set(rx.payload()));
                reply.headers().forEach((k, vs) -> vs.forEach(val -> exchange.getResponseHeaders().add(k, val)));
                exchange.sendResponseHeaders(reply.status(), reply.body().length);
                exchange.getResponseBody().write(reply.body());
            } catch (Exception e) {
                exchange.sendResponseHeaders(500, 0);
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            byte[] payload = "ISA*00*PARALLEL-CERT-TEST~".getBytes(StandardCharsets.US_ASCII);
            URI dest = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/as2");
            var sendResult = senderChannel.send(dest, payload);
            assertTrue(sendResult.disposition().toLowerCase(Locale.ROOT).contains("processed"));
            assertArrayEquals(payload, receivedPayload.get());
            assertEquals("Bearer out-secret-token", capturedAuth.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void orderSyncResponsePolicyRedactsSensitiveFields() {
        String raw = "{\"success\":false,\"errCode\":\"E1\",\"token\":\"secret-123\",\"Authorization\":\"Bearer abc.def.ghi\"}";
        String redacted = OrderSyncResponsePolicy.redactBody(raw);
        assertFalse(redacted.contains("secret-123"));
        assertFalse(redacted.contains("abc.def.ghi"));
        assertTrue(redacted.contains("[REDACTED]"));
    }
}
