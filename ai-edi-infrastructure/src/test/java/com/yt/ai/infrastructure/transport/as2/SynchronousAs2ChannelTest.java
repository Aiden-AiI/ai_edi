package com.yt.ai.infrastructure.transport.as2;

import com.helger.phase2.exception.AS2Exception;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.math.BigInteger;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.*;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "as2.wire-tests", matches = "true")
class SynchronousAs2ChannelTest {
    record Identity(String id, PrivateKey key, X509Certificate cert) { }
    static Identity a, b, stranger;
    static final byte[] PAYLOAD = "ST*850*0001~BEG*00*DS*TEST-ORDER**20261001~SE*3*0001~".getBytes(StandardCharsets.US_ASCII);

    @BeforeAll static void identities() throws Exception {
        a = identity("SELF_TEST"); b = identity("DISTRIBUTOR_TEST"); stranger = identity("UNKNOWN_TEST");
    }
    static Identity identity(String id) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA"); generator.initialize(2048);
        KeyPair pair = generator.generateKeyPair();
        X500Name name = new X500Name("CN=" + id);
        var builder = new JcaX509v3CertificateBuilder(name, new BigInteger(80, new SecureRandom()),
                Date.from(Instant.now().minusSeconds(60)), Date.from(Instant.now().plusSeconds(86400)), name, pair.getPublic());
        var certificate = new JcaX509CertificateConverter().getCertificate(
                builder.build(new JcaContentSignerBuilder("SHA256withRSA").build(pair.getPrivate())));
        return new Identity(id, pair.getPrivate(), certificate);
    }
    static SynchronousAs2Channel channel(Identity self, Identity peer, String crypt, boolean compress,
                                        boolean signed, boolean encrypted, boolean signedMdn) throws Exception {
        return new SynchronousAs2Channel(new SynchronousAs2Channel.Settings(self.id(), peer.id(), self.key(),
                self.cert(), peer.cert(), "SHA-256", crypt, compress, true, signed, encrypted,
                true, true, signedMdn, 3000, 5000));
    }
    static final class Receiver implements AutoCloseable {
        final HttpServer server;
        final AtomicReference<SynchronousAs2Channel.Received> received = new AtomicReference<>();
        final AtomicReference<Throwable> error = new AtomicReference<>();
        Receiver(SynchronousAs2Channel channel, boolean failStore,
                 UnaryOperator<SynchronousAs2Channel.HttpReply> mutate) throws Exception {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/as2", exchange -> {
                try {
                    var reply = channel.receive(exchange.getRequestHeaders(), exchange.getRequestBody().readAllBytes(), message -> {
                        if (failStore) throw new IOException("test disk failure");
                        received.set(message);
                    });
                    reply = mutate.apply(reply);
                    var finalReply = reply;
                    finalReply.headers().forEach((key, values) -> exchange.getResponseHeaders().put(key, values));
                    exchange.sendResponseHeaders(reply.status(), reply.body().length);
                    exchange.getResponseBody().write(reply.body());
                } catch (Throwable e) {
                    error.set(e); exchange.sendResponseHeaders(400, -1);
                } finally { exchange.close(); }
            });
            server.start();
        }
        URI url() { return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/as2"); }
        public void close() { server.stop(0); }
    }
    @Test void signedEncryptedBidirectionalHttpAndMdn() throws Exception {
        for (String algorithm : List.of("AES128_CBC", "AES256_CBC", "3DES")) {
            for (boolean compressed : List.of(false,true)) {
                var first = channel(a,b,algorithm,compressed,true,true,true);
                var second = channel(b,a,algorithm,compressed,true,true,true);
                try (var receiver = new Receiver(second,false, UnaryOperator.identity())) {
                    var sent = first.send(receiver.url(),PAYLOAD);
                    assertNull(receiver.error.get());
                    assertTrue(sent.signedMdn()); assertTrue(sent.disposition().endsWith("processed"));
                    assertNotNull(sent.mic()); assertEquals(sent.messageId(),receiver.received.get().messageId());
                    assertArrayEquals(PAYLOAD,receiver.received.get().payload());
                    assertTrue(receiver.received.get().signed()); assertTrue(receiver.received.get().encrypted());
                }
                try (var receiver = new Receiver(first,false, UnaryOperator.identity())) {
                    second.send(receiver.url(),PAYLOAD);
                    assertArrayEquals(PAYLOAD,receiver.received.get().payload());
                }
            }
        }
    }
    @Test void fileDataSourceRetainsCryptoAndMdnVerification(@TempDir Path directory) throws Exception {
        var file=directory.resolve("inventory.x12");Files.write(file,PAYLOAD);
        try(var receiver=new Receiver(channel(b,a,"AES256_CBC",false,true,true,true),false,UnaryOperator.identity())) {
            var result=channel(a,b,"AES256_CBC",false,true,true,true).sendFile(receiver.url(),file,new SynchronousAs2Channel.ExchangeObserver(){public void request(String id){}public void mdn(String id,SynchronousAs2Channel.HttpReply reply){}});
            assertArrayEquals(PAYLOAD,receiver.received.get().payload());assertTrue(result.signedMdn());
        }
    }
    @Test @EnabledIfSystemProperty(named="inventory846.large-test",matches="true")
    void hundredMiBEncryptedFileStreamsOverHttp(@TempDir Path directory)throws Exception {
        var file=directory.resolve("large.x12");byte[] chunk=new byte[65536];Arrays.fill(chunk,(byte)'A');
        try(var out=Files.newOutputStream(file)){for(int i=0;i<1601;i++)out.write(chunk);}
        var bytes=new AtomicLong();var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/as2",exchange->{try(var in=exchange.getRequestBody()){byte[] buffer=new byte[65536];int n;while((n=in.read(buffer))!=-1)bytes.addAndGet(n);exchange.sendResponseHeaders(500,-1);}finally{exchange.close();}});server.start();
        try {var sender=channel(a,b,"AES256_CBC",false,true,true,true);assertThrows(AS2Exception.class,()->sender.sendFile(URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/as2"),file,new SynchronousAs2Channel.ExchangeObserver(){public void request(String id){}public void mdn(String id,SynchronousAs2Channel.HttpReply reply){}}));assertTrue(bytes.get()>100L*1024*1024,"encrypted HTTP bytes="+bytes.get());System.out.println("846 signed/encrypted file HTTP streamed bytes="+bytes.get());}finally{server.stop(0);}
    }
    @Test void storageFailureNeverReportsSuccessfulMdn() throws Exception {
        try (var receiver = new Receiver(channel(b,a,"AES256_CBC",false,true,true,true),true,UnaryOperator.identity())) {
            assertThrows(AS2Exception.class,() -> channel(a,b,"AES256_CBC",false,true,true,true).send(receiver.url(),PAYLOAD));
            assertNull(receiver.received.get()); assertNull(receiver.error.get());
        }
    }
    @Test void rejectUnsignedOrUnencryptedInbound() throws Exception {
        for (boolean sign : List.of(false,true)) {
            try (var receiver = new Receiver(channel(b,a,"AES256_CBC",false,true,true,true),false,UnaryOperator.identity())) {
                assertThrows(AS2Exception.class, () -> channel(a,b,"AES256_CBC",false,sign,!sign,true).send(receiver.url(),PAYLOAD));
                assertNull(receiver.received.get()); assertNull(receiver.error.get());
            }
        }
    }
    @Test void wrongPartnerPublicKeyCannotVerifySender() throws Exception {
        Identity wrong = new Identity(a.id(),a.key(),stranger.cert());
        try (var receiver = new Receiver(channel(b,wrong,"AES256_CBC",false,true,true,true),false,UnaryOperator.identity())) {
            assertThrows(AS2Exception.class, () -> channel(a,b,"AES256_CBC",false,true,true,true).send(receiver.url(),PAYLOAD));
            assertNull(receiver.received.get()); assertNull(receiver.error.get());
        }
    }
    @Test void micMismatchAndWrongOriginalMessageIdAreRejected() throws Exception {
        for (String field : List.of("Received-content-MIC", "Original-Message-ID")) {
            try (var receiver = new Receiver(channel(b,a,"AES256_CBC",false,true,true,false),false,reply -> {
                String body = new String(reply.body(),StandardCharsets.ISO_8859_1);
                String replacement = field.equals("Received-content-MIC") ? "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=, sha-256" : "<different@example.invalid>";
                String changed = body.replaceAll("(?im)"+field+":[^\\r\\n]*",field+": "+replacement);
                assertNotEquals(body,changed);
                return new SynchronousAs2Channel.HttpReply(reply.status(),reply.headers(),changed.getBytes(StandardCharsets.ISO_8859_1));
            })) {
                var captured=new AtomicReference<SynchronousAs2Channel.HttpReply>();
                assertThrows(AS2Exception.class, () -> channel(a,b,"AES256_CBC",false,true,true,false).send(receiver.url(),PAYLOAD,new SynchronousAs2Channel.ExchangeObserver() {
                    public void request(String messageId) {assertNotNull(messageId);}
                    public void mdn(String messageId,SynchronousAs2Channel.HttpReply reply) {captured.set(reply);}
                }));
                assertNotNull(captured.get());assertEquals(200,captured.get().status());
                assertTrue(new String(captured.get().body(),StandardCharsets.ISO_8859_1).contains(field));
                assertNotNull(receiver.received.get()); assertNull(receiver.error.get());
            }
        }
    }
    @Test void rejectUnknownPartnerAsyncAndOversizedPayloadBeforeProcessing() throws Exception {
        var channel = channel(b,a,"AES256_CBC",false,true,true,true);
        Map<String,List<String>> headers = new HashMap<>(Map.of("AS2-From",List.of(a.id()),"AS2-To",List.of(b.id()),
                "Message-ID",List.of("<test@example.invalid>"),"Content-Type",List.of("application/edi-x12")));
        headers.put("AS2-From",List.of("UNKNOWN"));
        assertThrows(IllegalArgumentException.class,() -> channel.receive(headers,PAYLOAD,r -> fail()));
        headers.put("AS2-From",List.of(a.id())); headers.put("Receipt-Delivery-Option",List.of("https://example.invalid/mdn"));
        assertThrows(UnsupportedOperationException.class,() -> channel.receive(headers,PAYLOAD,r -> fail()));
        assertThrows(IllegalArgumentException.class,() -> channel.receive(headers,new byte[SynchronousAs2Channel.MAX_BYTES+1],r -> fail()));
    }
}
