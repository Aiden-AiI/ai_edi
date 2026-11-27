package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.helger.mail.cte.EContentTransferEncoding;
import com.helger.phase2.crypto.*;
import com.helger.phase2.processor.sender.AS2SenderModule;
import com.sun.net.httpserver.HttpServer;
import com.yt.ai.Application;
import com.yt.ai.domain.as2.adapter.repository.IAs2ExchangeRepository;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.domain.translation.model.valobj.X12Segment;
import com.yt.ai.domain.translation.service.ITranslationService;
import com.yt.ai.domain.translation.service.X12TestMessageGenerator;
import com.yt.ai.domain.translation.service.ack.FunctionalAck997Builder;
import com.yt.ai.infrastructure.adapter.repository.As2ExchangeRepository;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import com.yt.ai.infrastructure.transport.as2.SynchronousAs2Channel;
import com.yt.ai.order855.Order855Service;
import com.yt.ai.order856.Order856Service;
import com.yt.ai.types.enums.EdiEnum;
import jakarta.activation.DataHandler;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.util.ByteArrayDataSource;
import java.io.*;
import java.lang.management.ManagementFactory;
import java.math.BigInteger;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.*;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.jcajce.*;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.*;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes=Application.class,properties={
  "spring.main.allow-circular-references=false",
  "spring.datasource.url=jdbc:h2:mem:as2_api;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
  "spring.datasource.driver-class-name=org.h2.Driver","spring.datasource.username=sa","spring.datasource.password=",
  "spring.sql.init.mode=always","spring.sql.init.schema-locations=file:../docs/dev-ops/mysql/sql/ai_edi.sql",
  "logging.config=classpath:logback-test.xml","edi.as2.keystore-password=only-for-as2-test-password",
  "edi.as2.allow-empty-cidr=false","edi.as2.allow-unsigned-inbound=false","edi.as2.allow-unencrypted-inbound=false"})
