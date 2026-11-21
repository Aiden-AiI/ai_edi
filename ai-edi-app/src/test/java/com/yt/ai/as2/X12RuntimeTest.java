package com.yt.ai.as2;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.translation.adapter.repository.IControlNumberRepository;
import com.yt.ai.domain.translation.model.valobj.X12Segment;
import com.yt.ai.domain.translation.service.*;
import com.yt.ai.domain.translation.service.ack.FunctionalAck997Builder;
import com.yt.ai.domain.x12.service.FunctionalAckPolicy;
import com.yt.ai.infrastructure.adapter.repository.X12ProtocolRepository;
import com.yt.ai.infrastructure.dao.X12ProtocolMapper;
import com.yt.ai.infrastructure.translation.StaediTranslationService;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import com.yt.ai.types.enums.EdiEnum;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class X12RuntimeTest {
 @TempDir Path dir;X12Runtime runtime;JdbcTemplate jdbc;As2Runtime as2;ITranslationService translation;As2FileStore store;Order850RuntimeTest h=new Order850RuntimeTest();
 @BeforeEach void setup(){var ds=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE","sa","");ds.setUrl(ds.getUrl()+";DB_CLOSE_DELAY=-1");var json=new ObjectMapper();var db=PersistenceTestSupport.orderDatabase(ds,json);jdbc=new JdbcTemplate(ds);as2=mock(As2Runtime.class);
 var numbers=mock(IControlNumberRepository.class);var next=new AtomicLong();when(numbers.next(anyString(),any(),any())).thenAnswer(i->next.incrementAndGet());translation=new StaediTranslationService(numbers);store=new As2FileStore(dir,json);runtime=PersistenceTestSupport.x12Runtime(h.partners(h.partner()),ds,json,as2,translation,db,PersistenceTestSupport.x12Protocol(h.partners(h.partner()),ds,translation,db),dir.toString());}
 @AfterEach void close(){runtime.close();}
 String raw(){return X12TestMessageGenerator.generate(h.partner(),X12TestMessageGenerator.Direction.INBOUND).content();}
 String receive(byte[] bytes)throws Exception {String source=As2FileStore.hash(bytes);store.write("inbox/"+source+".json",new As2Runtime.StoredPayload("M",source,bytes,true,true));runtime.inbound("TEST",source,bytes);return source;}
 void process(String source){jdbc.update("UPDATE edi_x12_ack_task SET status='PROCESSING',lease_until=? WHERE id=?",System.currentTimeMillis()+600000,source);runtime.process(source,"TEST",source,true);}
 @Test void settingsDefaultOffArePersistentAndRejectInvalidTimeout(){assertFalse(runtime.configuration("TEST").autoReply997());assertFalse(runtime.configuration("TEST").require997());runtime.configure("TEST",new X12Runtime.Configuration(true,false,30));assertTrue(runtime.configuration("TEST").autoReply997());assertThrows(IllegalArgumentException.class,()->runtime.configure("TEST",new X12Runtime.Configuration(true,true,0)));}
 @Test void disabledDoesNotQueueAndEnabledGeneratesOneValidAck()throws Exception {
 byte[] original=raw().getBytes(StandardCharsets.UTF_8);receive(original);assertTrue(runtime.records("TEST").isEmpty());runtime.configure("TEST",new X12Runtime.Configuration(true,false,30));String source=receive(original);receive(original);assertEquals(1,runtime.records("TEST").size());
 when(as2.sendFunctionalAck(eq("TEST"),any(),anyString())).thenAnswer(i->{byte[] ack=i.getArgument(1);assertEquals(source,i.getArgument(2));var parsed=translation.parse(new ByteArrayInputStream(ack));assertFalse(parsed.hasErrors());var tx=parsed.interchange().groups().get(0).transactions().get(0);assertEquals("997",tx.transactionSetCode());var incoming=translation.parse(new ByteArrayInputStream(original)).interchange().groups().get(0);assertEquals(incoming.controlNumber(),tx.firstSegment("AK1").getElement(2));assertEquals(incoming.transactions().get(0).controlNumber(),tx.firstSegment("AK2").getElement(2));assertEquals("A",tx.firstSegment("AK9").getElement(1));return new As2Runtime.Event("sent","TEST","OUT","M","MDN_VERIFIED","","","",ack.length);});
 process(source);assertEquals("ACK_SENT",runtime.records("TEST").get(0).status());verify(as2,times(1)).sendFunctionalAck(eq("TEST"),any(),anyString());runtime.inbound("TEST",source,original);assertEquals(1,runtime.records("TEST").size());
 }
 @Test void invalidX12DoesNotSendPositiveAckAndUncertainSendDoesNotRequeue()throws Exception {
 runtime.configure("TEST",new X12Runtime.Configuration(true,false,30));String invalid=receive(raw().replace("SE*8*","SE*99*").getBytes(StandardCharsets.UTF_8));process(invalid);assertEquals("ACK_ERROR",runtime.records("TEST").get(0).status());verifyNoInteractions(as2);
 String valid=receive(raw().getBytes(StandardCharsets.UTF_8));when(as2.sendFunctionalAck(anyString(),any(),anyString())).thenReturn(new As2Runtime.Event("uncertain","TEST","OUT",null,"UNCONFIRMED","","","",1));process(valid);assertTrue(runtime.records("TEST").stream().anyMatch(r->r.status().equals("UNCONFIRMED")));assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM edi_x12_ack_task WHERE status='READY'",Integer.class));
 }
 @Test void received997MatchesExpectedGroupWithoutAckLoop()throws Exception {
 runtime.configure("TEST",new X12Runtime.Configuration(true,true,1));String outbound=X12TestMessageGenerator.generate(h.partner(),X12TestMessageGenerator.Direction.OUTBOUND).content();runtime.outgoing("TEST","sent-event",outbound.getBytes(StandardCharsets.UTF_8));assertEquals("WAITING_997",runtime.records("TEST").get(0).status());
 var parsed=translation.parse(new ByteArrayInputStream(outbound.getBytes(StandardCharsets.UTF_8))).interchange();var peer=h.partner();peer.setSelfIsaId("PEER");peer.setIsaId("SELF");peer.setSelfGsId("PEER");peer.setGsId("SELF");var ack=translation.wrapOutbound(peer,EdiEnum.DocType.FUNCTIONAL_ACK_997,FunctionalAck997Builder.build(parsed,List.of()));var bytes=new ByteArrayOutputStream();translation.writeTo(ack,bytes);String source=receive(bytes.toByteArray());process(source);assertTrue(runtime.records("TEST").stream().anyMatch(r->r.status().equals("ACK_RECEIVED")));verify(as2).capturePortCommunication("TEST","850",source);verify(as2).linkPortCommunication("TEST","850",source,"sent-event");verifyNoMoreInteractions(as2);
 jdbc.update("UPDATE edi_x12_ack_expected SET status='WAITING_997',due_at=0");runtime.poll();assertTrue(runtime.records("TEST").stream().anyMatch(r->r.status().equals("ACK_TIMEOUT")));
 }
 @Test void outgoing855TracksPrGroupAndCorrelatesPartner997() throws Exception {
 runtime.configure("TEST",new X12Runtime.Configuration(false,true,30));
 var business=List.of(X12Segment.of("BAK","00","AC","PO1","20261005","SO1","20261005"));
 var outbound=translation.wrapOutbound(h.partner(),EdiEnum.DocType.PO_ACK_855,business);var bytes=new ByteArrayOutputStream();translation.writeTo(outbound,bytes);runtime.outgoing("TEST","855-event",bytes.toByteArray());
 assertEquals("PR",jdbc.queryForObject("SELECT functional_id FROM edi_x12_ack_expected",String.class));
 var peer=h.partner();peer.setSelfIsaId("PEER");peer.setIsaId("SELF");peer.setSelfGsId("PEER");peer.setGsId("SELF");
 var ack=translation.wrapOutbound(peer,EdiEnum.DocType.FUNCTIONAL_ACK_997,FunctionalAck997Builder.build(outbound,List.of()));var ackBytes=new ByteArrayOutputStream();translation.writeTo(ack,ackBytes);
 String source=receive(ackBytes.toByteArray());process(source);assertTrue(runtime.records("TEST").stream().anyMatch(r->r.sourceId().equals("855-event")&&r.status().equals("ACK_RECEIVED")));verify(as2).capturePortCommunication("TEST","855",source);verify(as2).linkPortCommunication("TEST","855",source,"855-event");verifyNoMoreInteractions(as2);
 }

 @Test void userProvided856997EnvelopeAndAcceptanceAreReadable() {
 String wire="""
ISA*00*          *00*          *ZZ*PremiumPartsYT *ZZ*AI_EDI_TEST    *261006*2153*U*00401*000000011*0*T*:~
GS*FA*PremiumPartsYT*AI_EDI_TEST*20261006*2153*10*T*004010~
ST*997*0001~
AK1*SH*0008~
AK2*856*0008~
AK5*A~
AK9*A*1*1*1~
SE*6*0001~
GE*1*10~
IEA*1*000000011~
""";
 var parsed=translation.parse(new ByteArrayInputStream(wire.getBytes(StandardCharsets.US_ASCII)));
 assertFalse(parsed.hasErrors(),()->parsed.errors().toString());
 var transaction=parsed.interchange().groups().get(0).transactions().get(0);
 assertEquals("ACK_RECEIVED",FunctionalAckPolicy.read(transaction,List.of(new FunctionalAckPolicy.Transaction("856","0008"))).status());
 }
 @Test void genericOutboundTypesTrackAndReceivedAckDistinguishesRejectionErrorsAndAcceptance() throws Exception {
  runtime.configure("TEST",new X12Runtime.Configuration(false,true,30));
  for(var type:List.of(EdiEnum.DocType.PO_850,EdiEnum.DocType.PO_ACK_855,EdiEnum.DocType.ASN_856,EdiEnum.DocType.INVOICE_810,EdiEnum.DocType.INVENTORY_846)) {
   var outbound=translation.wrapOutbound(h.partner(),type,List.of(X12Segment.of("REF","IA","test")));
   var bytes=new ByteArrayOutputStream();translation.writeTo(outbound,bytes);String event=type.getCode()+"-event";runtime.outgoing("TEST",event,bytes.toByteArray());
   var peer=h.partner();peer.setSelfIsaId("PEER");peer.setIsaId("SELF");peer.setSelfGsId("PEER");peer.setGsId("SELF");
   var ack=translation.wrapOutbound(peer,EdiEnum.DocType.FUNCTIONAL_ACK_997,FunctionalAck997Builder.build(outbound,List.of()));var ackBytes=new ByteArrayOutputStream();translation.writeTo(ack,ackBytes);
   String wire=ackBytes.toString(StandardCharsets.UTF_8);
   if(type==EdiEnum.DocType.ASN_856)wire=wire.replace("AK5*A", "AK5*R").replace("AK9*A*1*1*1", "AK9*R*1*1*0");
   if(type==EdiEnum.DocType.PO_ACK_855)wire=wire.replace("AK5*A", "AK5*E").replace("AK9*A*1*1*1", "AK9*E*1*1*1");
   String source=receive(wire.getBytes(StandardCharsets.UTF_8));process(source);
   String expected=type==EdiEnum.DocType.ASN_856?"ACK_REJECTED":type==EdiEnum.DocType.PO_ACK_855?"ACK_ACCEPTED_WITH_ERRORS":"ACK_RECEIVED";
   var view=new FunctionalAckQueryService(new X12ProtocolRepository(new X12ProtocolMapper(jdbc.getDataSource()))).events(List.of(event));
   assertEquals(expected,view.get(event).status());assertTrue(view.get(event).required());
  }
  // 846 has a published workflow and archives received 997 evidence alongside 850/855/856.
  for (String flow : List.of("850", "855", "856", "846")) {
   verify(as2).capturePortCommunication(eq("TEST"),eq(flow),anyString());
   verify(as2).linkPortCommunication(eq("TEST"),eq(flow),anyString(),eq(flow+"-event"));
  }
  verify(as2,never()).capturePortCommunication(eq("TEST"),eq("810"),anyString());
  verify(as2,never()).linkPortCommunication(eq("TEST"),eq("810"),anyString(),anyString());
  verifyNoMoreInteractions(as2);
 }
 @Test void wrongTransactionAckDoesNotAcceptOriginalAndLateAckStillMatches() throws Exception {
  runtime.configure("TEST",new X12Runtime.Configuration(false,true,1));
  String outbound=X12TestMessageGenerator.generate(h.partner(),X12TestMessageGenerator.Direction.OUTBOUND).content();runtime.outgoing("TEST","sent-event",outbound.getBytes(StandardCharsets.UTF_8));
  var parsed=translation.parse(new ByteArrayInputStream(outbound.getBytes(StandardCharsets.UTF_8))).interchange();var peer=h.partner();peer.setSelfIsaId("PEER");peer.setIsaId("SELF");peer.setSelfGsId("PEER");peer.setGsId("SELF");
  var ack=translation.wrapOutbound(peer,EdiEnum.DocType.FUNCTIONAL_ACK_997,FunctionalAck997Builder.build(parsed,List.of()));var bytes=new ByteArrayOutputStream();translation.writeTo(ack,bytes);
  String wire=bytes.toString(StandardCharsets.UTF_8),old=parsed.groups().get(0).transactions().get(0).controlNumber();
  String wrong=receive(wire.replace("AK2*850*"+old,"AK2*855*"+old).getBytes(StandardCharsets.UTF_8));process(wrong);
  assertEquals("WAITING_997",jdbc.queryForObject("SELECT status FROM edi_x12_ack_expected",String.class));
  assertTrue(runtime.records("TEST").stream().anyMatch(r->r.status().equals("ACK_ERROR")));
  jdbc.update("UPDATE edi_x12_ack_expected SET status='ACK_TIMEOUT'");
  String source=receive(wire.getBytes(StandardCharsets.UTF_8));process(source);
  assertEquals("ACK_RECEIVED",jdbc.queryForObject("SELECT status FROM edi_x12_ack_expected",String.class));
 }
 @Test void sendTimeDisabledPolicyRemainsNotRequiredAfterConfigurationChangesAndAckDoesNotCreateLoop() throws Exception {
  String wire=X12TestMessageGenerator.generate(h.partner(),X12TestMessageGenerator.Direction.OUTBOUND).content();
  runtime.outgoing("TEST","old-event",wire.getBytes(StandardCharsets.UTF_8));runtime.configure("TEST",new X12Runtime.Configuration(true,true,30));
  assertEquals("NOT_REQUIRED",jdbc.queryForObject("SELECT status FROM edi_x12_ack_expected",String.class));
  var original=translation.parse(new ByteArrayInputStream(wire.getBytes(StandardCharsets.UTF_8))).interchange();var ack=translation.wrapOutbound(h.partner(),EdiEnum.DocType.FUNCTIONAL_ACK_997,FunctionalAck997Builder.build(original,List.of()));var bytes=new ByteArrayOutputStream();translation.writeTo(ack,bytes);runtime.outgoing("TEST","ack-event",bytes.toByteArray());
  assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM edi_x12_ack_expected WHERE status='NOT_REQUIRED'",Integer.class));
 }
}
