package com.yt.ai.infrastructure.transport.as2;

import com.helger.mail.cte.EContentTransferEncoding;
import com.helger.phase2.crypto.*;
import com.helger.phase2.processor.sender.AS2SenderModule;
import com.helger.phase2.util.AS2Helper;
import com.helger.phase2.util.AS2ResourceHelper;
import jakarta.activation.DataHandler;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.util.ByteArrayDataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;

import static com.yt.ai.infrastructure.transport.as2.SynchronousAs2ChannelTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real S/MIME processing without opening any socket or contacting any external service. */
class As2MimeProtocolTest {
    @BeforeAll static void init() throws Exception { identities(); }
    record Wire(Map<String,List<String>> headers, byte[] body) { }
    Wire wire(Identity from, Identity to, ECryptoAlgorithmCrypt crypt, boolean compress,
              boolean sign, boolean encrypt) throws Exception {
        MimeBodyPart source = new MimeBodyPart();
        source.setDataHandler(new DataHandler(new ByteArrayDataSource(PAYLOAD,"application/edi-x12")));
        source.setHeader("Content-Type","application/edi-x12");
        try (AS2ResourceHelper resources = new AS2ResourceHelper()) {
            MimeBodyPart secured = AS2SenderModule.secureMimeBodyPart(source,EContentTransferEncoding.BINARY,
                    compress ? ECompressionType.ZLIB : null,true,part -> {},
                    sign ? ECryptoAlgorithmSign.DIGEST_SHA_256 : null,from.cert(),from.key(),true,false,false,
                    encrypt ? crypt : null,to.cert(),"local-test");
            byte[] body;
            try (var input = secured.getInputStream()) { body = input.readAllBytes(); }
            Map<String,List<String>> headers = new HashMap<>(Map.of("AS2-From",List.of(from.id()),"AS2-To",List.of(to.id()),
                    "Message-ID",List.of("<"+UUID.randomUUID()+"@local.invalid>"),"Content-Type",List.of(secured.getContentType()),
                    "Disposition-Notification-To",List.of("as2@example.invalid"),
                    "Disposition-Notification-Options",List.of("signed-receipt-protocol=required, pkcs7-signature; signed-receipt-micalg=required, sha-256")));
            return new Wire(headers,body);
        }
    }
    @Test void decryptVerifyDecompressAndSignedMdnInBothDirections() throws Exception {
        for (var crypt : List.of(ECryptoAlgorithmCrypt.CRYPT_AES128_CBC,ECryptoAlgorithmCrypt.CRYPT_AES256_CBC,ECryptoAlgorithmCrypt.CRYPT_3DES)) {
            for (boolean compressed : List.of(false,true)) {
                for (boolean reverse : List.of(false,true)) {
                    Identity from = reverse ? b : a, to = reverse ? a : b;
                    Wire wire = wire(from,to,crypt,compressed,true,true);
                    AtomicReference<SynchronousAs2Channel.Received> saved = new AtomicReference<>();
                    var reply = channel(to,from,"AES256_CBC",compressed,true,true,true).receive(wire.headers(),wire.body(),saved::set);
                    reply.headers().forEach((k,v)-> { assertTrue(k.matches("[!#$%&'*+.^_`|~0-9A-Za-z-]+"),"Invalid HTTP header name: "+k); v.forEach(h->assertFalse(h.contains("\r")||h.contains("\n")||h.chars().anyMatch(c->c>255),"Invalid HTTP header value: "+k+" = "+h)); });
                    assertEquals(200,reply.status()); assertArrayEquals(PAYLOAD,saved.get().payload());
                    assertTrue(saved.get().signed()); assertTrue(saved.get().encrypted());
                    String contentType = reply.headers().entrySet().stream().filter(e -> e.getKey().equalsIgnoreCase("Content-Type"))
                            .findFirst().orElseThrow().getValue().get(0);
                    MimeBodyPart mdn = new MimeBodyPart(); mdn.setDataHandler(new DataHandler(new ByteArrayDataSource(reply.body(),contentType)));
                    mdn.setHeader("Content-Type",contentType);
                    assertTrue(AS2Helper.getCryptoHelper().isSigned(mdn));
                    try (AS2ResourceHelper resources = new AS2ResourceHelper()) {
                        MimeBodyPart verified = AS2Helper.getCryptoHelper().verify(mdn,to.cert(),false,false,cert -> {},part -> {},resources);
                        String receipt;
                        try(var input = verified.getInputStream()) { receipt = new String(input.readAllBytes(),StandardCharsets.ISO_8859_1); }
                        assertTrue(receipt.contains("processed")); assertTrue(receipt.contains(wire.headers().get("Message-ID").get(0)));
                        assertTrue(receipt.toLowerCase().contains("received-content-mic"));
                    }
                }
            }
        }
    }
    @Test void failedPersistenceGeneratesNegativeMdn() throws Exception {
        Wire wire = wire(a,b,ECryptoAlgorithmCrypt.CRYPT_AES256_CBC,false,true,true);
        var reply = channel(b,a,"AES256_CBC",false,true,true,true).receive(wire.headers(),wire.body(),r -> {throw new IOException("test storage failure");});
        assertTrue(new String(reply.body(),StandardCharsets.ISO_8859_1).contains("unexpected-processing-error"));
    }
    @Test void wrongKeyAndMissingSignatureOrEncryptionNeverReachSink() throws Exception {
        for (int kind = 0; kind < 3; kind++) {
            Identity from = kind == 0 ? new Identity(a.id(),stranger.key(),stranger.cert()) : a;
            Wire wire = wire(from,b,ECryptoAlgorithmCrypt.CRYPT_AES256_CBC,false,kind != 1,kind != 2);
            AtomicReference<SynchronousAs2Channel.Received> saved = new AtomicReference<>();
            var reply = channel(b,a,"AES256_CBC",false,true,true,true).receive(wire.headers(),wire.body(),saved::set);
            assertNull(saved.get()); assertFalse(new String(reply.body(),StandardCharsets.ISO_8859_1).contains("; processed\r\n"));
        }
    }
    @Test void invalidIdsAsyncAndSizeRejectedBeforeCrypto() throws Exception {
        new SynchronousAs2ChannelTest().rejectUnknownPartnerAsyncAndOversizedPayloadBeforeProcessing();
    }
}
