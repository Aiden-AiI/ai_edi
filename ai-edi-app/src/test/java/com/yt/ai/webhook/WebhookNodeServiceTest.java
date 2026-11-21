package com.yt.ai.webhook;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.order856.adapter.repository.IOrder856Repository;
import com.yt.ai.domain.workflow.adapter.repository.IWorkflowRepository;
import com.yt.ai.domain.workflow.model.WorkflowGraph;
import com.yt.ai.domain.workflow.webhook.IWebhookRepository;
import com.yt.ai.infrastructure.adapter.repository.WebhookRepository;
import com.yt.ai.infrastructure.dao.WebhookMapper;
import com.yt.ai.order855.Order855Service;
import com.yt.ai.order856.Order856Service;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WebhookNodeServiceTest {
    static final String TOKEN="0123456789abcdef0123456789abcdef";
    WebhookNodeService service; IWebhookRepository store; IWorkflowRepository flows;
    Order855Service confirmation; Order856Service shipment; DriverManagerDataSource source;
    @BeforeEach void setup() {
        source=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        store=new WebhookRepository(new WebhookMapper(source,new ObjectMapper(),true));
        flows=mock(IWorkflowRepository.class);confirmation=mock(Order855Service.class);shipment=mock(Order856Service.class);
        when(shipment.workflow("TEST")).thenReturn(new IOrder856Repository.Workflow(true,1));
        when(shipment.configuration("TEST")).thenReturn(new Order856Service.ConfigurationView(true,false,false,"/legacy"));
        when(shipment.webhookTokenHash("TEST")).thenReturn("");
        publish("entry-1");
        service=new WebhookNodeService(store,flows,confirmation,shipment,"");
    }
    void publish(String node) {
        var graph=new WorkflowGraph("856","856",List.of(new WorkflowGraph.Node(node,"WEBHOOK","ASN",0,0)),List.of());
        when(flows.get("TEST","856")).thenReturn(new IWorkflowRepository.Design("856",1,graph,graph));
    }
    WebhookNodeService.Input input(boolean auth,boolean ips,List<String> rules,String token) { return new WebhookNodeService.Input(true,false,auth,ips,rules,token,"https://edi.example.com"); }
    @Test void storesOnlyHashSupportsRotationAndReturnsNodeUrlWithoutSecret() throws Exception {
        var view=service.save("TEST","856","entry-1",input(true,false,List.of(),TOKEN));
        assertEquals("/api/webhooks/partners/TEST/workflows/856/nodes/entry-1",view.webhookPath());
        assertTrue(view.tokenConfigured());
        var saved=store.get(new IWebhookRepository.Key("TEST","856","entry-1"));
        assertNotEquals(TOKEN,saved.tokenHash());assertEquals(64,saved.tokenHash().length());
        assertFalse(new ObjectMapper().writeValueAsString(view).contains(saved.tokenHash()));
        assertFalse(new ObjectMapper().writeValueAsString(view).contains(TOKEN));
        service.authenticate("TEST","856","entry-1","Bearer "+TOKEN,"1.2.3.4",null);
        assertEquals(401,assertThrows(ResponseStatusException.class,()->service.authenticate("TEST","856","entry-1","Bearer wrong","1.2.3.4",null)).getStatusCode().value());
        String next="fedcba9876543210fedcba9876543210";
        service.save("TEST","856","entry-1",input(true,false,List.of(),next));
        assertThrows(ResponseStatusException.class,()->service.authenticateAlias("TEST","856","Bearer "+TOKEN,"1.2.3.4",null));
        service.authenticateAlias("TEST","856","Bearer "+next,"1.2.3.4",null);
        var reloaded=new WebhookRepository(new WebhookMapper(source,new ObjectMapper(),false));
        assertEquals(store.get(new IWebhookRepository.Key("TEST","856","entry-1")),reloaded.get(new IWebhookRepository.Key("TEST","856","entry-1")));
    }
    @Test void authSwitchAndIpRestrictionApplyToCanonicalAndLegacyUrls() {
        assertThrows(IllegalArgumentException.class,()->service.save("TEST","856","entry-1",input(false,true,List.of("192.168.1.0/24"),TOKEN)));
        service.save("TEST","856","entry-1",input(true,true,List.of("192.168.1.0/24"),TOKEN));
        service.authenticate("TEST","856","entry-1","Bearer "+TOKEN,"192.168.1.20",null);
        assertEquals(403,assertThrows(ResponseStatusException.class,()->service.authenticateAlias("TEST","856","Bearer "+TOKEN,"203.0.113.1","192.168.1.20")).getStatusCode().value());
        assertEquals(401,assertThrows(ResponseStatusException.class,()->service.authenticate("TEST","856","entry-1",null,"192.168.1.20",null)).getStatusCode().value());
        service.save("TEST","856","entry-1",input(true,false,List.of(),""));
        assertTrue(service.view("TEST","856","entry-1").tokenConfigured());
        assertThrows(IllegalArgumentException.class,()->service.save("TEST","856","entry-1",input(false,true,List.of(),"")));
        assertThrows(IllegalArgumentException.class,()->service.save("TEST","856","entry-1",input(true,false,List.of(),"short")));
    }
    @Test void storedAnonymousConfigurationStillRequiresToken() {
        service.save("TEST","856","entry-1",input(true,false,List.of(),TOKEN));
        new JdbcTemplate(source).update("UPDATE edi_workflow_webhook SET authentication_required=FALSE WHERE partner_code='TEST'");
        assertEquals(401,assertThrows(ResponseStatusException.class,()->service.authenticate("TEST","856","entry-1",null,"1.2.3.4",null)).getStatusCode().value());
        service.authenticate("TEST","856","entry-1","Bearer "+TOKEN,"1.2.3.4",null);
    }
    @Test void breakGlassAnonymousStillAppliesIpRestriction() {
        service=new WebhookNodeService(store,flows,confirmation,shipment,"",true);
        service.save("TEST","856","entry-1",input(false,true,List.of("192.168.1.0/24"),""));
        service.authenticate("TEST","856","entry-1",null,"192.168.1.20",null);
        assertEquals(403,assertThrows(ResponseStatusException.class,()->service.authenticateAlias("TEST","856",null,"203.0.113.1","192.168.1.20")).getStatusCode().value());
    }
    @Test void trustedProxyUsesVerifiedSocketPeerAndWorkflowDisableStillBlocksAnonymous() {
        service=new WebhookNodeService(store,flows,confirmation,shipment,"127.0.0.1",true);
        service.save("TEST","856","entry-1",input(false,true,List.of("192.168.1.20"),""));
        service.authenticate("TEST","856","entry-1",null,"127.0.0.1","192.168.1.20");
        when(shipment.workflow("TEST")).thenReturn(new IOrder856Repository.Workflow(false,2));
        assertThrows(ResponseStatusException.class,()->service.authenticate("TEST","856","entry-1",null,"127.0.0.1","192.168.1.20"));
    }
    @Test void newlyPublishedEntryCannotInheritOldNodesIpPolicyOrToken() {
        service.save("TEST","856","entry-1",input(true,true,List.of("1.2.3.4"),TOKEN));
        publish("entry-2");
        assertFalse(service.view("TEST","856","entry-2").enabled());
        assertFalse(service.view("TEST","856","entry-2").tokenConfigured());
        assertThrows(ResponseStatusException.class,()->service.authenticate("TEST","856","entry-2","Bearer "+TOKEN,"1.2.3.4",null));
        assertEquals(404,assertThrows(ResponseStatusException.class,()->service.view("TEST","856","entry-1")).getStatusCode().value());
        assertThrows(IllegalArgumentException.class,()->service.save("TEST","856","entry-2",input(true,false,List.of(),"")));
    }
    @Test void preservesLegacyTokenBySnapshottingHashWhenFirstConfigured() throws Exception {
        String hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(TOKEN.getBytes(StandardCharsets.UTF_8)));
        when(shipment.configuration("TEST")).thenReturn(new Order856Service.ConfigurationView(true,false,true,"/legacy"));
        when(shipment.webhookTokenHash("TEST")).thenReturn(hash);
        assertTrue(service.view("TEST","856","entry-1").tokenConfigured());
        service.save("TEST","856","entry-1",input(true,false,List.of(),""));
        when(shipment.webhookTokenHash("TEST")).thenReturn("CHANGED");
        service.authenticate("TEST","856","entry-1","Bearer "+TOKEN,"1.2.3.4",null);
    }
    @Test void legacyManagementRotationUpdatesActiveNodeWithoutWeakeningIpRestrictions() {
        service.save("TEST","856","entry-1",input(true,true,List.of("1.2.3.4"),TOKEN));
        String next="fedcba9876543210fedcba9876543210";
        service.configureLegacy("TEST","856",true,false,next);
        assertTrue(service.view("TEST","856","entry-1").ipRestricted());
        assertThrows(ResponseStatusException.class,()->service.authenticateAlias("TEST","856","Bearer "+TOKEN,"1.2.3.4",null));
        service.authenticateAlias("TEST","856","Bearer "+next,"1.2.3.4",null);
        assertThrows(ResponseStatusException.class,()->service.authenticateAlias("TEST","856","Bearer "+next,"5.6.7.8",null));
    }

}
