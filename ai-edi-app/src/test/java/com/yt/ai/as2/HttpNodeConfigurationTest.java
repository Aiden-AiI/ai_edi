package com.yt.ai.as2;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.translation.service.X12TestMessageGenerator;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;
class HttpNodeConfigurationTest {
    @TempDir Path dir;
    final ObjectMapper json=new ObjectMapper();
    Order850Runtime.HttpNode node(String auth,String format,String rule){return new Order850Runtime.HttpNode(true,false,"https://example.com/custom/orders?source=edi","PATCH",format,auth,"X-API-Key","user",null,Map.of("X-Source","EDI"),15000,rule);}
    @Test void buildsConfiguredMethodUrlAndAuthenticationWithoutFixedPaths()throws Exception {
        for(String auth:List.of("NONE","HEADER","BEARER","BASIC")){
            var n=node(auth,"ARRAY","JSON_FIELDS");Order850Runtime.validateHttp(n);
            var req=Order850Runtime.httpRequest(n,"credential",json.createArrayNode(),"idem",json);
            assertEquals("PATCH",req.method());assertEquals(n.url(),req.uri().toString());assertEquals(15000,req.timeout().orElseThrow().toMillis());assertEquals("EDI",req.headers().firstValue("X-Source").orElseThrow());
            if(auth.equals("NONE"))assertTrue(req.headers().firstValue("Authorization").isEmpty());
            if(auth.equals("HEADER"))assertEquals("credential",req.headers().firstValue("X-API-Key").orElseThrow());
            if(auth.equals("BEARER"))assertEquals("Bearer credential",req.headers().firstValue("Authorization").orElseThrow());
            if(auth.equals("BASIC"))assertEquals("Basic "+Base64.getEncoder().encodeToString("user:credential".getBytes(StandardCharsets.UTF_8)),req.headers().firstValue("Authorization").orElseThrow());
        }
    }
    @Test void nodeSuccessRuleAndResponseErrorsAreRespected()throws Exception {
        assertTrue(Order850Runtime.httpResponse(node("NONE","OBJECT","HTTP_STATUS"),204,new byte[0],json).success());
        assertTrue(Order850Runtime.httpResponse(node("NONE","OBJECT","JSON_FIELDS"),200,"{}".getBytes(),json).uncertain());
        assertFalse(Order850Runtime.httpResponse(node("NONE","OBJECT","JSON_FIELDS"),200,"{\"success\":false,\"errCode\":\"SKU_MISSING\"}".getBytes(),json).success());
        assertTrue(Order850Runtime.httpResponse(node("NONE","OBJECT","HTTP_STATUS"),500,"error".getBytes(),json).uncertain());
    }
    @Test void persistedCredentialsAreEncryptedRetainedAndNotReturned()throws Exception {
        var h=new Order850RuntimeTest();try {
            var rt=h.runtime(h.partners(h.partner()),json,dir.toString(),"test-long-keystore-password",(c,b,k)->new Order850Runtime.Delivery(true,"success"));
            var n=node("BEARER","ARRAY","JSON_FIELDS");var view=rt.configureHttp("TEST",new Order850Runtime.HttpNode(n.enabled(),n.autoPush(),n.url(),n.method(),n.bodyMode(),n.authType(),n.authHeader(),n.username(),"secret-test-value",n.headers(),n.timeoutMs(),n.successMode()));
            assertTrue(view.secretConfigured());assertFalse(json.writeValueAsString(view).contains("secret-test-value"));assertFalse(Files.readString(dir.resolve("order850/http/TEST.json")).contains("secret-test-value"));
            assertTrue(rt.configureHttp("TEST",n).secretConfigured());assertThrows(IllegalArgumentException.class,()->rt.configureHttp("TEST",node("BASIC","ARRAY","JSON_FIELDS")));
            assertFalse(rt.configureHttp("TEST",node("NONE","ARRAY","JSON_FIELDS")).secretConfigured());
        }finally{h.close();}
    }
    @Test void customArrayEndpointOverridesLegacyForceBatchAndRequestIsArchived()throws Exception {
        var h=new Order850RuntimeTest();try {
            var rt=h.runtime(h.partners(h.partner()),json,dir.toString(),"test-long-keystore-password",(c,b,k)->{assertEquals("https://example.com/custom/orders?source=edi",c.endpoint());assertTrue(b.isArray());assertNull(c.token());return new Order850Runtime.Delivery(true,"success");});
            rt.configure("TEST",h.config());rt.configureHttp("TEST",node("NONE","ARRAY","JSON_FIELDS"));
            byte[] edi=X12TestMessageGenerator.generate(h.partner(),X12TestMessageGenerator.Direction.INBOUND).content().getBytes(StandardCharsets.UTF_8);
            h.inbox(new As2FileStore(dir,json),"custom",edi);rt.poll();rt.awaitIdle();rt.poll();rt.awaitIdle();
            var job=rt.jobs("TEST").get(0);assertEquals("SYNCED",rt.push("TEST",job.id(),true).status());var trace=rt.orderTrace("TEST",job.id());assertTrue(trace.requests().values().stream().allMatch(r->r.body().isArray()&&r.endpoint().contains("/custom/orders")));
        }finally{h.close();}
    }
    @Test void rejectsHeaderInjectionAndReservedHeaders(){
        var n=node("NONE","ARRAY","JSON_FIELDS");assertThrows(IllegalArgumentException.class,()->Order850Runtime.validateHttp(new Order850Runtime.HttpNode(n.enabled(),n.autoPush(),n.url(),n.method(),n.bodyMode(),n.authType(),n.authHeader(),n.username(),null,Map.of("X-Test","evil\r\nInjected: value"),15000,n.successMode())));
        assertThrows(IllegalArgumentException.class,()->Order850Runtime.validateHttp(new Order850Runtime.HttpNode(n.enabled(),n.autoPush(),n.url(),n.method(),n.bodyMode(),n.authType(),n.authHeader(),n.username(),null,Map.of("Authorization","secret"),15000,n.successMode())));
    }
    @Test void missingNodeFieldsReturnParameterErrorsInsteadOfNullPointer() {
        var n=node("NONE","OBJECT","JSON_FIELDS");
        for(int missing=0;missing<5;missing++) {
            var malformed=new Order850Runtime.HttpNode(true,false,missing==0?"/orders":n.url(),missing==1?null:n.method(),missing==2?null:n.bodyMode(),missing==3?null:n.authType(),n.authHeader(),n.username(),null,n.headers(),n.timeoutMs(),missing==4?null:n.successMode());
            assertThrows(IllegalArgumentException.class,()->Order850Runtime.validateHttp(malformed));
        }
        var headers=new HashMap<String,String>();headers.put(null,"value");
        assertThrows(IllegalArgumentException.class,()->Order850Runtime.validateHttp(new Order850Runtime.HttpNode(true,false,n.url(),n.method(),n.bodyMode(),n.authType(),n.authHeader(),n.username(),null,headers,n.timeoutMs(),n.successMode())));
    }
}
