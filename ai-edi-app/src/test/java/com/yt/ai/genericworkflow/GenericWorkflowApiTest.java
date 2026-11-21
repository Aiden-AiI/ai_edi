package com.yt.ai.genericworkflow;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yt.ai.as2.AdminAccessFilter;
import com.yt.ai.domain.genericworkflow.*;
import com.yt.ai.domain.genericworkflow.WorkflowModel.*;
import com.yt.ai.infrastructure.translation.StaediTranslationService;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mock.web.*;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
class GenericWorkflowApiTest {
 @TempDir Path root;ObjectMapper json=new ObjectMapper();GenericFileStore store;MockMvc mvc;
 JsonNode fixture(String name)throws Exception{try(var in=getClass().getResourceAsStream("/generic-workflow/"+name+".json")){return json.readTree(in);}}
 @BeforeEach void setup()throws Exception{store=new GenericFileStore(root,json);store.register("invoice-json-test",1,fixture("invoice-json-test"));store.register("invoice-x12-test",1,fixture("invoice-x12-test"));var t=new StaediTranslationService((p,d,c)->1);var service=new GenericWorkflowService(store,new WorkflowEngine(new BuiltinNodes(store,store,t,store::nextControl,BuiltinNodes.mockConnectors(),json).handlers()),json);mvc=MockMvcBuilders.standaloneSetup(new GenericWorkflowController(service,store,json)).addFilters(new AdminAccessFilter("test-admin-token-at-least-24-characters"),new GenericRequestLimitFilter()).build();}
 @AfterEach void close()throws Exception{store.close();}
 @Test void adminAuthorizationAndLifecycleUseRealDag()throws Exception{
  String path="/api/admin/generic-workflows/partners/test/invoice-test",token="Bearer test-admin-token-at-least-24-characters";
  mvc.perform(get(path)).andExpect(status().isForbidden());
  mvc.perform(put(path).header("Authorization",token).contentType("application/json").content(json.writeValueAsBytes(Map.of("revision",0,"definition",fixture("invoice-workflow"))))).andExpect(status().isOk()).andExpect(jsonPath("$.data.revision").value(1));
  mvc.perform(post(path+"/validate").header("Authorization",token).contentType("application/json").content("{\"revision\":1}")).andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("VALIDATED"));
  mvc.perform(post(path+"/publish").header("Authorization",token).contentType("application/json").content("{\"revision\":1}")).andExpect(status().isOk());
  mvc.perform(post(path+"/webhook-test").header("Authorization",token).contentType("application/json").content(json.writeValueAsBytes(Map.of("revision",1,"idempotencyKey","api-test","payload",fixture("invoice-sample"))))).andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("SUCCESS")).andExpect(jsonPath("$.data.nodes.send.status").value("SUCCESS"));
 }
 @Test void defaultFeatureFlagDoesNotCreateRuntime(){new ApplicationContextRunner().withUserConfiguration(GenericWorkflowConfiguration.class).run(context->{assertFalse(context.containsBean("genericFileStore"));assertFalse(context.containsBean("genericWorkflowService"));});}
 @Test void requestLimitRejectsChunkedBodyBeforeController()throws Exception{
  var filter=new GenericRequestLimitFilter();var request=new MockHttpServletRequest("POST","/api/admin/generic-workflows/test"){public long getContentLengthLong(){return -1;}};request.setContent(new byte[1024*1024+1]);var response=new MockHttpServletResponse();boolean[] invoked={false};filter.doFilter(request,response,(r,s)->invoked[0]=true);assertEquals(413,response.getStatus());assertFalse(invoked[0]);
 }
 @Test void connectorExceptionIsUnconfirmedEvenWithoutResponse()throws Exception{
  var doc=(ObjectNode)fixture("invoice-workflow");((ObjectNode)doc.path("nodes").get(5).path("configuration")).put("connectorId","uncertain");var t=new StaediTranslationService((p,d,c)->1);
  var nodes=new BuiltinNodes(store,store,t,store::nextControl,Map.of("uncertain",(ctx,artifact)->{throw new IllegalStateException("Simulated timeout");}),json);
  var run=new WorkflowEngine(nodes.handlers()).run("throw",new Revision(1,json.treeToValue(doc,Definition.class)),fixture("invoice-sample"),(n,r)->{});assertEquals(Status.UNCONFIRMED,run.status());
 }
}