@ActiveProfiles("dev") @AutoConfigureMockMvc
class As2ApiTest {
    static final Path DIR;
    static {try{DIR=Files.createTempDirectory("as2-api-test-");}catch(Exception e){throw new RuntimeException(e);}}
    @DynamicPropertySource static void directory(DynamicPropertyRegistry r){r.add("edi.as2.data-dir",DIR::toString);}
    @Autowired MockMvc mvc; @Autowired ObjectMapper json; @Autowired As2Runtime runtime;
    @Autowired Order850Runtime orders;
    @Autowired Order850Database database;
    @Autowired AiEvidenceRepository evidence;
    record Identity(String id,PrivateKey key,X509Certificate cert) { }
    static Identity self,peer;
    static Identity generate(String id)throws Exception {
        var g=KeyPairGenerator.getInstance("RSA");g.initialize(2048);var pair=g.generateKeyPair();var name=new X500Name("CN="+id);
        var b=new JcaX509v3CertificateBuilder(name,new BigInteger(90,new SecureRandom()),Date.from(Instant.now().minusSeconds(60)),Date.from(Instant.now().plusSeconds(86400)),name,pair.getPublic());
        return new Identity(id,pair.getPrivate(),new JcaX509CertificateConverter().getCertificate(b.build(new JcaContentSignerBuilder("SHA256withRSA").build(pair.getPrivate()))));
    }
    @BeforeAll static void certificates()throws Exception {self=generate("APP_TEST");peer=generate("BRIDGE_TEST");}
    @BeforeEach void identity()throws Exception {
        evidence.repair();
        if(runtime.self().configured())return;
        var ks=KeyStore.getInstance("PKCS12");ks.load(null,"import-pass".toCharArray());ks.setKeyEntry("test",self.key(),"import-pass".toCharArray(),new Certificate[]{self.cert()});
        var out=new ByteArrayOutputStream();ks.store(out,"import-pass".toCharArray());
        mvc.perform(multipart("/api/admin/as2/self").file(new MockMultipartFile("file","self.p12","application/octet-stream",out.toByteArray())).param("as2Id",self.id()).param("publicBaseUrl","https://edi.example.invalid/").param("importPassword","import-pass"))
          .andExpect(status().isOk()).andExpect(jsonPath("$.data.configured").value(true)).andExpect(jsonPath("$.data.publicBaseUrl").value("https://edi.example.invalid"))
          .andExpect(jsonPath("$.data.receiveUrl").value("https://edi.example.invalid/api/as2/receive")).andExpect(jsonPath("$.data.encryptedKeyStore").doesNotExist());
    }
    String partner(String code,String url)throws Exception {
        // One registered identity pair per test: use a distinct peer ID with the same test certificate.
        String peerId=peer.id()+"_"+code;
        ObjectNode p=json.createObjectNode().put("partnerCode",code).put("partnerName","知行之桥测试")
            .put("status","ENABLED").put("mode","SHADOW").put("as2Id",peerId).put("selfAs2Id",self.id()).put("as2Url",url)
            .put("signAlgorithm","SHA-256").put("encryptAlgorithm","AES256_CBC").put("compress",true).put("mdnMode","SYNC").put("mdnSigned",true)
            .put("connectTimeoutMs",3000).put("readTimeoutMs",5000).put("isaQualifier","ZZ").put("isaId",peerId).put("selfIsaQualifier","ZZ").put("selfIsaId","APP_TEST")
            .put("gsId",peerId).put("selfGsId","APP_TEST").put("x12Version","00401").put("gsVersion","004010").put("usageIndicator","T").put("elementSeparator","*").put("segmentTerminator","~").put("componentSeparator",">");
        mvc.perform(post("/api/admin/partners").contentType(MediaType.APPLICATION_JSON).content(p.toString())).andExpect(status().isCreated());
        mvc.perform(multipart("/api/admin/partners/"+code+"/certificates").file(new MockMultipartFile("file","peer.cer","application/octet-stream",peer.cert().getEncoded()))).andExpect(status().isCreated());
        String fingerprint=As2FileStore.hash(peer.cert().getEncoded());
        var policy=new As2Runtime.Policy(true,true,true,true,true,fingerprint,List.of("127.0.0.1/32"));
        mvc.perform(put("/api/admin/as2/partners/"+code+"/policy").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(policy))).andExpect(status().isOk());return peerId;
    }
    record Wire(String contentType,byte[] body) { }
    Wire wire(byte[] payload,boolean signed)throws Exception {
        var part=new MimeBodyPart();part.setDataHandler(new DataHandler(new ByteArrayDataSource(payload,"application/edi-x12")));part.setHeader("Content-Type","application/edi-x12");
        var secured=AS2SenderModule.secureMimeBodyPart(part,EContentTransferEncoding.BINARY,ECompressionType.ZLIB,true,p->{},signed?ECryptoAlgorithmSign.DIGEST_SHA_256:null,peer.cert(),peer.key(),true,false,false,ECryptoAlgorithmCrypt.CRYPT_AES256_CBC,self.cert(),"test");
        try(var in=secured.getInputStream()){return new Wire(secured.getContentType(),in.readAllBytes());}
    }
    MockHttpServletRequestBuilder incoming(String from,String id,Wire wire) {
        return post("/api/as2/receive").header("AS2-From",from).header("AS2-To",self.id()).header("Message-ID",id)
          .header("Disposition-Notification-To","as2@example.invalid").header("Disposition-Notification-Options","signed-receipt-protocol=required, pkcs7-signature; signed-receipt-micalg=required, sha-256")
          .contentType(wire.contentType()).content(wire.body());
    }
    @Autowired X12Runtime x12Runtime;
    @Autowired X12ProtocolStore x12Protocol;
    @Autowired ITranslationService translation;
    @Autowired PartnerConfigurationService partners;
    @Test void legacyIntakeRemainsDisabledInFullApplication() throws Exception {
        for (String route : List.of("/as2", "/as2/receive", "/api/shadow/inbound")) {
            mvc.perform(post(route).param("partnerCode", "UNKNOWN")
                    .header("AS2-From", "FORGED").header("AS2-To", "FORGED")
                    .contentType("application/edi-x12").content("ISA*forged~"))
                .andExpect(status().isForbidden());
        }
    }

    @Test void signedEncrypted997ArrivingThroughSameAs2EndpointUpdatesOutbound856Receipt() throws Exception {
        String code="AW",from=partner(code,"https://example.invalid/as2");
        x12Runtime.configure(code,new X12Runtime.Configuration(false,true,30));
        var outbound=translation.wrapOutbound(partners.get(code),EdiEnum.DocType.ASN_856,List.of(X12Segment.of("BSN","00","ASN1","20261006","2153")));
        var out=new ByteArrayOutputStream();translation.writeTo(outbound,out);x12Protocol.outgoing(code,"ACKWIRE-event",out.toByteArray());
        var files=new As2FileStore(DIR,json);
        files.write("events/ACKWIRE-event.json",new As2Runtime.Event("ACKWIRE-event",code,"OUT","original","SENDING",Instant.now().toString(),"test send intent","",out.size()));
        new As2ExchangeRepository(DIR,json).saveOutbound(new IAs2ExchangeRepository.Outbound("ACKWIRE-event",code,null,"original",Instant.now().toString(),out.toByteArray()));
        var remote=PartnerEntity.builder().partnerCode(code).selfIsaQualifier("ZZ").isaQualifier("ZZ").selfIsaId(from).isaId(self.id()).selfGsId(from).gsId(self.id()).x12Version("00401").gsVersion("004010").usageIndicator("T").elementSeparator('*').segmentTerminator('~').componentSeparator('>').build();
        var ack=translation.wrapOutbound(remote,EdiEnum.DocType.FUNCTIONAL_ACK_997,FunctionalAck997Builder.build(outbound,List.of()));
        var bytes=new ByteArrayOutputStream();translation.writeTo(ack,bytes);
        mvc.perform(incoming(from,"<ackwire-997@example.invalid>",wire(bytes.toByteArray(),true))).andExpect(status().isOk());
        long deadline=System.currentTimeMillis()+5000;
        while(System.currentTimeMillis()<deadline&&!x12Runtime.records(code).stream().anyMatch(r->r.sourceId().equals("ACKWIRE-event")&&r.status().equals("ACK_RECEIVED"))) {x12Runtime.poll();Thread.sleep(50);}
        mvc.perform(get("/api/admin/x12/acks").param("events","ACKWIRE-event")).andExpect(status().isOk()).andExpect(jsonPath("$.data.ACKWIRE-event.status").value("ACK_RECEIVED")).andExpect(jsonPath("$.data.ACKWIRE-event.groups[0].functionalId").value("SH"));
        String ackSource=As2FileStore.hash((code+"\n<ackwire-997@example.invalid>").getBytes(StandardCharsets.UTF_8));
        var raw=mvc.perform(get("/api/admin/as2/partners/"+code+"/events/ACKWIRE-event/trace/raw").param("entry","payload:"+ackSource)).andExpect(status().isOk()).andReturn();
        assertArrayEquals(bytes.toByteArray(),Base64.getDecoder().decode(json.readTree(raw.getResponse().getContentAsString()).at("/data/base64").asText()));
        assertFalse(x12Runtime.records(code).stream().anyMatch(r->r.status().equals("ACK_SENT")));
    }
    @Test void workflowDraftPublishAndConfirmationNavigationUseRealBindings() throws Exception {
        partner("WF", "https://example.invalid/as2");
        String base = "/api/admin/workflows/partners/WF";
        String graph = """
                {"name":"855 自定义组装","documentType":"855","nodes":[
                 {"id":"send","port":"AS2","label":"回传伙伴","x":500,"y":80},
                 {"id":"receive","port":"WEBHOOK","label":"订单通知","x":0,"y":80},
                 {"id":"map","port":"MAP","label":"855映射","x":250,"y":80},
                 {"id":"convert","port":"X12","label":"信封组装","x":500,"y":80}],
                 "edges":[{"source":"receive","target":"map"},{"source":"map","target":"convert"},{"source":"convert","target":"send"}]}
                """;
        String save = "{\"revision\":0,\"graph\":" + graph + "}";
        mvc.perform(put(base + "/855/design").contentType(MediaType.APPLICATION_JSON).content(save))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.revision").value(1));
        mvc.perform(get(base)).andExpect(status().isOk()).andExpect(jsonPath("$.data[1].installed").value(false));
        mvc.perform(put(base + "/855/design").contentType(MediaType.APPLICATION_JSON).content(save)).andExpect(status().isConflict());
        mvc.perform(post(base + "/855/validate").contentType(MediaType.APPLICATION_JSON).content(graph))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.executable").value(true));
        mvc.perform(post(base + "/855/publish").contentType(MediaType.APPLICATION_JSON).content("{\"revision\":1}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.revision").value(2));
        mvc.perform(get(base)).andExpect(status().isOk()).andExpect(jsonPath("$.data[1].installed").value(true))
                .andExpect(jsonPath("$.data[1].nodes[0]").value("WEBHOOK"));
        mvc.perform(get("/api/admin/as2/partners/WF/order855/map")).andExpect(status().isOk()).andExpect(jsonPath("$.data.outputFormat").value("X12业务段"));
        String mapBase = "/api/admin/as2/partners/WF/workflows/855/mapping";
        var mappingBody = mvc.perform(get(mapBase)).andExpect(status().isOk()).andExpect(jsonPath("$.data.outputFormat").value("X12"))
                .andReturn().getResponse().getContentAsString();
        var mapJson = new ObjectMapper();
        var draft = mapJson.readTree(mappingBody).path("data");
        mvc.perform(put(mapBase).contentType(MediaType.APPLICATION_JSON).content(draft.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.revision").value(1));
        mvc.perform(put(mapBase).contentType(MediaType.APPLICATION_JSON).content(draft.toString())).andExpect(status().isBadRequest());
        var sourceSample = getClass().getResourceAsStream("/order855/confirmation.json").readAllBytes();
        mvc.perform(multipart(mapBase + "/source-template").file(new MockMultipartFile("file", "855.json", "application/json", sourceSample)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.sourceXml").value(Matchers.containsString("OrderConfirmation")));
        mvc.perform(multipart(mapBase + "/target-template").file(new MockMultipartFile("file", "855.x12", "text/plain", "BAK*00*AC*~PO1*1*1~CTT*1~".getBytes(StandardCharsets.UTF_8))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.template.PO1Loop[0].PO1.PO102").value("1"));
        mvc.perform(multipart(mapBase + "/preview").file(new MockMultipartFile("file", "855.json", "application/json", sourceSample)).param("rules", draft.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.output").value(Matchers.containsString("BAK*00*AC*5843944")));
        mvc.perform(get("/api/admin/as2/partners/WF/order855/jobs")).andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(0));

        mvc.perform(get("/api/admin/as2/partners/WF/order855/config")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enabled").value(false)).andExpect(jsonPath("$.data.autoSend").value(false));
        mvc.perform(put(base + "/855").contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false,\"revision\":1}"))
                .andExpect(status().isOk());
        mvc.perform(put(base + "/855/design").contentType(MediaType.APPLICATION_JSON).content("{\"revision\":2,\"graph\":" + graph + "}"))
                .andExpect(status().isOk());
        mvc.perform(post(base + "/855/publish").contentType(MediaType.APPLICATION_JSON).content("{\"revision\":3}"))
                .andExpect(status().isOk());
        mvc.perform(get(base)).andExpect(jsonPath("$.data[1].enabled").value(false));
        mvc.perform(get("/api/admin/as2/partners/WF/order855/jobs")).andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(0));
        // P0-2: 810 is now a formal production workflow and can be published.
        String invoice = graph.replace("855", "810");
        mvc.perform(put(base + "/810/design").contentType(MediaType.APPLICATION_JSON).content("{\"revision\":0,\"graph\":" + invoice + "}"))
                .andExpect(status().isOk());
        mvc.perform(post(base + "/810/publish").contentType(MediaType.APPLICATION_JSON).content("{\"revision\":1}"))
                .andExpect(status().isOk());
        // Verify an unimplemented draft workflow (940) still cannot be published.
        String draft940 = graph.replace("855", "940");
        mvc.perform(put(base + "/940/design").contentType(MediaType.APPLICATION_JSON).content("{\"revision\":0,\"graph\":" + draft940 + "}"))
                .andExpect(status().isOk());
        mvc.perform(post(base + "/940/publish").contentType(MediaType.APPLICATION_JSON).content("{\"revision\":1}"))
                .andExpect(status().isBadRequest());
        mvc.perform(get(base)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.code == '810')]").value(Matchers.hasSize(1)))
                .andExpect(jsonPath("$.data[?(@.code == '810')].installed").value(Matchers.contains(true)))
                .andExpect(jsonPath("$.data[?(@.code == '940')]").value(Matchers.hasSize(1)))
                .andExpect(jsonPath("$.data[?(@.code == '940')].installed").value(Matchers.contains(false)))
                .andExpect(jsonPath("$.data[?(@.code == '940')].enabled").value(Matchers.contains(false)))
                .andExpect(jsonPath("$.data[?(@.code == '940')].nodes").value(Matchers.contains(Matchers.empty())))
                .andExpect(jsonPath("$.data[?(@.code == '846')]").value(Matchers.hasSize(1)))
                .andExpect(jsonPath("$.data[?(@.code == '846')].installed").value(Matchers.contains(false)))
                .andExpect(jsonPath("$.data[?(@.code == '846')].enabled").value(Matchers.contains(false)))
                .andExpect(jsonPath("$.data[?(@.code == '846')].nodes")
                        .value(Matchers.contains(
                                Matchers.contains("WEBHOOK", "CSV", "MAP", "X12", "AS2"))));
    }
    @Test void receiveDurablyDeduplicateAndRejectConflictOrUnsigned()throws Exception {
        String from=partner("IN","https://example.invalid/as2");byte[] payload="AS2 TEST FILE".getBytes(StandardCharsets.US_ASCII);Wire w=wire(payload,true);
        String id="<inbound-app-test@example.invalid>";
        byte[] first=mvc.perform(incoming(from,id,w)).andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("multipart/signed")).andReturn().getResponse().getContentAsByteArray();
        byte[] second=mvc.perform(incoming(from,id,w)).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();assertArrayEquals(first,second);
        mvc.perform(get("/api/admin/as2/partners/IN/events")).andExpect(jsonPath("$.data.length()").value(2)).andExpect(jsonPath("$.data[0].status").value("DUPLICATE_RECEIVED"));
        for(var event:runtime.events("IN")) {
            var raw=mvc.perform(get("/api/admin/as2/partners/IN/events/"+event.id()+"/trace/raw").param("entry","mdn:"+event.id())).andExpect(status().isOk()).andReturn();
            assertArrayEquals(first,Base64.getDecoder().decode(json.readTree(raw.getResponse().getContentAsString()).at("/data/base64").asText()));
        }
        assertEquals(2,runtime.events("IN").stream().map(As2Runtime.Event::id).distinct().count());
        assertEquals(1,runtime.events("IN").stream().filter(e->"RECEIVED".equals(e.status())).count());
        assertTrue(runtime.events("IN").get(0).detail().contains("关联原报文记录"));
        assertTrue(Files.exists(new As2FileStore(DIR,new ObjectMapper()).pathForRead("inbox/"+As2FileStore.hash(("IN\n"+id).getBytes(StandardCharsets.UTF_8))+".json")));
        var reply=mvc.perform(incoming(from,id,wire("DIFFERENT".getBytes(),true))).andReturn().getResponse();
        assertTrue(reply.getContentAsString().contains("unexpected-processing-error"));
        reply=mvc.perform(incoming(from,"<unsigned@example.invalid>",wire(payload,false))).andReturn().getResponse();
        assertTrue(reply.getContentAsString().contains("unexpected-processing-error"));
        mvc.perform(incoming(from,"<ip@example.invalid>",w).with(r->{r.setRemoteAddr("192.0.2.10");return r;})).andExpect(status().isForbidden());
        assertEquals(5,runtime.events("IN").size());
        assertEquals(2,runtime.events("IN").stream().filter(e->"MDN_NEGATIVE".equals(e.status())).count());
        assertEquals(1,runtime.events("IN").stream().filter(e->"RECEIVE_FAILED".equals(e.status())).count());
        mvc.perform(get("/api/admin/as2/self")).andExpect(jsonPath("$.data.fingerprint").isNotEmpty()).andExpect(jsonPath("$.data.encryptedKeyStore").doesNotExist());
        assertArrayEquals(self.cert().getEncoded(),((X509Certificate)CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(runtime.publicCertificate()))).getEncoded());
        // The encrypted key and payload survive construction of a new runtime, simulating restart.
        var fresh=new As2Runtime(null,json,DIR.toString(),"only-for-as2-test-password");assertEquals(self.id(),fresh.self().as2Id());
    }
    @Test void rejectedRequestsAreRecordedIndependently()throws Exception {
        String from=partner("R","https://example.invalid/as2");
        String id="<busy-api@example.invalid>";
        Wire w=wire("AS2 TEST".getBytes(StandardCharsets.UTF_8),true);
        String key=As2FileStore.hash((from+"\n"+id).getBytes(StandardCharsets.UTF_8));
        String owner="rejection-test";
        assertTrue(database.acquireReceive(key,owner,120000));
        try{
            for(int i=0;i<2;i++)mvc.perform(incoming(from,id,w)).andExpect(status().isServiceUnavailable());
        }finally{database.releaseSlots(owner);}
        mvc.perform(incoming(from,"<large-api@example.invalid>",w).with(request->{
            request.setContent(new byte[SynchronousAs2Channel.MAX_BYTES+1]);return request;
        })).andExpect(status().isPayloadTooLarge());
        assertEquals(3,runtime.events("R").size());
        assertEquals(3,runtime.events("R").stream().map(As2Runtime.Event::id).distinct().count());
        assertTrue(runtime.events("R").stream().allMatch(e->"RECEIVE_REJECTED".equals(e.status())));
    }
    @Test void inbound850CreatesOrderAndPreviewDoesNotPush()throws Exception {
        String from=partner("PO","https://example.invalid/as2");
        mvc.perform(put("/api/admin/as2/partners/PO/order850/config").contentType(MediaType.APPLICATION_JSON)
            .content("{\"enabled\":false,\"endpoint\":\"https://example.invalid/orders\",\"distributorId\":\"DIST\",\"country\":\"US\",\"token\":\"dummy-test-token\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.tokenConfigured").value(true)).andExpect(jsonPath("$.data.token").doesNotExist());
        byte[] payload=runtime.testMessage("PO",X12TestMessageGenerator.Direction.INBOUND).content().getBytes(StandardCharsets.UTF_8);
        mvc.perform(multipart("/api/admin/as2/partners/PO/order850/preview").file(new MockMultipartFile("file","850.edi","application/edi-x12",payload)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.orders[0].json.yt_order.distributor_id").value("DIST"));
        assertTrue(orders.jobs("PO").isEmpty());
        mvc.perform(incoming(from,"<order850-api@example.invalid>",wire(payload,true))).andExpect(status().isOk());orders.poll();orders.awaitIdle();
        mvc.perform(get("/api/admin/as2/partners/PO/order850/jobs")).andExpect(jsonPath("$.data.length()").value(1)).andExpect(jsonPath("$.data[0].status").value("PAUSED"));
        mvc.perform(get("/api/admin/as2/partners/PO/order850/sources")).andExpect(jsonPath("$.data[0].status").value("PARSED"));
        mvc.perform(get("/api/admin/order850/jobs").param("partner","PO").param("page","1").param("size","1"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1)).andExpect(jsonPath("$.data.items.length()").value(1)).andExpect(jsonPath("$.data.counts.PAUSED").value(1));
        mvc.perform(get("/api/admin/order850/sources").param("partner","PO").param("page","2").param("size","1"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1)).andExpect(jsonPath("$.data.items.length()").value(0));
        byte[] repeat=mvc.perform(incoming(from,"<order850-api@example.invalid>",wire(payload,true))).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        assertTrue(repeat.length>0);orders.poll();orders.awaitIdle();
        assertEquals(1,orders.jobs("PO").size());
        assertEquals(1,orders.sources("PO").size());
        var duplicatePage=runtime.eventsPage("PO","IN","850",null,"DUPLICATE_RECEIVED",1,20);
        assertEquals(1,duplicatePage.total());
        assertFalse(duplicatePage.items().get(0).metadata().orderNumbers().isEmpty());
        mvc.perform(get("/api/admin/order850/runs/"+orders.sources("PO").get(0).id()).param("partner","PO"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.steps").isArray());
        mvc.perform(get("/api/admin/order850/metrics")).andExpect(status().isOk()).andExpect(jsonPath("$.data.globalLimit").value(8));
    }
    @Test void updatePublicAddressPreservesIdentityAndRejectsInvalidAddress()throws Exception {
        var before=runtime.self();byte[] certificate=runtime.publicCertificate();
        var stored=json.readTree(Files.readString(DIR.resolve("identity.json")));
        try {
            mvc.perform(put("/api/admin/as2/self/address").contentType(MediaType.APPLICATION_JSON)
                .content("{\"publicBaseUrl\":\"https://tunnel.example.invalid/\"}"))
              .andExpect(status().isOk()).andExpect(jsonPath("$.data.publicBaseUrl").value("https://tunnel.example.invalid"))
              .andExpect(jsonPath("$.data.receiveUrl").value("https://tunnel.example.invalid/api/as2/receive"))
              .andExpect(jsonPath("$.data.as2Id").value(before.as2Id()))
              .andExpect(jsonPath("$.data.fingerprint").value(before.fingerprint()))
              .andExpect(jsonPath("$.data.encryptedKeyStore").doesNotExist());
            assertEquals(stored.get("encryptedKeyStore"),json.readTree(Files.readString(DIR.resolve("identity.json"))).get("encryptedKeyStore"));
            var fresh=new As2Runtime(null,json,DIR.toString(),"only-for-as2-test-password");
            assertEquals("https://tunnel.example.invalid/api/as2/receive",fresh.self().receiveUrl());
            assertArrayEquals(certificate,fresh.publicCertificate());
            mvc.perform(put("/api/admin/as2/self/address").contentType(MediaType.APPLICATION_JSON)
                .content("{\"publicBaseUrl\":\"https://example.invalid/api/as2/receive\"}"))
              .andExpect(status().isBadRequest());
            assertEquals(fresh.self().receiveUrl(),runtime.self().receiveUrl());
            mvc.perform(put("/api/admin/as2/self/address").with(r->{r.setRemoteAddr("192.0.2.5");return r;})
                .contentType(MediaType.APPLICATION_JSON).content("{\"publicBaseUrl\":\"https://example.invalid\"}"))
              .andExpect(status().isForbidden());
        } finally {runtime.updatePublicAddress(before.publicBaseUrl());}
    }
    @Test void generateTestMessageWithoutSending()throws Exception {
        String peerId=partner("GEN","https://example.invalid/as2");
        mvc.perform(post("/api/admin/as2/partners/GEN/test-message"))
          .andExpect(status().isOk()).andExpect(jsonPath("$.data.senderId").value("APP_TEST"))
          .andExpect(jsonPath("$.data.receiverId").value(peerId)).andExpect(jsonPath("$.data.direction").value("OUTBOUND"));
        mvc.perform(post("/api/admin/as2/partners/GEN/test-message").param("direction","INBOUND"))
          .andExpect(status().isOk()).andExpect(jsonPath("$.data.senderId").value(peerId))
          .andExpect(jsonPath("$.data.receiverId").value("APP_TEST"));
        mvc.perform(post("/api/admin/as2/partners/GEN/test-message").param("direction","INVALID"))
          .andExpect(status().isBadRequest());
        assertTrue(runtime.events("GEN").isEmpty());
    }
    @Test void adminExposureAndCidrValidation()throws Exception {
        mvc.perform(get("/api/admin/as2/self").with(r->{r.setRemoteAddr("192.0.2.5");return r;})).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/partners").header("X-Forwarded-For","127.0.0.1")).andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/as2/self").header("Origin","https://evil.example")).andExpect(status().isForbidden());
        assertTrue(As2Runtime.matchesCidr("192.0.2.10","192.0.2.0/24"));assertFalse(As2Runtime.matchesCidr("192.0.3.10","192.0.2.0/24"));
        assertTrue(As2Runtime.matchesCidr("::1","::1/128"));assertThrows(IllegalArgumentException.class,()->As2Runtime.matchesCidr("127.0.0.1","abcdef"));
    }
    @Test @EnabledIfSystemProperty(named="as2.wire-tests",matches="true")
    void sendThroughApplicationAndVerifySignedMdnOverHttp()throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        String from=partner("OUT","http://127.0.0.1:"+server.getAddress().getPort()+"/as2");
        var receiver=new SynchronousAs2Channel(new SynchronousAs2Channel.Settings(from,self.id(),peer.key(),peer.cert(),self.cert(),"SHA-256","AES256_CBC",true,true,true,true,true,true,true,3000,5000));
        var received=new AtomicReference<byte[]>();
        var actualMdn=new AtomicReference<byte[]>();
        server.createContext("/as2",exchange->{try {
            var reply=receiver.receive(exchange.getRequestHeaders(),exchange.getRequestBody().readAllBytes(),r->received.set(r.payload()));
            actualMdn.set(reply.body());
            reply.headers().forEach((key,values)->exchange.getResponseHeaders().put(key,values));exchange.sendResponseHeaders(reply.status(),reply.body().length);exchange.getResponseBody().write(reply.body());
        }catch(Exception e){exchange.sendResponseHeaders(500,-1);}finally{exchange.close();}});server.start();
        byte[] payload="TEST THROUGH REAL HTTP".getBytes(StandardCharsets.US_ASCII);
        try {
            mvc.perform(multipart("/api/admin/as2/partners/OUT/send-test").file(new MockMultipartFile("file","test.txt","application/octet-stream",payload)).param("confirmed","false")).andExpect(status().isBadRequest());
            mvc.perform(multipart("/api/admin/as2/partners/OUT/send-test").file(new MockMultipartFile("file","test.txt","application/octet-stream",payload)).param("confirmed","true"))
              .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("MDN_VERIFIED")).andExpect(jsonPath("$.data.messageId").isNotEmpty());assertArrayEquals(payload,received.get());
            mvc.perform(multipart("/api/admin/as2/partners/OUT/send-test").file(new MockMultipartFile("file","test.txt","application/octet-stream",payload)).param("confirmed","true"))
              .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("MDN_VERIFIED"));
            String event=runtime.events("OUT").get(0).id();
            var trace=mvc.perform(get("/api/admin/as2/partners/OUT/events/"+event+"/trace")).andExpect(status().isOk()).andReturn();
            assertTrue(trace.getResponse().getContentAsString().contains("MDN_VERIFIED"));
            var raw=mvc.perform(get("/api/admin/as2/partners/OUT/events/"+event+"/trace/raw").param("entry","mdn:"+event)).andExpect(status().isOk()).andReturn();
            assertArrayEquals(actualMdn.get(),Base64.getDecoder().decode(json.readTree(raw.getResponse().getContentAsString()).at("/data/base64").asText()));
            mvc.perform(get("/api/admin/as2/partners/OUT/events/"+event+"/trace/raw").param("entry","mdn:unrelated")).andExpect(status().isNotFound());
            assertEquals(2,runtime.events("OUT").size());
            assertEquals(2,runtime.events("OUT").stream().map(As2Runtime.Event::id).distinct().count());
        }finally{server.stop(0);}
    }
    @Test @EnabledIfSystemProperty(named="edi.load-tests",matches="true")
    void concurrentSignedEncryptedMdnBenchmark()throws Exception {
        String from=partner("L","https://example.invalid/as2");
        byte[] payload=runtime.testMessage("L",X12TestMessageGenerator.Direction.INBOUND).content().getBytes(StandardCharsets.UTF_8);
        Wire secured=wire(payload,true);var pool=Executors.newFixedThreadPool(8);var timings=new CopyOnWriteArrayList<Long>();
        long start=System.nanoTime();long peak=ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
        try{var tasks=new ArrayList<Future<?>>();for(int i=0;i<96;i++){int n=i;tasks.add(pool.submit(()->{try{long t=System.nanoTime();mvc.perform(incoming(from,"<load-mdn-"+n+"@test.invalid>",secured)).andExpect(status().isOk());timings.add(TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-t));}catch(Exception e){throw new RuntimeException(e);}}));}for(var task:tasks){task.get();peak=Math.max(peak,ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed());}}
        finally{pool.shutdownNow();}
        double seconds=(System.nanoTime()-start)/1e9;
        var events=runtime.events("L");assertEquals(96,events.size());
        assertEquals(96,events.stream().filter(e->"RECEIVED".equals(e.status())).count());
        assertEquals(96,events.stream().map(As2Runtime.Event::messageId).distinct().count());
        var sorted=timings.stream().sorted().toList();String result=String.format(Locale.ROOT,"{\"messages\":96,\"concurrency\":8,\"seconds\":%.3f,\"throughputMessagesPerSecond\":%.2f,\"mdnP50Ms\":%d,\"mdnP95Ms\":%d,\"observedHeapPeakMiB\":%.2f}",seconds,96/seconds,sorted.get(47),sorted.get(91),peak/1048576.0);
        var report=(ObjectNode)new ObjectMapper().readTree(result);
        report.put("requests",timings.size());report.put("qps",Math.round(timings.size()/seconds*100.0)/100.0);
        report.put("mdnP99Ms",sorted.get((int)Math.ceil(sorted.size()*.99)-1));
        report.put("mdnAverageMs",Math.round(sorted.stream().mapToLong(Long::longValue).average().orElse(0)*100.0)/100.0);
        report.put("successfulResponses",timings.size());report.put("verifiedPersistedReceives",events.size());
        report.put("logicalProcessors",Runtime.getRuntime().availableProcessors());
        report.put("javaVersion",System.getProperty("java.version"));report.put("architecture",System.getProperty("os.arch"));
        report.put("scope","MockMvc in-process AS2 requests; signed encrypted compressed payload; unique Message-ID; excludes public network and sender encryption time");
        result=new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(report);
        Files.createDirectories(Path.of("target/performance"));Files.writeString(Path.of("target/performance/as2-mdn-load.json"),result);System.out.println("AS2_MDN_BENCHMARK "+result);
    }


    @Autowired Order855Service confirmations;
    @Autowired PartnerConfigurationService partnerConfigurations;
    @Test @EnabledIfSystemProperty(named="as2.wire-tests",matches="true")
    void production855WebhookToSignedEncryptedAs2AndVerifiedMdn() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        String from=partner("CF","http://127.0.0.1:"+server.getAddress().getPort()+"/as2");
        var p=partnerConfigurations.get("CF");p.setUsageIndicator("P");partnerConfigurations.update("CF",p);
        var receiver=new SynchronousAs2Channel(new SynchronousAs2Channel.Settings(from,self.id(),peer.key(),peer.cert(),self.cert(),"SHA-256","AES256_CBC",true,true,true,true,true,true,true,3000,5000));
        var received=new AtomicReference<byte[]>();
        var count=new AtomicInteger();
        server.createContext("/as2",exchange->{try {
            var reply=receiver.receive(exchange.getRequestHeaders(),exchange.getRequestBody().readAllBytes(),r->{received.set(r.payload());count.incrementAndGet();});
            reply.headers().forEach((key,values)->exchange.getResponseHeaders().put(key,values));exchange.sendResponseHeaders(reply.status(),reply.body().length);exchange.getResponseBody().write(reply.body());
        }catch(Exception e){exchange.sendResponseHeaders(500,-1);}finally{exchange.close();}});server.start();
        try {
            String token="test855webhooktoken0123456789abcdef";
            confirmations.attachWorkflow("CF");
            confirmations.configure("CF",new Order855Service.ConfigurationInput(true,true,token));
            String body=new String(getClass().getResourceAsStream("/order855/confirmation.json").readAllBytes(),StandardCharsets.UTF_8);
            var response=mvc.perform(post("/api/webhooks/partners/CF/order855").header("Authorization","Bearer "+token).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isAccepted()).andReturn();
            String id=json.readTree(response.getResponse().getContentAsString()).at("/data/id").asText();
            long deadline=System.currentTimeMillis()+15000;
            while(System.currentTimeMillis()<deadline && !"SENT".equals(confirmations.get("CF",id).status())) {confirmations.poll();Thread.sleep(50);}
            assertEquals("SENT",confirmations.get("CF",id).status());assertNotNull(received.get());
            String x12=new String(received.get(),StandardCharsets.US_ASCII);assertTrue(x12.contains("*P*>~GS*PR*"));assertTrue(x12.contains("ST*855*"));assertTrue(x12.contains("BAK*00*AC*5843944"));
            mvc.perform(post("/api/webhooks/partners/CF/order855").header("Authorization","Bearer "+token).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isAccepted()).andExpect(jsonPath("$.data.id").value(id));
            confirmations.poll();assertEquals(1,count.get());assertEquals(1,confirmations.attempts("CF",id).size());
        } finally {confirmations.configure("CF",new Order855Service.ConfigurationInput(false,false,""));server.stop(0);}
    }
    @Autowired Order856Service shipments;
    @Test @EnabledIfSystemProperty(named="as2.wire-tests",matches="true")
    void production856WebhookToSignedEncryptedAs2AndVerifiedMdn() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        String from=partner("SF","http://127.0.0.1:"+server.getAddress().getPort()+"/as2");
        var p=partnerConfigurations.get("SF");p.setUsageIndicator("P");partnerConfigurations.update("SF",p);
        var receiver=new SynchronousAs2Channel(new SynchronousAs2Channel.Settings(from,self.id(),peer.key(),peer.cert(),self.cert(),"SHA-256","AES256_CBC",true,true,true,true,true,true,true,3000,5000));
        var received=new AtomicReference<byte[]>();
        var count=new AtomicInteger();
        server.createContext("/as2",exchange->{try {
            var reply=receiver.receive(exchange.getRequestHeaders(),exchange.getRequestBody().readAllBytes(),r->{received.set(r.payload());count.incrementAndGet();});
            reply.headers().forEach((key,values)->exchange.getResponseHeaders().put(key,values));exchange.sendResponseHeaders(reply.status(),reply.body().length);exchange.getResponseBody().write(reply.body());
        }catch(Exception e){exchange.sendResponseHeaders(500,-1);}finally{exchange.close();}});server.start();
        try {
            String token="test856webhooktoken0123456789abcdef";
            shipments.attachWorkflow("SF");
            shipments.configure("SF",new Order856Service.ConfigurationInput(true,true,token));
            String body=new String(getClass().getResourceAsStream("/order856/asn.json").readAllBytes(),StandardCharsets.UTF_8);
            var response=mvc.perform(post("/api/webhooks/partners/SF/order856").header("Authorization","Bearer "+token).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isAccepted()).andReturn();
            String id=json.readTree(response.getResponse().getContentAsString()).at("/data/id").asText();
            long deadline=System.currentTimeMillis()+15000;
            while(System.currentTimeMillis()<deadline && !"SENT".equals(shipments.get("SF",id).status())) {shipments.poll();Thread.sleep(50);}
            assertEquals("SENT",shipments.get("SF",id).status());assertNotNull(received.get());
            String x12=new String(received.get(),StandardCharsets.US_ASCII);assertTrue(x12.contains("*P*>~GS*SH*"));assertTrue(x12.contains("ST*856*"));assertTrue(x12.contains("BSN*00*SP1598836963"));
            mvc.perform(post("/api/webhooks/partners/SF/order856").header("Authorization","Bearer "+token).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isAccepted()).andExpect(jsonPath("$.data.id").value(id));
            shipments.poll();assertEquals(1,count.get());assertEquals(1,shipments.attempts("SF",id).size());
        } finally {shipments.configure("SF",new Order856Service.ConfigurationInput(false,false,""));server.stop(0);}
    }

    @Test void emptyCidrAndDisabledInboundSecurityCannotBeSavedAndEmptyCidrDoesNotWriteInbox() throws Exception {
        String from=partner("C0","https://example.invalid/as2");
        String fingerprint=As2FileStore.hash(peer.cert().getEncoded());
        var empty=new As2Runtime.Policy(true,true,true,true,true,fingerprint,List.of());
        mvc.perform(put("/api/admin/as2/partners/C0/policy").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(empty)))
            .andExpect(status().isBadRequest());
        mvc.perform(put("/api/admin/as2/partners/C0/policy").contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsBytes(new As2Runtime.Policy(true,true,true,false,true,fingerprint,List.of("127.0.0.1/32")))))
            .andExpect(status().isBadRequest());
        mvc.perform(put("/api/admin/as2/partners/C0/policy").contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsBytes(new As2Runtime.Policy(true,true,true,true,false,fingerprint,List.of("127.0.0.1/32")))))
            .andExpect(status().isBadRequest());
        json.writeValue(DIR.resolve("policies/C0.json").toFile(),empty);
        String id="<empty-cidr@example.invalid>";
        mvc.perform(incoming(from,id,wire("AS2 EMPTY CIDR".getBytes(StandardCharsets.US_ASCII),true))).andExpect(status().isForbidden());
        assertFalse(Files.exists(DIR.resolve("inbox/"+As2FileStore.hash(("C0\n"+id).getBytes(StandardCharsets.UTF_8))+".json")));
    }

    @Test void storedUnsignedPolicyIsStillRejectedWithoutWritingInbox() throws Exception {
        String from=partner("U0","https://example.invalid/as2");
        String fingerprint=As2FileStore.hash(peer.cert().getEncoded());
        json.writeValue(DIR.resolve("policies/U0.json").toFile(),
            new As2Runtime.Policy(true,true,true,false,true,fingerprint,List.of("127.0.0.1/32")));
        String id="<stored-unsigned@example.invalid>";
        var reply=mvc.perform(incoming(from,id,wire("AS2 UNSIGNED".getBytes(StandardCharsets.US_ASCII),false))).andReturn().getResponse();
        assertTrue(reply.getContentAsString().contains("unexpected-processing-error"));
        assertFalse(Files.exists(DIR.resolve("inbox/"+As2FileStore.hash(("U0\n"+id).getBytes(StandardCharsets.UTF_8))+".json")));
    }
}
