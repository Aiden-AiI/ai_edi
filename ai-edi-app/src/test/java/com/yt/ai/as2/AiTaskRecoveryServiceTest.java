package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.ai.adapter.repository.IAiRecordRepository;
import com.yt.ai.infrastructure.adapter.repository.AiRecordRepository;
import com.yt.ai.infrastructure.dao.AiRecordMapper;
import com.yt.ai.infrastructure.dao.Order850Mapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AiTaskRecoveryServiceTest {
    final ObjectMapper json=new ObjectMapper();
    IAiRecordRepository records;
    AiTaskRecoveryService recovery;
    JdbcTemplate jdbc;
    @BeforeEach void setup() {
        var source=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        new Order850Mapper(source,json,true);
        records=new AiRecordRepository(new AiRecordMapper(source));
        recovery=new AiTaskRecoveryService(records,json);
        jdbc=new JdbcTemplate(source);
    }
    @Test void restartRecoversAllBatchesIncludingFormattedJsonButLeavesCompletedMessagesAndPlans() throws Exception {
        for(int i=0;i<231;i++) records.put("MESSAGE",String.format("task-%03d",i),"","{\n  \"status\" : \"RUNNING\", \"custom\":\"preserved\", \"execution\":{\"status\":\"RUNNING\",\"steps\":[{\"status\":\"RUNNING\"}]}\n}");
        records.put("MESSAGE","completed","","{\"status\":\"COMPLETED\",\"text\":\"RUNNING\"}");
        records.put("PLAN","plan","","{\"status\":\"APPLYING\"}");
        recovery.interruptAgentMessages();
        assertEquals(231,jdbc.queryForObject("SELECT COUNT(*) FROM edi_ai_record WHERE kind='MESSAGE' AND document_json LIKE '%RESTARTED%'",Integer.class));
        var last=json.readTree(records.get("MESSAGE","task-230"));
        assertEquals("ERROR",last.path("status").asText());assertEquals("ERROR",last.path("execution").path("steps").get(0).path("status").asText());
        assertEquals("preserved",last.path("custom").asText());assertEquals("COMPLETED",json.readTree(records.get("MESSAGE","completed")).path("status").asText());
        assertEquals("APPLYING",json.readTree(records.get("PLAN","plan")).path("status").asText());
    }
    @Test void expiryRequiresPlanReviewAndClosesMessageTraceWithoutReplayingAnything() throws Exception {
        records.put("PLAN","plan","","{\"status\":\"APPLYING\"}");
        records.put("MESSAGE","message","","{\"status\":\"RUNNING\",\"execution\":{\"status\":\"RUNNING\",\"steps\":[{\"status\":\"RUNNING\"}]}}");
        records.put("ANALYSIS","analysis","","{\"status\":\"QUEUED\"}");
        jdbc.update("UPDATE edi_ai_record SET updated_at=1");
        recovery.expireTasks(2);
        assertEquals("REVIEW_REQUIRED",json.readTree(records.get("PLAN","plan")).path("status").asText());
        assertEquals("ERROR",json.readTree(records.get("ANALYSIS","analysis")).path("status").asText());
        var execution=json.readTree(records.get("MESSAGE","message")).path("execution");
        assertEquals("TIMEOUT",execution.path("stopReason").asText());assertEquals("ERROR",execution.path("steps").get(0).path("status").asText());
    }
    @Test void optimisticRecoveryCannotOverwriteConcurrentCompletion() {
        var repository=mock(IAiRecordRepository.class);
        doAnswer(invocation -> ((Callable<?>)invocation.getArgument(0)).call()).when(repository).transaction(any());
        String original="{\"status\":\"RUNNING\"}";
        when(repository.recoveryBatch("MESSAGE",null,"",200)).thenReturn(List.of(new IAiRecordRepository.StoredRecord("task","MESSAGE",original)));
        when(repository.recoveryBatch("MESSAGE",null,"task",200)).thenReturn(List.of());
        when(repository.replace(eq("MESSAGE"),eq("task"),eq(original),anyString())).thenReturn(false);
        new AiTaskRecoveryService(repository,json).interruptAgentMessages();
        verify(repository).replace(eq("MESSAGE"),eq("task"),eq(original),contains("\"status\":\"ERROR\""));
        verify(repository,never()).put(anyString(),anyString(),anyString(),anyString());
    }
    @Test void restartPreservesUsageAndEvidenceAndMarksRunningPlanInterrupted() throws Exception {
        records.put("MESSAGE","checkpoint","","{\"status\":\"RUNNING\",\"intent\":{\"policyVersion\":\"intent-v2-foundation\"},\"execution\":{\"status\":\"RUNNING\",\"steps\":[],\"telemetry\":{\"modelCalls\":[{\"requestId\":\"call-1\"}],\"evidence\":[{\"id\":\"obs-1\",\"text\":\"known fact\"}],\"plan\":[{\"goalId\":\"g1\",\"status\":\"SUCCEEDED\"},{\"goalId\":\"g2\",\"status\":\"RUNNING\"}]}}}");
        recovery.interruptAgentMessages();
        var restored=json.readTree(records.get("MESSAGE","checkpoint"));
        assertEquals("intent-v2-foundation",restored.path("intent").path("policyVersion").asText());
        var telemetry=restored.path("execution").path("telemetry");
        assertEquals("SUCCEEDED",telemetry.path("plan").get(0).path("status").asText());
        assertEquals("INTERRUPTED",telemetry.path("plan").get(1).path("status").asText());
        assertEquals("known fact",telemetry.path("evidence").get(0).path("text").asText());
        assertEquals("call-1",telemetry.path("modelCalls").get(0).path("requestId").asText());
    }

}
