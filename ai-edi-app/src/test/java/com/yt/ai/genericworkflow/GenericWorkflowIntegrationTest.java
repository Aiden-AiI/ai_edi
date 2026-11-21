package com.yt.ai.genericworkflow;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.yt.ai.domain.genericworkflow.*;
import com.yt.ai.domain.genericworkflow.WorkflowModel.*;
import com.yt.ai.infrastructure.translation.StaediTranslationService;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;

class GenericWorkflowIntegrationTest {
    @TempDir Path root;
    final ObjectMapper json=new ObjectMapper();
    GenericFileStore store;GenericWorkflowService service;StaediTranslationService translation;
    JsonNode fixture(String file)throws IOException {try(var stream=getClass().getResourceAsStream("/generic-workflow/"+file+".json")){return json.readTree(stream);}}
    @BeforeEach void setup()throws Exception {
        store=new GenericFileStore(root,json);store.register("invoice-json-test",1,fixture("invoice-json-test"));store.register("invoice-x12-test",1,fixture("invoice-x12-test"));
        translation=new StaediTranslationService((partner,direction,type)->{throw new AssertionError("Must not allocate production controls");});
        service=new GenericWorkflowService(store,new WorkflowEngine(new BuiltinNodes(store,store,translation,store::nextControl,BuiltinNodes.mockConnectors(),json).handlers()),json);
    }
    @AfterEach void close()throws Exception {store.close();}
    Definition workflow()throws IOException {return json.treeToValue(fixture("invoice-workflow"),Definition.class);}
    void publish(Definition def){service.save("test","invoice-test",0,def);service.validate("test","invoice-test",1);service.publish("test","invoice-test",1);}
    @Test void generatesMultiLineInvoiceWithTaxAndPersistsNodeEvidence()throws Exception {
        publish(workflow());var run=service.run("test","invoice-test",1,"invoice-1001",fixture("invoice-sample"));
        assertEquals("SUCCESS",run.path("status").asText(),run.toPrettyString());assertEquals(6,run.path("nodes").size());
        var output=run.path("nodes").path("generate").path("output");var ref=json.readTree(store.read(output));byte[] edi=store.read(ref);
        assertTrue(new String(edi,StandardCharsets.US_ASCII).contains("TDS*3250~TXI*TX*2.50~"));
        var parsed=translation.parse(new ByteArrayInputStream(edi));assertFalse(parsed.hasErrors());var tx=parsed.interchange().groups().get(0).transactions().get(0);
        assertEquals("810",tx.transactionSetCode());assertEquals(2,tx.findSegments("IT1").size());assertEquals("20261010",tx.firstSegment("BIG").getElement(1));assertEquals("T",parsed.interchange().usageIndicator());
        var evidence=json.readTree(store.read(run.path("nodes").path("send").path("output")));assertTrue(evidence.path("mock").asBoolean());assertEquals("NOT_ASSESSED",evidence.path("functionalAck").asText());
        assertEquals(1,service.history("test","invoice-test").size());
        assertEquals(run,service.execution("test","invoice-test",run.path("executionId").asText()));
        assertTrue(service.artifact("test","invoice-test",run.path("executionId").asText(),ref.path("artifactId").asText()).path("content").asText().contains("ST*810*"));
    }
    @Test void distinguishesFailedAndUnconfirmedMockSendWithoutRetry()throws Exception {
        for(String status:new String[]{"failed","unconfirmed"}) {
            var document=(ObjectNode)fixture("invoice-workflow");((ObjectNode)document.path("nodes").get(5).path("configuration")).put("connectorId","mock-as2-"+status);
            int version=service.get("test","invoice-test")==null?0:service.get("test","invoice-test").path("revision").asInt();var draft=service.save("test","invoice-test",version,json.treeToValue(document,Definition.class));int revision=draft.path("revision").asInt();service.publish("test","invoice-test",revision);
            var run=service.run("test","invoice-test",revision,"invoice-key",fixture("invoice-sample"));assertEquals(status.toUpperCase(),run.path("status").asText());assertEquals(run,service.run("test","invoice-test",revision,"invoice-key",fixture("invoice-sample")));assertEquals(1,run.path("nodes").path("send").path("attempt").asInt());
        }
    }
    @Test void duplicateInputReturnsExistingExecutionAndChangedInputConflicts()throws Exception {
        publish(workflow());var sample=fixture("invoice-sample");var run=service.run("test","invoice-test",1,"key",sample);
        assertEquals(run,service.run("test","invoice-test",1,"key",sample));((ObjectNode)sample).put("invoiceNumber","different");assertThrows(ResponseStatusException.class,()->service.run("test","invoice-test",1,"key",sample));
    }
    @Test void missingFieldStopsBeforeMappingAndSend()throws Exception {
        publish(workflow());var sample=(ObjectNode)fixture("invoice-sample");sample.remove("invoiceNumber");var run=service.run("test","invoice-test",1,"invalid",sample);
        assertEquals("FAILED",run.path("status").asText());assertTrue(run.path("nodes").path("validate").path("error").asText().contains("/invoiceNumber"));assertEquals("SKIPPED",run.path("nodes").path("send").path("status").asText());
    }
    @Test void delimiterInjectionStopsBeforeExternalSend()throws Exception {
        publish(workflow());var sample=(ObjectNode)fixture("invoice-sample");sample.put("invoiceNumber","BAD~VALUE");var run=service.run("test","invoice-test",1,"inject",sample);assertEquals("FAILED",run.path("status").asText());assertEquals("SKIPPED",run.path("nodes").path("send").path("status").asText());
    }
    @Test void draftChangesDoNotChangePublishedRevisionOrExecution()throws Exception {
        publish(workflow());var changed=(ObjectNode)fixture("invoice-workflow");changed.put("name","New draft");service.save("test","invoice-test",1,json.treeToValue(changed,Definition.class));
        var run=service.run("test","invoice-test",1,"old-version",fixture("invoice-sample"));assertEquals(1,run.path("revision").asInt());assertEquals("SUCCESS",run.path("status").asText());
        assertThrows(ResponseStatusException.class,()->service.publish("test","invoice-test",1));
    }
    @Test void schemaRevisionIsImmutableAndMissingRevisionRejected()throws Exception {
        var altered=(ObjectNode)fixture("invoice-json-test");altered.put("description","changed");assertThrows(IllegalArgumentException.class,()->store.register("invoice-json-test",1,altered));assertThrows(IllegalArgumentException.class,()->store.get("invoice-json-test",2));
    }
    @Test void restartPreservesExecutionsAndConvertsInterruptedRunToUnconfirmed()throws Exception {
        publish(workflow());var run=service.run("test","invoice-test",1,"restart",fixture("invoice-sample"));((ObjectNode)run).put("status","RUNNING");store.write("executions",run.path("executionId").asText(),run);
        store.close();store=new GenericFileStore(root,json);assertEquals("UNCONFIRMED",store.load("executions",run.path("executionId").asText()).path("status").asText());
        assertThrows(Exception.class,()->new GenericFileStore(root,json));
    }
    @Test void allowlistRejectsArbitraryConnectorAndUnknownConfiguration()throws Exception {
        var doc=(ObjectNode)fixture("invoice-workflow");var cfg=(ObjectNode)doc.path("nodes").get(5).path("configuration");cfg.put("connectorId","http://127.0.0.1");assertThrows(IllegalArgumentException.class,()->service.save("test","invoice-test",0,json.treeToValue(doc,Definition.class)));
        cfg.put("connectorId","mock-as2-success").put("url","http://169.254.169.254");assertThrows(IllegalArgumentException.class,()->service.save("test","invoice-test",0,json.treeToValue(doc,Definition.class)));
    }
    @Test void disabledWorkflowRejectsNewExecution()throws Exception {publish(workflow());service.disable("test","invoice-test",1);assertThrows(ResponseStatusException.class,()->service.run("test","invoice-test",1,"disabled",fixtureUnchecked()));}
    @Test void editingDisabledWorkflowDoesNotReactivatePublishedRevision()throws Exception {
        publish(workflow());service.disable("test","invoice-test",1);service.save("test","invoice-test",1,workflow());
        assertFalse(service.get("test","invoice-test").path("enabled").asBoolean());
        assertThrows(ResponseStatusException.class,()->service.run("test","invoice-test",1,"disabled-edit",fixtureUnchecked()));
    }
    @Test void malformedLoopContractAndUnsupportedSchemaRulesFailClosed()throws Exception {
        var schema=(ObjectNode)fixture("invoice-x12-test");
        ((ObjectNode)schema.get("structure").get(1)).put("max",0);
        assertThrows(IllegalArgumentException.class,()->store.register("bad-loop",1,schema));
        var jsonSchema=(ObjectNode)fixture("invoice-json-test");((ObjectNode)jsonSchema.get("schema")).put("minLength",1);
        assertThrows(IllegalArgumentException.class,()->store.register("bad-json",1,jsonSchema));
    }
    JsonNode fixtureUnchecked(){try{return fixture("invoice-sample");}catch(IOException e){throw new UncheckedIOException(e);}}
}
