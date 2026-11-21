package com.yt.ai.workflow;

import com.yt.ai.as2.As2TraceService;
import com.yt.ai.as2.Order850Runtime;
import com.yt.ai.domain.order.adapter.repository.IOrder850Repository;
import com.yt.ai.domain.order855.adapter.repository.IOrder855Repository;
import com.yt.ai.domain.order856.adapter.repository.IOrder856Repository;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.domain.workflow.adapter.repository.IWorkflowPortLogRepository;
import com.yt.ai.domain.workflow.adapter.repository.IWorkflowRepository;
import com.yt.ai.domain.workflow.model.WorkflowGraph;
import com.yt.ai.infrastructure.adapter.repository.WorkflowPortLogRepository;
import com.yt.ai.infrastructure.dao.WorkflowPortLogMapper;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WorkflowPortArchiveTest {
    WorkflowPortArchive archive; IWorkflowPortLogRepository logs; IWorkflowRepository flows;
    @BeforeEach void setup() {
        var source=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        logs=new WorkflowPortLogRepository(new WorkflowPortLogMapper(source,true));
        flows=mock(IWorkflowRepository.class);
        var graph=new WorkflowGraph("Order","856",List.of(new WorkflowGraph.Node("map-node","MAP","Map",0,0)),List.of());
        when(flows.get("P","856")).thenReturn(new IWorkflowRepository.Design("856",3,graph,graph));
        archive=new WorkflowPortArchive(logs,flows);
    }
    @Test void exactSnapshotSurvivesConfigChangesAndStaysScopedToPartnerWorkflowAndNode() {
        var context=archive.context("P","856","run","PO_%");
        archive.capture(context,"MAP","OUTPUT","model","XML","SUCCESS","<old/>","v1");
        archive.capture(context,"MAP","OUTPUT","model","XML","SUCCESS","<changed/>","v2");
        var page=logs.page("P","856","map-node","MAP","OUTPUT","_%",1,20);
        assertEquals(1,page.total());
        var entry=page.items().get(0);assertEquals(3,entry.revision());
        var raw=logs.get("P","856","map-node","MAP",entry.id());
        assertEquals("<old/>",raw.body());
        assertArrayEquals("<old/>".getBytes(StandardCharsets.UTF_8),Base64.getDecoder().decode(raw.base64()));
        assertNull(logs.get("OTHER","856","map-node","MAP",entry.id()));
        assertNull(logs.get("P","855","map-node","MAP",entry.id()));
        assertNull(logs.get("P","856","other-node","MAP",entry.id()));
        assertEquals(0,logs.page("P","856","other-node","MAP","OUTPUT","",1,20).total());
        assertEquals(0,logs.page("P","856","map-node","MAP","INPUT","",1,20).total());
    }
    @Test void paginatesBodiesSeparatelyAndNeverInventsMissingOutput() {
        for(int i=0;i<5;i++)archive.capture(archive.context("P","856","run"+i,"PO"+i),"MAP","OUTPUT","result","XML","SUCCESS","<saved/>","");
        var page=logs.page("P","856","map-node","MAP","OUTPUT","",2,2);
        assertEquals(5,page.total());assertEquals(2,page.items().size());
        archive.historical("P","856","MAP","OUTPUT","missing","PO","missing","XML","NOT_ARCHIVED",0,null,"not saved");
        var missing=logs.page("P","856","map-node","MAP","OUTPUT","missing",1,20).items().get(0);
        assertFalse(missing.rawAvailable());assertEquals(0,missing.timestamp());
        assertNull(logs.get("P","856","map-node","MAP",missing.id()).body());
    }
    @Test void searchesLiteralContentsAndLinkedOrderReferencesWithoutCrossScopeLeaks() {
        archive.capture(archive.context("P","856","job","PO_%"),"MAP","OUTPUT","model","XML","SUCCESS","<Tracking>923599040</Tracking>","");
        archive.historical("P","856","AS2","INPUT","ack","ACK-MSG","mdn","MDN","MDN_VERIFIED",1,"Original-Message-ID: msg","");
        archive.linkExecutions("P","856","ack","job");
        archive.linkExecutions("P","856","ack","job"); // Idempotent association.
        assertEquals(1,logs.page("P","856","map-node","MAP","OUTPUT","923599040",1,20).total());
        assertEquals(0,logs.page("P","856","map-node","MAP","OUTPUT","923%040",1,20).total());
        assertEquals(1,logs.page("P","856","AS2","AS2","INPUT","PO_%",1,20).total());
        assertEquals(1,logs.page("P","856","AS2","AS2","INPUT","Original-Message-ID",1,20).total());
        assertEquals(0,logs.page("P","856","AS2","AS2","OUTPUT","PO_%",1,20).total());
        archive.capture(archive.context("OTHER","856","job","SECRET"),"MAP","OUTPUT","model","XML","SUCCESS","<secret/>","");
        archive.capture(archive.context("P","855","job","OTHER_FLOW"),"MAP","OUTPUT","model","XML","SUCCESS","<secret/>","");
        assertEquals(0,logs.page("P","856","AS2","AS2","INPUT","SECRET",1,20).total());
        assertEquals(0,logs.page("P","856","AS2","AS2","INPUT","OTHER_FLOW",1,20).total());
        // Input and output of a common execution can share its order references.
        archive.capture(archive.context("P","856","job",""),"MAP","INPUT","input","JSON","SUCCESS","{}","");
        assertEquals(1,logs.page("P","856","map-node","MAP","INPUT","PO_%",1,20).total());
    }
    @Test void liveSnapshotsReplaceDerivedHistoricalRowsWithoutRebuildingRawBytes() {
        archive.historical("P","856","MAP","OUTPUT","run","PO","result","XML","SUCCESS",0,"<archive/>","old");
        archive.capture(archive.context("P","856","run","PO"),"MAP","OUTPUT","model","XML","SUCCESS","<live/>","actual");
        var page=logs.page("P","856","map-node","MAP","OUTPUT","",1,20);
        assertEquals(1,page.total());assertEquals("LIVE",page.items().get(0).origin());
        byte[] bytes=new byte[]{0,10,(byte)0xe9,(byte)0xff};
        archive.historicalBytes("P","856","AS2","INPUT","event","id","mdn","MDN","MDN_VERIFIED",1,bytes,"wire");
        var entry=logs.page("P","856","AS2","AS2","INPUT","",1,20).items().get(0);
        assertArrayEquals(bytes,Base64.getDecoder().decode(logs.get("P","856","AS2","AS2",entry.id()).base64()));
    }
    @Test void importsOriginalXmlFromSourceDetailRatherThanTheBodyFreePage() throws Exception {
        var orders=mock(IOrder850Repository.class);
        var confirmations=mock(IOrder855Repository.class);
        var shipments=mock(IOrder856Repository.class);
        var runtime=mock(Order850Runtime.class);
        var traces=mock(As2TraceService.class);
        var summary=new Order850Runtime.Source("source","P","msg","PARSED","",null,"2026-10-05T00:00:00Z");
        var full=new Order850Runtime.Source("source","P","msg","PARSED","","<actual-execution-xml/>",summary.timestamp());
        when(orders.sources("P",1,100)).thenReturn(new IOrder850Repository.Page<>(List.of(summary),1,1,100,Map.of()));
        when(orders.source("source")).thenReturn(full);when(orders.related("source")).thenReturn(List.of());
        when(traces.trace("P","source")).thenReturn(new As2TraceService.Trace(List.of(),null));
        var history=new WorkflowPortHistory(archive,orders,confirmations,shipments,runtime,traces);
        try {
            history.request("P","850");
            Awaitility.await().atMost(Duration.ofSeconds(3)).until(()->!history.request("P","850").importing());
            var row=logs.page("P","850","X12","X12","OUTPUT","",1,20).items().get(0);
            assertTrue(row.rawAvailable());assertEquals("<actual-execution-xml/>",logs.get("P","850","X12","X12",row.id()).body());
            verify(orders,times(1)).sources("P",1,100);
        } finally { history.shutdown(); }
    }
    @Test void canRecoverPreviouslyMissingArchiveOnlyFromSavedOriginalWithoutOverwritingIt() {
        archive.historical("P","856","X12","OUTPUT","old","PO","xml","XML","SUCCESS",1,null,"unavailable");
        archive.historical("P","856","X12","OUTPUT","old","PO","xml","XML","SUCCESS",1,"<original/>","saved original");
        archive.historical("P","856","X12","OUTPUT","old","PO","xml","XML","SUCCESS",1,"<new-config/>","different");
        var row=logs.page("P","856","X12","X12","OUTPUT","",1,20).items().get(0);
        assertTrue(row.rawAvailable());assertEquals("<original/>",logs.get("P","856","X12","X12",row.id()).body());
    }
    @Test void controllerRejectsForeignNodesRawAndInvalidPaging() {
        var partners=mock(PartnerConfigurationService.class);var history=mock(WorkflowPortHistory.class);
        when(history.request(anyString(),anyString())).thenReturn(new WorkflowPortHistory.State(false,""));
        var controller=new WorkflowPortLogController(logs,flows,partners,history);
        assertThrows(NoSuchElementException.class,()->controller.page("P","856","wrong","INPUT","",1,20));
        assertThrows(IllegalArgumentException.class,()->controller.page("P","856","map-node","SIDE","",1,20));
        assertThrows(IllegalArgumentException.class,()->controller.page("P","856","map-node","INPUT","",0,20));
        assertThrows(NoSuchElementException.class,()->controller.raw("P","856","map-node","0".repeat(64)));
        assertThrows(IllegalArgumentException.class,()->controller.raw("P","856","map-node","../other"));
    }
}
