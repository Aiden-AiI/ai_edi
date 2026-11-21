package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.as2.adapter.repository.IAs2ExchangeRepository;
import com.yt.ai.domain.evidence.adapter.repository.IEventIndexRepository;
import com.yt.ai.domain.order855.adapter.repository.IOrder855Repository;
import com.yt.ai.domain.order856.adapter.repository.IOrder856Repository;
import com.yt.ai.domain.x12.adapter.repository.IX12ProtocolRepository;
import com.yt.ai.infrastructure.adapter.repository.As2ExchangeRepository;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class As2TraceServiceTest {
    @TempDir Path dir;
    @Test void linksActualOutbound997AndItsMdnToInboundAndPreservesBytes() throws Exception {
        var archive=new As2ExchangeRepository(dir,new ObjectMapper());
        var as2=mock(As2Runtime.class);var x12=mock(IX12ProtocolRepository.class);
        when(x12.forEvents(anyList())).thenReturn(List.of());
        var service=new As2TraceService(as2,archive,x12,new FunctionalAckQueryService(x12));
        var inbound=new As2Runtime.Event("IN1","TEST","IN","<in>","RECEIVED","2026-10-07T00:00:00Z","received","",1);
        var outbound=new As2Runtime.Event("OUT1","TEST","OUT","<ack>","MDN_VERIFIED","2026-10-07T00:00:03Z","verified","",1);
        when(as2.event("TEST","IN1")).thenReturn(inbound);when(as2.event("TEST","OUT1")).thenReturn(outbound);
        byte[] ack="ISA*old~ST*997*1~AK9*A*1*1*1~".getBytes(StandardCharsets.US_ASCII);
        byte[] mdn="--boundary\r\nDisposition: automatic-action/MDN-sent-automatically; processed\r\n--signature\r\n".getBytes(StandardCharsets.ISO_8859_1);
        archive.saveOutbound(new IAs2ExchangeRepository.Outbound("OUT1","TEST","IN1","<ack>","2026-10-07T00:00:01Z",ack));
        archive.saveMdn(new IAs2ExchangeRepository.Mdn("IN1","TEST","OUT","2026-10-07T00:00:00Z",200,Map.of("Content-Type",List.of("multipart/signed")),mdn));
        archive.saveMdn(new IAs2ExchangeRepository.Mdn("OUT1","TEST","IN","2026-10-07T00:00:02Z",200,Map.of("Content-Type",List.of("multipart/signed"),"Set-Cookie",List.of("secret")),mdn));
        var trace=service.trace("TEST","IN1");
        assertTrue(trace.entries().stream().anyMatch(e->e.direction().equals("OUT")&&e.type().equals("MDN")));
        assertTrue(trace.entries().stream().anyMatch(e->e.direction().equals("IN")&&e.status().equals("MDN_VERIFIED")));
        assertEquals("2026-10-07T00:00:01Z",trace.entries().stream().filter(e->e.id().equals("payload:OUT1")).findFirst().orElseThrow().timestamp());
        var raw=service.raw("TEST","IN1","mdn:OUT1");
        assertArrayEquals(mdn,Base64.getDecoder().decode(raw.base64()));assertEquals(As2FileStore.hash(mdn),raw.sha256());assertFalse(raw.headers().containsKey("Set-Cookie"));
        assertArrayEquals(ack,Base64.getDecoder().decode(service.raw("TEST","IN1","payload:OUT1").base64()));
        assertThrows(NoSuchElementException.class,()->service.raw("TEST","IN1","mdn:UNRELATED"));
    }
    @Test void legacyRawIsExplicitlyGeneratedAndNoMissingMdnIsRecreated() throws Exception {
        var json=new ObjectMapper();var archive=new As2ExchangeRepository(dir,json);var files=new As2FileStore(dir,json);
        var as2=mock(As2Runtime.class);var x12=mock(IX12ProtocolRepository.class);when(x12.forEvents(anyList())).thenReturn(List.of());
        var service=new As2TraceService(as2,archive,x12,new FunctionalAckQueryService(x12));
        String id="a".repeat(64),hash="b".repeat(64);byte[] raw="ST*997*1~".getBytes(StandardCharsets.US_ASCII);
        when(as2.event("TEST",id)).thenReturn(new As2Runtime.Event(id,"TEST","IN","m","RECEIVED","2026-10-07T00:00:00Z","","",1));
        files.write("x12-ack/"+id+"-"+hash+".json",Base64.getEncoder().encodeToString(raw));
        var generated=service.trace("TEST",id).entries().stream().filter(e->e.type().equals("997")).findFirst().orElseThrow();
        assertEquals("GENERATED",generated.status());assertNull(generated.timestamp());
        assertArrayEquals(raw,Base64.getDecoder().decode(service.raw("TEST",id,generated.id()).base64()));
        when(as2.event("TEST","OLD")).thenReturn(new As2Runtime.Event("OLD","TEST","OUT","m","MDN_VERIFIED","2026-10-07T00:00:00Z","","",1));
        assertFalse(service.trace("TEST","OLD").entries().stream().filter(e->e.type().equals("MDN")).findFirst().orElseThrow().rawAvailable());
    }
    @Test void historicalFrozenMessagesAnd997AreShownOnlyAfterHashAndPartnerChecks() throws Exception {
        var json=new ObjectMapper();var archive=new As2ExchangeRepository(dir,json);var files=new As2FileStore(dir,json);
        var as2=mock(As2Runtime.class);var x12=mock(IX12ProtocolRepository.class);when(x12.forEvents(anyList())).thenReturn(List.of());
        var confirmations=mock(IOrder855Repository.class);
        var shipments=mock(IOrder856Repository.class);
        var index=mock(IEventIndexRepository.class);
        String source="d".repeat(64);byte[] ack="ST*997*1~".getBytes(StandardCharsets.US_ASCII);String hash=As2FileStore.hash(ack);
        files.write("x12-ack/"+source+"-"+"e".repeat(64)+".json",Base64.getEncoder().encodeToString(ack));
        when(as2.event("TEST",source)).thenReturn(new As2Runtime.Event(source,"TEST","IN","original","RECEIVED","2026-10-07T00:00:00Z","","",1));
        when(index.outboundByPayload("TEST",hash)).thenReturn(List.of("OLD-ACK"));
        when(as2.event("TEST","OLD-ACK")).thenReturn(new As2Runtime.Event("OLD-ACK","TEST","OUT","reply","MDN_VERIFIED","2026-10-07T00:00:01Z","verified",hash,ack.length));
        var service=new As2TraceService(as2,archive,x12,new FunctionalAckQueryService(x12),confirmations,shipments,index);
        assertTrue(service.trace("TEST",source).entries().stream().anyMatch(e->e.id().equals("generated-send:OLD-ACK")&&e.status().equals("MDN_VERIFIED")));
        assertArrayEquals(ack,Base64.getDecoder().decode(service.raw("TEST",source,"generated-send:OLD-ACK").base64()));
        String frozen="ST*856*1~";String frozenHash=As2FileStore.hash(frozen.getBytes(StandardCharsets.US_ASCII));
        when(as2.event("TEST","OLD-856")).thenReturn(new As2Runtime.Event("OLD-856","TEST","OUT","m","MDN_VERIFIED","2026-10-07T00:00:01Z","",frozenHash,frozen.length()));
        when(shipments.x12ForEvent("TEST","OLD-856")).thenReturn(List.of(frozen));
        assertEquals(frozen,service.raw("TEST","OLD-856","payload:OLD-856").body());
        when(shipments.x12ForEvent("TEST","OLD-856")).thenReturn(List.of("different"));
        assertThrows(NoSuchElementException.class,()->service.raw("TEST","OLD-856","payload:OLD-856"));
    }
    @Test void correlatedReceived997IsReturnedOnlyFromSameAuthenticatedPartner() throws Exception {
        var archive=new As2ExchangeRepository(dir,new ObjectMapper());var files=new As2FileStore(dir,new ObjectMapper());
        var as2=mock(As2Runtime.class);var x12=mock(IX12ProtocolRepository.class);String incoming="c".repeat(64);
        when(as2.event("TEST","OUT")).thenReturn(new As2Runtime.Event("OUT","TEST","OUT","m","MDN_VERIFIED","2026-10-07T00:00:00Z","","",1));
        when(as2.event("TEST",incoming)).thenReturn(new As2Runtime.Event(incoming,"TEST","IN","ack","RECEIVED","2026-10-07T00:00:01Z","","",1));
        when(x12.forEvents(anyList())).thenReturn(List.of(new IX12ProtocolRepository.Expected("EX","TEST","OUT","PR","1","T","ACK_RECEIVED","AK9=A; source="+incoming,1,1,null)));
        byte[] raw=("ISA*"+" ".repeat(101)+"~ST*997*1~AK1*PR*1~AK9*A*1*1*1~").getBytes(StandardCharsets.US_ASCII);
        files.write("inbox/"+incoming+".json",new IAs2ExchangeRepository.OriginalPayload("ack", "h", raw,true,true));
        var service=new As2TraceService(as2,archive,x12,new FunctionalAckQueryService(x12));
        assertTrue(service.trace("TEST","OUT").entries().stream().anyMatch(e->e.type().equals("997")&&e.direction().equals("IN")));
        // A malformed ACK is still visible as actual received evidence even when it cannot accept the original.
        archive.linkReceivedAck("OUT",incoming);
        when(x12.forEvents(anyList())).thenReturn(List.of());
        when(x12.inboundReceipt("TEST",incoming)).thenReturn(new IX12ProtocolRepository.Receipt(incoming,incoming,"ACK_ERROR","AK2 does not match",1));
        assertTrue(service.trace("TEST","OUT").entries().stream().anyMatch(e->e.status().equals("ACK_ERROR")));
        assertArrayEquals(raw,Base64.getDecoder().decode(service.raw("TEST","OUT","payload:"+incoming).base64()));
        when(as2.event("OTHER","OUT")).thenThrow(new NoSuchElementException());assertThrows(NoSuchElementException.class,()->service.trace("OTHER","OUT"));
        assertThrows(IllegalArgumentException.class,()->archive.outbound("../identity"));
    }
}
