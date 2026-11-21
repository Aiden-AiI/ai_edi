package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.as2.runtime.*;
import com.yt.ai.domain.ai.model.AgentTelemetry;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentModelUsageTest {
    @TempDir Path directory;
    final ObjectMapper json=new ObjectMapper();
    AgentModelPolicyService.Price price(String model,String write) { return new AgentModelPolicyService.Price(model,new BigDecimal("2"),new BigDecimal("0.2"),new BigDecimal(write),new BigDecimal("10"),"USD","test-v1"); }
    @Test void parsesReportedTokensAndKeepsUnknownsUnknown() throws Exception {
        var usage=ProviderUsage.parse(json.readTree("{\"usage\":{\"prompt_tokens\":1000,\"completion_tokens\":100,\"prompt_tokens_details\":{\"cached_tokens\":600,\"cache_write_tokens\":0},\"completion_tokens_details\":{\"reasoning_tokens\":25}}}"));
        assertEquals(1000L,usage.inputTokens());assertEquals(600L,usage.cachedInputTokens());assertEquals(25L,usage.reasoningTokens());
        var unknown=ProviderUsage.parse(json.readTree("{}"));assertNull(unknown.inputTokens());assertNull(unknown.cacheWriteTokens());assertEquals("UNKNOWN",unknown.source());
        var bad=ProviderUsage.parse(json.readTree("{\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":-1,\"prompt_cache_hit_tokens\":20}}"));
        assertNull(bad.cachedInputTokens());assertNull(bad.outputTokens());
    }
    @Test void pricingPartitionsInputAndDoesNotDoubleCountReasoning() {
        var settings=new AgentModelPolicyService.Settings(1,Map.of(),List.of(price("m","2.5")));
        var cost=AgentModelPolicyService.price("m",new AgentTelemetry.Usage(1000L,100L,600L,100L,25L,"PROVIDER_REPORTED"),settings);
        assertEquals(0,cost.amount().compareTo(new BigDecimal("0.00197")));
        assertNull(AgentModelPolicyService.price("m",new AgentTelemetry.Usage(1000L,100L,600L,null,null,"PROVIDER_REPORTED"),settings));
        assertNull(AgentModelPolicyService.price("unknown",new AgentTelemetry.Usage(1000L,100L,0L,0L,null,"PROVIDER_REPORTED"),settings));
        assertNull(AgentModelPolicyService.price("m",new AgentTelemetry.Usage(null,100L,0L,0L,null,"UNKNOWN"),settings));
    }
    @Test void equalWriteAndPlainRatesDoNotRequireInventingMissingWriteTokens() {
        var usage=new AgentTelemetry.Usage(1000L,100L,600L,null,null,"PROVIDER_REPORTED");
        var cost=AgentModelPolicyService.price("m",usage,new AgentModelPolicyService.Settings(1,Map.of(),List.of(price("m","2"))));
        assertEquals(0,cost.amount().compareTo(new BigDecimal("0.00192")));assertNull(usage.cacheWriteTokens());
    }
    @Test void roleOverridesKeepTheAuthorizedEndpointAndCredentials() {
        var policy=new AgentModelPolicyService(mock(AiEvidenceRepository.class));
        var original=new AiModelService.Config(0,true,"test","https://model.example","/v1/chat/completions","base",32768,6000,0,1,60000,"fake-test-secret");
        var selected=policy.select(original,"INTENT",new AgentModelPolicyService.Settings(1,Map.of("INTENT",new AgentModelPolicyService.Profile("small",8192,512)),List.of()));
        assertEquals("small",selected.model());assertEquals(original.baseUrl(),selected.baseUrl());assertEquals(original.apiKey(),selected.apiKey());assertEquals(512,selected.maxOutputTokens());
        assertEquals(original,policy.select(original,"ANSWER",new AgentModelPolicyService.Settings(0,Map.of(),List.of())));
    }
    @Test void businessRolesSelectModelsWithoutLeakingAcrossCalls() {
        var policy=new AgentModelPolicyService(mock(AiEvidenceRepository.class));
        var original=new AiModelService.Config(0,true,"test","https://model.example","/v1/chat/completions","base",32768,6000,0,1,60000,"fake-test-secret");
        var settings=new AgentModelPolicyService.Settings(1,Map.of(
                "ACTIVITY",new AgentModelPolicyService.Profile("activity-small",8192,512),
                "INCIDENT",new AgentModelPolicyService.Profile("incident-large",32768,2048),
                "MAPPING",new AgentModelPolicyService.Profile("mapping-large",65536,4096)),List.of());
        assertEquals("GENERAL",AgentTrace.phase());
        try(var activity=AgentTrace.scopedPhase("ACTIVITY")) {
            assertEquals("activity-small",policy.select(original,AgentTrace.phase(),settings).model());
            try(var mapping=AgentTrace.scopedPhase("MAPPING")) {
                assertEquals("mapping-large",policy.select(original,AgentTrace.phase(),settings).model());
            }
            assertEquals("ACTIVITY",AgentTrace.phase());
        }
        assertEquals("GENERAL",AgentTrace.phase());
        try(var incident=AgentTrace.scopedPhase("INCIDENT")) {
            var selected=policy.select(original,AgentTrace.phase(),settings);
            assertEquals("incident-large",selected.model());
            assertEquals(original.baseUrl(),selected.baseUrl());
            assertEquals(original.apiKey(),selected.apiKey());
        }
    }
    @Test void compatibleResponseRecordsUsageAndTheSelectedRequestModelWithoutNetwork() throws Exception {
        var client=mock(HttpClient.class);
        var response=mock(HttpResponse.class);
        byte[] reply="{\"model\":\"small\",\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"OK\"}}],\"usage\":{\"prompt_tokens\":1000,\"completion_tokens\":100,\"prompt_tokens_details\":{\"cached_tokens\":600,\"cache_write_tokens\":0}}}".getBytes(StandardCharsets.UTF_8);
        when(response.statusCode()).thenReturn(200);when(response.body()).thenReturn(reply);
        when(client.sendAsync(any(HttpRequest.class),any(HttpResponse.BodyHandler.class))).thenReturn(CompletableFuture.completedFuture(response));
        var store=mock(AiEvidenceRepository.class);
        var settings=new AgentModelPolicyService.Settings(1,Map.of("INTENT",new AgentModelPolicyService.Profile("small",8192,512)),List.of(price("small","2")));
        when(store.get("AGENT_MODEL_POLICY","model-policy",AgentModelPolicyService.Settings.class)).thenReturn(settings);
        var service=new AiModelService(json,directory.toString(),"long-test-keystore-password","","https://model.example","/v1/chat/completions","fake-test-secret","base",client);
        service.attachModelPolicy(new AgentModelPolicyService(store));
        try(var trace=AgentTrace.open()) {
            AgentTrace.phase("INTENT");assertEquals("OK",service.completeForHost("test","test","model.example",2048,10000));
            var call=AgentTrace.snapshot().modelCalls().get(0);assertEquals("small",call.requestedModel());assertEquals(512,call.outputLimit());
            assertEquals(1000L,call.usage().inputTokens());assertEquals(0,call.estimatedCost().compareTo(new BigDecimal("0.00192")));
            assertFalse(json.writeValueAsString(call).contains("fake-test-secret"));
        }
        assertNull(AgentTrace.snapshot());
        var capture=ArgumentCaptor.forClass(HttpRequest.class);verify(client).sendAsync(capture.capture(),any(HttpResponse.BodyHandler.class));
        assertEquals("model.example",capture.getValue().uri().getHost());
        var body=new CompletableFuture<String>();var bytes=new ByteArrayOutputStream();
        capture.getValue().bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<ByteBuffer>() {
            public void onSubscribe(Flow.Subscription s) { s.request(Long.MAX_VALUE); }
            public void onNext(ByteBuffer buffer) { byte[] part=new byte[buffer.remaining()];buffer.get(part);bytes.writeBytes(part); }
            public void onError(Throwable error) { body.completeExceptionally(error); }
            public void onComplete() { body.complete(bytes.toString(StandardCharsets.UTF_8)); }
        });
        assertEquals("small",json.readTree(body.get()).path("model").asText());
    }

    @Test void ledgerMetadataIsScopedToTaskAndIndependentOfMessageCompletion() {
        var store=mock(AiEvidenceRepository.class);var policy=new AgentModelPolicyService(store);
        var call=new AgentTelemetry.ModelCall("call-1","INTENT","m","m","COMPLETED",1,100,128,new AgentTelemetry.Usage(10L,2L,0L,0L,null,"PROVIDER_REPORTED"),null,null,null);
        policy.recordUsage("task-1",call);
        verify(store).put("AI_MODEL_USAGE","call-1","task-1",call);
        policy.recordUsage(null,call);verifyNoMoreInteractions(store);
    }

    @Test void roleAndPriceSnapshotsDoNotChangeInTheMiddleOfOneTask() {
        Object owner=new Object();var first=new AgentModelPolicyService.Settings(1,Map.of(),List.of());var changed=new AgentModelPolicyService.Settings(2,Map.of(),List.of());
        try(var trace=AgentTrace.open()) {
            assertEquals(first,AgentTrace.modelPolicy(owner,()->first));
            assertEquals(first,AgentTrace.modelPolicy(owner,()->changed));
        }
        try(var trace=AgentTrace.open()) { assertEquals(changed,AgentTrace.modelPolicy(owner,()->changed)); }
    }

}
