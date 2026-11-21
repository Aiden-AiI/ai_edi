package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.as2.intent.IntentRecognitionService;
import com.yt.ai.as2.runtime.AgentMemoryService;
import com.yt.ai.as2.runtime.AgentModelPolicyService;
import com.yt.ai.as2.runtime.AgentResumeService;
import com.yt.ai.as2.runtime.AgentTaskEventJournal;
import com.yt.ai.as2.runtime.AgentRetentionService;
import com.yt.ai.as2.runtime.AgentArchiveService;
import com.yt.ai.domain.ai.model.AgentQueueFullException;
import com.yt.ai.domain.ai.model.ConversationTaskState;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AgentIntentControllerTest {
    @Test void exposesCurrentExecutionCapacityWithoutStartingWork() throws Exception {
        var agent=mock(EdiAgentService.class);
        when(agent.executionCapacity()).thenReturn(new EdiAgentService.ExecutionCapacity(2,8));
        var mvc=MockMvcBuilders.standaloneSetup(new AgentRuntimeController(mock(AgentRuntimeService.class),mock(ExternalMcpService.class),agent)).build();
        mvc.perform(get("/api/admin/ai/agent/execution-capacity")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.active").value(2)).andExpect(jsonPath("$.data.limit").value(8));
        verify(agent).executionCapacity();verifyNoMoreInteractions(agent);
    }
    @Test void archiveEndpointsKeepPreviewAndExecutionSeparateAndExposePolicyAndAudit() throws Exception {
        var archive=mock(AgentArchiveService.class);
        var controller=new AgentRuntimeController(mock(AgentRuntimeService.class),mock(ExternalMcpService.class),mock(EdiAgentService.class));
        controller.attachArchive(archive);
        var mvc=MockMvcBuilders.standaloneSetup(controller).build();
        mvc.perform(get("/api/admin/ai/agent/archive/config")).andExpect(status().isOk());
        verify(archive).policy();
        mvc.perform(get("/api/admin/ai/agent/archive/stats")).andExpect(status().isOk());
        verify(archive).usage();
        mvc.perform(get("/api/admin/ai/agent/archive/runs").param("limit","10")).andExpect(status().isOk());
        verify(archive).runs(10);
        mvc.perform(get("/api/admin/ai/agent/archive/verify").param("batchId","batch-1").param("cursor","evt:1").param("limit","20")).andExpect(status().isOk());
        verify(archive).verify("batch-1","evt:1",20);
        mvc.perform(get("/api/admin/ai/agent/archive").param("kind","AGENT_EVIDENCE")).andExpect(status().isOk());
        verify(archive).batch("AGENT_EVIDENCE","",50,true);
        mvc.perform(post("/api/admin/ai/agent/archive").param("kind","AI_MODEL_USAGE").param("cursor","call-1").param("limit","20"))
                .andExpect(status().isOk());
        verify(archive).batch("AI_MODEL_USAGE","call-1",20,false);
    }
    @Test void retentionPreviewAndCleanupUseSeparateMethodsAndBoundedCursors() throws Exception {
        var retention=mock(AgentRetentionService.class);
        var controller=new AgentRuntimeController(mock(AgentRuntimeService.class),mock(ExternalMcpService.class),mock(EdiAgentService.class));
        controller.attachRetention(retention);
        var mvc=MockMvcBuilders.standaloneSetup(controller).build();
        mvc.perform(get("/api/admin/ai/agent/retention").param("kind","AGENT_DISPATCH")).andExpect(status().isOk());
        verify(retention).batch("AGENT_DISPATCH","",50,true);
        mvc.perform(post("/api/admin/ai/agent/retention").param("kind","AGENT_CHECKPOINT").param("cursor","checkpoint:prior").param("limit","20")).andExpect(status().isOk());
        verify(retention).batch("AGENT_CHECKPOINT","checkpoint:prior",20,false);
    }
    @Test void queueFullReturns503ForBothNewRequestAndResume() throws Exception {
        var agent=mock(EdiAgentService.class);
        // 控制器使用带 webSearch/provider/model 的重载；只桩两参重载会返回 null 而走成 200。
        when(agent.send("c","request",false,null,null)).thenThrow(new AgentQueueFullException());
        when(agent.resume("c","source")).thenThrow(new AgentQueueFullException());
        var controller=new AgentRuntimeController(mock(AgentRuntimeService.class),mock(ExternalMcpService.class),agent);
        var mvc=MockMvcBuilders.standaloneSetup(new EdiAgentController(agent,mock(AgentMessageStreamService.class)),controller)
                .setControllerAdvice(new AgentAdmissionExceptionHandler()).build();
        mvc.perform(post("/api/admin/ai/conversations/c/messages").contentType(MediaType.APPLICATION_JSON).content("{\"text\":\"request\"}"))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("AGENT_QUEUE_FULL"));
        mvc.perform(post("/api/admin/ai/conversations/c/messages/source/resume"))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("AGENT_QUEUE_FULL"));
    }
    @Test void exposesReadOnlyTaskEventCursor() throws Exception {
        var agent=mock(EdiAgentService.class);var runtime=mock(AgentRuntimeService.class);var external=mock(ExternalMcpService.class);
        when(agent.taskEvents("c","task",7,20)).thenReturn(new AgentTaskEventJournal.Page(List.of(),7,false));
        var mvc=MockMvcBuilders.standaloneSetup(new AgentRuntimeController(runtime,external,agent)).build();
        mvc.perform(get("/api/admin/ai/conversations/c/messages/task/events").param("afterSequence","7").param("limit","20"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.nextSequence").value(7)).andExpect(jsonPath("$.data.hasMore").value(false));
        verify(agent).taskEvents("c","task",7,20);verifyNoMoreInteractions(agent);verifyNoInteractions(runtime,external);
    }
    @Test void exposesReadOnlyStepAndAttemptStates() throws Exception {
        var agent=mock(EdiAgentService.class);
        when(agent.taskStates("c","task",AgentTaskEventJournal.STEP_KIND,2,20))
                .thenReturn(new AgentTaskEventJournal.StatePage(List.of(),List.of(),2,false));
        var mvc=MockMvcBuilders.standaloneSetup(new AgentRuntimeController(mock(AgentRuntimeService.class),mock(ExternalMcpService.class),agent)).build();
        mvc.perform(get("/api/admin/ai/conversations/c/messages/task/states").param("kind","AGENT_STEP")
                        .param("afterSequence","2").param("limit","20"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.nextSequence").value(2));
        verify(agent).taskStates("c","task",AgentTaskEventJournal.STEP_KIND,2,20);
    }
    @Test void resumeQueryIsReadOnlyAndPostCreatesOnlyExplicitContinuation() throws Exception {
        var agent=mock(EdiAgentService.class); var runtime=mock(AgentRuntimeService.class); var external=mock(ExternalMcpService.class);
        var mvc=MockMvcBuilders.standaloneSetup(new AgentRuntimeController(runtime,external,agent)).build();
        when(agent.resumeStatus("c","source")).thenReturn(new AgentResumeService.Availability(true,"READ_ONLY_CHECKPOINT",1,1,0,""));
        mvc.perform(get("/api/admin/ai/conversations/c/messages/source/resume")).andExpect(status().isOk()).andExpect(jsonPath("$.data.canResume").value(true));
        verify(agent,never()).resume(anyString(),anyString());
        mvc.perform(post("/api/admin/ai/conversations/c/messages/source/resume").contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isOk());
        verify(agent).resume("c","source"); verifyNoInteractions(runtime,external);
    }
    @Test void exposesReadOnlyConversationTaskProjection() throws Exception {
        var agent=mock(EdiAgentService.class);
        when(agent.taskState("conversation")).thenReturn(ConversationTaskState.empty());
        var mvc=MockMvcBuilders.standaloneSetup(new EdiAgentController(agent,mock(AgentMessageStreamService.class))).build();
        mvc.perform(get("/api/admin/ai/conversations/conversation/task-state")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sourceMessageId").value(""));
        verify(agent).taskState("conversation"); verify(agent,never()).send(anyString(),anyString()); verify(agent,never()).apply(anyString(),anyBoolean());
    }
    @Test void exposesRolePoliciesAndExplicitMemoryWithoutGivingThemToolPermissions() throws Exception {
        var agent=mock(EdiAgentService.class);var runtime=mock(AgentRuntimeService.class);var external=mock(ExternalMcpService.class);
        var policy=mock(AgentModelPolicyService.class);var memory=mock(AgentMemoryService.class);
        var controller=new AgentRuntimeController(runtime,external,agent);controller.attachModelPolicy(policy);controller.attachMemory(memory);
        var mvc=MockMvcBuilders.standaloneSetup(controller).build();
        var settings=new AgentModelPolicyService.Settings(0,Map.of(),List.of());
        when(policy.settings()).thenReturn(settings);when(policy.save(settings)).thenReturn(settings);
        mvc.perform(get("/api/admin/ai/agent/model-policy")).andExpect(status().isOk()).andExpect(jsonPath("$.data.revision").value(0));
        mvc.perform(put("/api/admin/ai/agent/model-policy").contentType(MediaType.APPLICATION_JSON).content(new ObjectMapper().writeValueAsString(settings))).andExpect(status().isOk());
        when(memory.list("PARTNER:A")).thenReturn(List.of());
        mvc.perform(get("/api/admin/ai/agent/memory").param("scope","PARTNER:A")).andExpect(status().isOk());
        when(memory.delete("PARTNER:A","rule",3)).thenReturn(true);
        mvc.perform(delete("/api/admin/ai/agent/memory/rule").param("scope","PARTNER:A").param("revision","3")).andExpect(status().isOk()).andExpect(jsonPath("$.data").value(true));
        verify(policy).save(settings);verify(memory).delete("PARTNER:A","rule",3);verifyNoInteractions(runtime,external,agent);
    }
    @Test void exposesRevisionedIntentSettingsWithoutChangingRuntimeSettings() throws Exception {
        var agent=mock(EdiAgentService.class);
        var runtime=mock(AgentRuntimeService.class);
        var external=mock(ExternalMcpService.class);
        var mvc=MockMvcBuilders.standaloneSetup(new AgentRuntimeController(runtime,external,agent)).build();
        when(agent.intentSettings()).thenReturn(new IntentRecognitionService.Settings(0,IntentRecognitionService.Mode.OFF,10000));
        mvc.perform(get("/api/admin/ai/agent/intent/settings")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.mode").value("OFF"));
        var input=new IntentRecognitionService.Settings(0,IntentRecognitionService.Mode.ENFORCE,5000);
        when(agent.saveIntentSettings(input)).thenReturn(new IntentRecognitionService.Settings(1,IntentRecognitionService.Mode.ENFORCE,5000));
        mvc.perform(put("/api/admin/ai/agent/intent/settings").contentType(MediaType.APPLICATION_JSON)
                .content(new ObjectMapper().writeValueAsString(input))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.revision").value(1)).andExpect(jsonPath("$.data.mode").value("ENFORCE"));
        verify(agent).saveIntentSettings(input); verifyNoInteractions(runtime,external);
    }
}
