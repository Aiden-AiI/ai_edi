package com.yt.ai.genericworkflow.v1;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yt.ai.as2.AdminAccessFilter;
import com.yt.ai.domain.genericworkflow.CanonicalJson;
import com.yt.ai.domain.genericworkflow.WorkflowModel.Definition;
import com.yt.ai.infrastructure.dao.genericworkflow.JdbcWorkflowRepository;
import com.yt.ai.infrastructure.translation.StaediTranslationService;
import java.nio.file.Path;
import java.util.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class V1WorkflowApiMySqlTest {
    @TempDir Path root;final ObjectMapper json=new ObjectMapper();V1Runtime runtime;MockMvc mvc;
    static final String BASE="/api/admin/generic-workflows/v1/partners/test/invoice-test";
    @BeforeAll static void guard(){JdbcWorkflowRepositoryMySqlTest.guard();}
    @BeforeEach void setup()throws Exception{
        JdbcWorkflowRepositoryMySqlTest.clean();var repo=new JdbcWorkflowRepository(JdbcWorkflowRepositoryMySqlTest.source,json);repo.initialize();
        for(String id:List.of("invoice-json-test","invoice-x12-test"))repo.register(id,1,fixture(id));
        runtime=new V1Runtime(JdbcWorkflowRepositoryMySqlTest.source,root,new V1Runtime.Registry(List.of(),List.of(),ref->null,ref->null),new StaediTranslationService((p,d,t)->{throw new AssertionError("No production controls");}),json);
        mvc=MockMvcBuilders.standaloneSetup(new V1WorkflowController(runtime)).addFilters(new AdminAccessFilter(""),new V1RequestLimitFilter()).build();
    }
    @AfterEach void close()throws Exception{runtime.close();JdbcWorkflowRepositoryMySqlTest.clean();}
    JsonNode fixture(String id)throws Exception{try(var in=getClass().getResourceAsStream("/generic-workflow/"+id+".json")){return json.readTree(in);}}
    void publish(JsonNode definition)throws Exception{
        var body=json.createObjectNode().put("expectedVersion",0);body.set("definition",definition);
        mvc.perform(put(BASE).contentType("application/json").content(json.writeValueAsBytes(body))).andExpect(status().isOk());
        mvc.perform(post(BASE+"/publish").contentType("application/json").content("{\"expectedVersion\":1}")).andExpect(status().isOk());
    }
    JsonNode run()throws Exception{var body=json.createObjectNode().put("revision",1).put("idempotencyKey","api");body.set("payload",fixture("invoice-sample"));return json.readTree(mvc.perform(post(BASE+"/run").contentType("application/json").content(json.writeValueAsBytes(body))).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());}
    @Test void sixNode810ApiAndScopedHistory()throws Exception{publish(fixture("invoice-workflow"));var execution=run();assertEquals("SUCCESS",execution.path("state").asText());String id=execution.path("id").asText();mvc.perform(get(BASE+"/executions/"+id+"/attempts")).andExpect(status().isOk());mvc.perform(get(BASE+"/executions")).andExpect(status().isOk());mvc.perform(get(BASE.replace("test/invoice-test","other/invoice-test")+"/executions/"+id)).andExpect(status().isNotFound());}
    @Test void manualReconcileThenResumeDoesNotRepeatConnector()throws Exception{var definition=(ObjectNode)fixture("invoice-workflow");((ObjectNode)definition.path("nodes").get(5).path("configuration")).put("connectorId","mock-as2-unconfirmed");publish(definition);var e=run();assertEquals("UNCONFIRMED",e.path("state").asText());String path=BASE+"/executions/"+e.path("id").asText();mvc.perform(post(path+"/resume")).andExpect(status().isConflict());mvc.perform(post(path+"/nodes/send/reconcile").contentType("application/json").content("{\"result\":{\"status\":\"SUCCESS\",\"output\":{\"operatorVerified\":true}},\"evidenceNote\":\"Mock accepted result verified by operator\"}")).andExpect(status().isOk());var completed=json.readTree(mvc.perform(post(path+"/resume")).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());assertEquals("SUCCESS",completed.path("state").asText());assertEquals(1,runtime.repository().attempts(e.path("id").asText()).stream().filter(a->a.node().equals("send")).count());assertEquals(1,runtime.repository().audit(e.path("id").asText()).size());}
    @Test void adminGuardAndBoundedRequestBody()throws Exception{mvc.perform(post("/api/admin/generic-workflows/v1/recover").with(r->{r.setRemoteAddr("203.0.113.4");return r;})).andExpect(status().isForbidden());mvc.perform(put(BASE).contentType("application/json").content("x".repeat(1048577))).andExpect(status().isPayloadTooLarge());}
    @Test void v1DefaultsOffAndDoesNotRegisterDatasource(){try(var ctx=new AnnotationConfigApplicationContext()){ctx.register(V1RuntimeConfiguration.class,V1WorkflowController.class,V1RequestLimitFilter.class);ctx.refresh();assertTrue(ctx.getBeansOfType(V1Runtime.class).isEmpty());assertTrue(ctx.getBeansOfType(DataSource.class).isEmpty());assertTrue(ctx.getBeansOfType(V1WorkflowController.class).isEmpty());}}
}
