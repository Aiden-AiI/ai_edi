package com.yt.ai.as2;
import com.yt.ai.domain.mapping.service.OrderMappingEngine;
import com.yt.ai.domain.translation.adapter.repository.IControlNumberRepository;
import com.yt.ai.domain.translation.service.*;
import com.yt.ai.infrastructure.translation.StaediTranslationService;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class X12ParserContractTest {
 final Order850RuntimeTest helper = new Order850RuntimeTest();
 final Order850Translator strict = new Order850Translator();
 final ITranslationService general = new StaediTranslationService(mock(IControlNumberRepository.class));
 String raw() { return X12TestMessageGenerator.generate(helper.partner(), X12TestMessageGenerator.Direction.INBOUND).content(); }
 ITranslationService.ParseResult general(String text) { return general.parse(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8))); }
 @Test void validOrderHasIdenticalBusinessSegmentsAndControlNumbers() {
  var text=raw();var specific=strict.parse(text,helper.partner());var nativeResult=general(text);
  assertFalse(nativeResult.hasErrors());assertEquals(specific.interchangeControl(),nativeResult.interchange().controlNumber());
  assertEquals(specific.usageIndicator(),nativeResult.interchange().usageIndicator());
  assertEquals(specific.transactions(),nativeResult.interchange().groups().stream().flatMap(g->g.transactions().stream()).toList());
 }
 @Test void customDelimitersHaveIdenticalTransactionStructure() {
  var text=raw().replace('*','|').replace('~','!');
  assertEquals(strict.parse(text,helper.partner()).transactions(),general(text).interchange().groups().get(0).transactions());
 }
 @Test void partnerIdentityIsAnAdditionalStrictConstraint() {
  var text=raw();var other=helper.partner();other.setIsaId("WRONG");
  assertFalse(general(text).hasErrors());assertThrows(IllegalArgumentException.class,()->strict.parse(text,other));
 }
 @Test void corruptSegmentCountIsNeverAcceptedByCombinedValidation() {
  var text=raw().replace("SE*8*","SE*99*");
  assertThrows(IllegalArgumentException.class,()->strict.parse(text,helper.partner()));
  assertTrue(general(text).hasErrors());
 }
 @Test void pureMappingDoesNotMutateParsedTransactions() {
  var p=strict.parse(raw(),helper.partner());var before=p.transactions();
  var m=new Order850Translator.Mapping("D","S","US","STANDARD","",false);
  assertEquals(strict.map850(p,m),strict.map850(p,m));assertEquals(before,p.transactions());
 }
 @Test void customMappingCannotMutateDefaultContextUsedInSnapshot() throws Exception {
  var p=strict.parse(raw(),helper.partner());var base=strict.map850(p,new Order850Translator.Mapping("D","S","US","STANDARD","",false));
  var before=OrderMappingEngine.sourceXml(p,base);
  var rule=new OrderMappingEngine.Rule("ORDER","BEG/BEG03","order_id","CONSTANT","OVERRIDE",true);
  OrderMappingEngine.apply(p,base,new OrderMappingEngine.Config(1,List.of(rule)));
  assertEquals(before,OrderMappingEngine.sourceXml(p,base));
 }
 @Test void sharedEnvelopeEqualsGeneralModelAndReusesTransactionObjects() {
  var text=raw();var envelope=strict.parseEnvelope(text,helper.partner());
  assertEquals(general(text).interchange(),envelope.interchange());
  assertSame(envelope.parsed().transactions().get(0),envelope.interchange().groups().get(0).transactions().get(0));
 }
 @Test void validationOnlyPassMatchesFullParserErrors() {
  for(String text:List.of(raw(),raw().replace('*','|').replace('~','!'),raw().replace("SE*8*","SE*99*"))) {
   assertEquals(general(text).errors(),general.validate(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8))));
  }
 }
}

