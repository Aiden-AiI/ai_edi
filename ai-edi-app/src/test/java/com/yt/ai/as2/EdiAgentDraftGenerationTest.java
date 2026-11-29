package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.types.enums.EdiEnum;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.nio.file.Path;
import java.time.Duration;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class EdiAgentDraftGenerationTest {
    @TempDir Path dir;
    private final ObjectMapper json = new ObjectMapper();
    private EdiAgentService agent;
    private AiModelService model;
    private PartnerConfigurationService partners;
    private Order850Runtime orders;
    private As2Runtime as2;
    private AiEvidenceRepository store;

    @BeforeEach void setup() throws Exception {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        var db = PersistenceTestSupport.orderDatabase(ds, json);
        store = PersistenceTestSupport.evidence(ds, json, db, dir.toString());
        model = mock(AiModelService.class);
        partners = mock(PartnerConfigurationService.class);
        orders = mock(Order850Runtime.class);
        as2 = mock(As2Runtime.class);
        when(as2.self()).thenReturn(new As2Runtime.SelfView(true, true, "SELF",
                "https://self.example.com", "https://self.example.com/as2/receive", "fingerprint", "2027-01-01"));
        agent = new EdiAgentService(store, model, db, orders, partners,
                mock(OpenObserveLogService.class), as2, json);
    }

    @AfterEach void close() { agent.stop(); }

    private ObjectNode partnerIntent() {
        var intent = json.createObjectNode().put("action", "prepare_partner");
        intent.putObject("fields").put("partnerCode", "NEW").put("partnerName", "Test Partner")
                .put("as2Id", "REMOTE").put("as2Url", "https://remote.example.com/as2")
                .put("signAlgorithm", "SHA-256").put("encryptAlgorithm", "AES256_CBC")
                .put("compress", false).put("mdnSigned", true).put("mdnMode", "SYNC");
        return intent;
    }

    private EdiAgentService.Message send(String scope, String intent) throws Exception {
        when(model.completeForHost(anyString(), anyString(), anyString())).thenReturn(intent);
        var c = agent.create(scope);
        var pending = agent.send(c.id(), "生成配置草稿");
        return assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            while (true) {
                var message = agent.messages(c.id()).stream()
                        .filter(m -> m.id().equals(pending.id())).findFirst().orElseThrow();
                if (Set.of("COMPLETED", "ERROR").contains(message.status())) return message;
                Thread.sleep(5);
            }
        });
    }

    private void noConfigurationWrites() throws Exception {
        verify(partners, never()).create(any());
        verify(orders, never()).configureWorkflow(anyString(), anyBoolean(), anyInt());
    }

    @Test void completePartnerDraftUsesLocalIdentityAndWhitelistWithoutApplying() throws Exception {
        var intent = partnerIntent();
        var fields = (ObjectNode) intent.get("fields");
        fields.put("selfAs2Id", "MODEL_SELF").put("unknownField", "ignored")
                .put("enabled", true).put("token", "not-a-real-secret");
        fields.put("isaId", "REMOTE_ISA").put("selfIsaId", "LOCAL_ISA")
                .put("gsId", "REMOTE_GS").put("selfGsId", "LOCAL_GS");
        var reply = send("", intent.toString());
        assertEquals("COMPLETED", reply.status(), reply.text());
        var plan = agent.plan(reply.planId());
        assertEquals("DRAFT", plan.status());
        assertEquals("PARTNER", plan.kind());
        assertEquals("SELF", plan.fields().get("selfAs2Id"));
        assertEquals(false, plan.fields().get("compress"));
        assertEquals(true, plan.fields().get("mdnSigned"));
        assertEquals("REMOTE_ISA", plan.fields().get("isaId"));
        assertEquals("LOCAL_GS", plan.fields().get("selfGsId"));
        assertFalse(plan.fields().containsKey("unknownField"));
        assertFalse(plan.fields().containsKey("enabled"));
        assertFalse(plan.fields().containsKey("token"));
        assertTrue(plan.missing().isEmpty());
        assertEquals("已生成交易伙伴草稿。请核对下方配置。", reply.text());
        assertTrue(reply.references().isEmpty());
        var entity = EdiAgentService.entity(plan.fields());
        assertEquals(EdiEnum.PartnerStatus.DISABLED, entity.getStatus());
        assertFalse(entity.isEnabled());
        assertThrows(IllegalArgumentException.class, () -> agent.apply(plan.id(), false));
        noConfigurationWrites();
    }

    @Test void incompletePartnerDraftListsMissingFieldsInOriginalOrder() throws Exception {
        var intent = json.createObjectNode().put("action", "prepare_partner");
        intent.putObject("fields").put("partnerCode", "NEW").putNull("as2Url");
        var reply = send("", intent.toString());
        assertEquals("COMPLETED", reply.status(), reply.text());
        var plan = agent.plan(reply.planId());
        assertEquals(List.of("partnerName", "as2Id", "as2Url", "signAlgorithm", "encryptAlgorithm",
                "compress", "mdnMode", "mdnSigned"), plan.missing());
        assertFalse(plan.fields().containsKey("as2Url"));
        assertTrue(reply.text().contains("伙伴名称"));
        assertTrue(reply.text().contains("MDN 回执模式"));
        assertTrue(reply.text().contains("草稿卡片里填写"));
        assertThrows(IllegalStateException.class, () -> agent.apply(plan.id(), true));
        var filled = agent.supplement(plan.id(), Map.of(
                "partnerName", "知行之桥测试环境",
                "as2Id", "ai_edi_test",
                "as2Url", "http://test-us-edi.cht-group.net/pub/Receive.rsb",
                "signAlgorithm", "SHA-256",
                "encryptAlgorithm", "AES256_CBC",
                "compress", true,
                "mdnMode", "SYNC",
                "mdnSigned", true));
        assertTrue(filled.missing().isEmpty());
        assertEquals("知行之桥测试环境", filled.fields().get("partnerName"));
        var replies = agent.messages(reply.conversationId()).stream().filter(m -> m.role().equals("assistant")).toList();
        assertEquals(1, replies.size());
        assertTrue(replies.get(0).text().contains("请核对下方配置"));
        noConfigurationWrites();
    }

    @Test void unconfiguredLocalIdentityRemainsMissingInsteadOfTrustingModel() throws Exception {
        when(as2.self()).thenReturn(new As2Runtime.SelfView(false, true, "",
                "", "", "", ""));
        var intent = partnerIntent();
        ((ObjectNode) intent.get("fields")).put("selfAs2Id", "MODEL_SELF");
        var reply = send("", intent.toString());
        var plan = agent.plan(reply.planId());
        assertEquals(List.of("selfAs2Id"), plan.missing());
        assertFalse(plan.fields().containsKey("selfAs2Id"));
        noConfigurationWrites();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"action\":\"prepare_partner\"}",
            "{\"action\":\"prepare_partner\",\"fields\":null}",
            "{\"action\":\"prepare_partner\",\"fields\":[]}"
    })
    void missingOrNonObjectFieldsFailWithoutPersistingDraft(String intent) throws Exception {
        var reply = send("", intent);
        assertEquals("ERROR", reply.status());
        assertEquals("缺少伙伴草稿字段", reply.text());
        assertEquals("", reply.planId());
        assertTrue(store.list("PLAN", reply.conversationId(), EdiAgentService.Plan.class).isEmpty());
        noConfigurationWrites();
    }

    @ParameterizedTest
    @ValueSource(strings = {"compress", "mdnSigned"})
    void stringBooleanIsRejectedWithoutPersistingDraft(String key) throws Exception {
        var intent = partnerIntent();
        ((ObjectNode) intent.get("fields")).put(key, "false");
        var reply = send("", intent.toString());
        assertEquals("ERROR", reply.status());
        assertEquals("布尔配置类型不正确", reply.text());
        assertEquals("", reply.planId());
        assertTrue(store.list("PLAN", reply.conversationId(), EdiAgentService.Plan.class).isEmpty());
        noConfigurationWrites();
    }

    @Test void workflowDefaultsTemplateAndFreezesCurrentRevision() throws Exception {
        when(orders.workflow("P")).thenReturn(new Order850Runtime.Workflow("P", true, 7,
                List.of("AS2", "X12", "MAP", "REST")));
        var reply = send("P", "{\"action\":\"prepare_workflow\"}");
        assertEquals("COMPLETED", reply.status(), reply.text());
        var plan = agent.plan(reply.planId());
        assertEquals("WORKFLOW", plan.kind());
        assertEquals("DRAFT", plan.status());
        assertEquals(Map.of("partnerCode", "P", "template", "inbound_850_to_http",
                "workflowRevision", 7), plan.fields());
        assertTrue(plan.missing().isEmpty());
        assertEquals("已生成850工作流草稿。请核对下方配置。", reply.text());
        assertTrue(plan.detail().contains("应用会暂停"));
        assertThrows(IllegalArgumentException.class, () -> agent.apply(plan.id(), false));
        noConfigurationWrites();
    }

    @Test void explicitWorkflowPartnerOverridesConversationScope() throws Exception {
        when(orders.workflow("P")).thenReturn(new Order850Runtime.Workflow("P", false, 3, List.of()));
        var reply = send("Q", "{\"action\":\"prepare_workflow\",\"partner\":\"P\",\"template\":\"inbound_850_to_http\"}");
        assertEquals("COMPLETED", reply.status(), reply.text());
        assertEquals("P", agent.plan(reply.planId()).fields().get("partnerCode"));
        verify(orders, never()).workflow("Q");
        noConfigurationWrites();
    }

    @Test void workflowWithoutPartnerFailsBeforeReadingConfiguration() throws Exception {
        var reply = send("", "{\"action\":\"prepare_workflow\"}");
        assertEquals("ERROR", reply.status());
        assertEquals("创建工作流请先选择交易伙伴", reply.text());
        assertEquals("", reply.planId());
        verifyNoInteractions(orders);
        noConfigurationWrites();
    }

    @Test void outboundWorkflowTemplateDraftSucceedsAndUnknownTemplateIsRejected() throws Exception {
        var okReply = send("P", "{\"action\":\"prepare_workflow\",\"template\":\"outbound_856\"}");
        assertEquals("COMPLETED", okReply.status());
        assertEquals("outbound_856", agent.plan(okReply.planId()).fields().get("template"));
        noConfigurationWrites();

        var badReply = send("P", "{\"action\":\"prepare_workflow\",\"template\":\"outbound_999\"}");
        assertEquals("ERROR", badReply.status());
        assertTrue(badReply.text().contains("不支持"));
        assertEquals("", badReply.planId());
        verifyNoInteractions(orders);
        noConfigurationWrites();
    }
}
