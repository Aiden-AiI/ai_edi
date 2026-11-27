package com.yt.ai.as2;

import static org.junit.jupiter.api.Assertions.*;

import com.yt.ai.infrastructure.transport.as2.SynchronousAs2Channel;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.cert.X509Certificate;
import java.util.Date;
import java.util.List;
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
    void synchronousAs2ChannelSupportsEcdsaAndParallelVerifyCerts() throws Exception {
        KeyPairGenerator ecGen = KeyPairGenerator.getInstance("EC");
        ecGen.initialize(256);
        KeyPair selfEc = ecGen.generateKeyPair();
        X509Certificate selfCert = selfSigned(selfEc, "SELF-EC", "SHA256withECDSA");

        KeyPairGenerator rsaGen = KeyPairGenerator.getInstance("RSA");
        rsaGen.initialize(2048);
        KeyPair peerOld = rsaGen.generateKeyPair();
        X509Certificate peerOldCert = selfSigned(peerOld, "PEER-OLD", "SHA256withRSA");

        KeyPair peerNew = rsaGen.generateKeyPair();
        X509Certificate peerNewCert = selfSigned(peerNew, "PEER-NEW", "SHA256withRSA");

        var settings = new SynchronousAs2Channel.Settings(
                "SELF_EC", "PEER_RSA",
                selfEc.getPrivate(), selfCert, peerOldCert,
                "SHA-256", "AES128_CBC",
                false, true, true, true, true, true, true,
                5000, 5000,
                List.of(peerOldCert, peerNewCert));
        var channel = new SynchronousAs2Channel(settings);
        assertNotNull(channel);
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
