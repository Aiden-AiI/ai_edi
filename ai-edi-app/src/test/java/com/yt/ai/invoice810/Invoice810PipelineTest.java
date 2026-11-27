package com.yt.ai.invoice810;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.as2.As2Runtime;
import com.yt.ai.as2.Order850Database;
import com.yt.ai.config.OrderWorkerSettings;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.governance.service.AdminPrincipalContext;
import com.yt.ai.domain.order.adapter.repository.IOrder850Repository;
import com.yt.ai.domain.order.model.Order850Models;
import com.yt.ai.domain.order856.adapter.repository.IOrder856Repository;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.domain.translation.adapter.repository.IControlNumberRepository;
import com.yt.ai.domain.workflow.model.WorkflowGraph;
import com.yt.ai.infrastructure.adapter.repository.Invoice810Repository;
import com.yt.ai.infrastructure.adapter.repository.WorkflowMappingRepository;
import com.yt.ai.infrastructure.adapter.repository.WorkflowRepository;
import com.yt.ai.infrastructure.dao.Invoice810Mapper;
import com.yt.ai.infrastructure.dao.WorkflowMapper;
import com.yt.ai.infrastructure.dao.WorkflowMappingMapper;
import com.yt.ai.infrastructure.translation.StaediTranslationService;
import com.yt.ai.types.enums.EdiEnum;
import com.yt.ai.types.enums.RbacRole;
import com.yt.ai.workflow.WorkflowAdapters;
import com.yt.ai.workflow.WorkflowDesignService;
import com.yt.ai.workflow.WorkflowMappingService;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class Invoice810PipelineTest {

    private static final String VALID_TOKEN = "inv810_secret_token_0123456789abcdef";

    private final ObjectMapper json = new ObjectMapper();
    private DriverManagerDataSource source;
    private Invoice810Repository repository;
    private WorkflowRepository designs;
    private WorkflowMappingRepository mappings;
    private PartnerConfigurationService partners;
    private StaediTranslationService translation;
    private As2Runtime as2;
    private Order850Database slots;
    private IOrder856Repository shipments;
    private WorkflowMappingService mappingService;
    private Invoice810Service service;
    private PartnerEntity acme;
    private PartnerEntity beta;

    @BeforeEach
    void setUp() {
        source = new DriverManagerDataSource(
                "jdbc:h2:mem:inv810_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa",
                "");
        repository = new Invoice810Repository(new Invoice810Mapper(source, true));
        designs = new WorkflowRepository(new WorkflowMapper(source, json, true));
        mappings = new WorkflowMappingRepository(new WorkflowMappingMapper(source, json, true));

        acme = partner("ACME", "ACMEISA", "ACMEGS");
        beta = partner("BETA", "BETAISA", "BETAGS");
        partners = mock(PartnerConfigurationService.class);
        when(partners.get("ACME")).thenReturn(acme);
        when(partners.get("BETA")).thenReturn(beta);

        AtomicLong seq = new AtomicLong(1);
        IControlNumberRepository controlNumbers = (partnerCode, direction, type) -> seq.getAndIncrement();
        translation = new StaediTranslationService(controlNumbers);

        as2 = mock(As2Runtime.class);
        slots = mock(Order850Database.class);
        shipments = mock(IOrder856Repository.class);
        when(slots.acquireSlots(anyString(), anyString(), anyInt(), anyInt(), anyLong())).thenReturn(true);

        mappingService = new WorkflowMappingService(mappings, null, partners, shipments);
        mappingService.attachDraftDesigns(designs);
        mappingService.attachInvoices(repository);

        service = new Invoice810Service(
                repository, partners, json, translation, as2, slots, new OrderWorkerSettings(), mappingService);
        service.attachShipments(shipments);
    }

    @AfterEach
    void cleanPrincipal() {
        AdminPrincipalContext.clear();
    }

    @Test
    void publishesWorkflowValidatesExactBigDecimalAmountsAndDispatchesAs2() throws Exception {
        var adapter = new WorkflowAdapters().invoice810WorkflowAdapter(service);
        var designService = new WorkflowDesignService(designs, partners, List.of(adapter));

        var graph = new WorkflowGraph(
                "810 发票流程",
                "810",
                List.of(
                        new WorkflowGraph.Node("n1", "WEBHOOK", "Webhook", 0, 0),
                        new WorkflowGraph.Node("n2", "MAP", "映射", 100, 0),
                        new WorkflowGraph.Node("n3", "X12", "X12封装", 200, 0),
                        new WorkflowGraph.Node("n4", "AS2", "AS2投递", 300, 0)),
                List.of(
                        new WorkflowGraph.Edge("n1", "n2"),
                        new WorkflowGraph.Edge("n2", "n3"),
                        new WorkflowGraph.Edge("n3", "n4")));
        designService.save("ACME", "810", 0, graph);
        assertTrue(designService.validate("810", graph).executable());
        designService.publish("ACME", "810", 1);
        assertNotNull(service.workflow("ACME"));

        service.configure("ACME", new Invoice810Service.ConfigurationInput(
                true, false, VALID_TOKEN, false, new BigDecimal("0.01")));

        String validBody = sampleInvoiceJson("INV-20261127-01", "PO-9001", "SP-9001", "2", "50.00", "8.00", "5.00", "113.00");
        var preview = service.preview("ACME", validBody);
        assertEquals("INV-20261127-01", preview.invoiceNo());
        assertEquals(new BigDecimal("100.00"), preview.linesSubtotal());
        assertEquals(new BigDecimal("5.00"), preview.sacNetAmount());
        assertEquals(new BigDecimal("8.00"), preview.taxAmount());
        assertEquals(new BigDecimal("113.00"), preview.totalAmount());
        assertTrue(preview.x12().contains("ST*810*"));
        assertTrue(preview.x12().contains("TDS*11300~"));
        assertTrue(translation.validate(new ByteArrayInputStream(preview.x12().getBytes(StandardCharsets.US_ASCII))).isEmpty());

        // Mismatched penny ($112.99 vs $113.00) must fail closed
        String badAmountBody = sampleInvoiceJson("INV-BAD-01", "PO-9001", "", "2", "50.00", "8.00", "5.00", "112.99");
        IllegalArgumentException amountErr = assertThrows(
                IllegalArgumentException.class, () -> service.preview("ACME", badAmountBody));
        assertTrue(amountErr.getMessage().contains("810发票金额平衡校验不通过"));

        // Webhook idempotent receive + conflict detection
        var webhookCtrl = new Invoice810WebhookController(service);
        MockHttpServletRequest req1 = new MockHttpServletRequest("POST", "/api/webhooks/partners/ACME/invoice810");
        req1.addHeader("Authorization", "Bearer " + VALID_TOKEN);
        req1.addHeader("Idempotency-Key", "IDEM-INV-9001");
        req1.setContentType("application/json");
        req1.setContent(validBody.getBytes(StandardCharsets.UTF_8));
        var resp1 = webhookCtrl.receive("ACME", req1);
        assertEquals(202, resp1.getStatusCode().value());
        String jobId = resp1.getBody().getData().id();
        assertEquals("READY", resp1.getBody().getData().status());

        // Retry with same idempotency key & body returns same job
        MockHttpServletRequest req2 = new MockHttpServletRequest("POST", "/api/webhooks/partners/ACME/invoice810");
        req2.addHeader("Authorization", "Bearer " + VALID_TOKEN);
        req2.addHeader("Idempotency-Key", "IDEM-INV-9001");
        req2.setContentType("application/json");
        req2.setContent(validBody.getBytes(StandardCharsets.UTF_8));
        assertEquals(jobId, webhookCtrl.receive("ACME", req2).getBody().getData().id());

        // Different body under same invoiceNo / idempotency key returns 409 Conflict
        String alteredBody = sampleInvoiceJson("INV-20261127-01", "PO-9001", "SP-9001", "3", "50.00", "0.00", "0.00", "150.00");
        MockHttpServletRequest reqConflict = new MockHttpServletRequest("POST", "/api/webhooks/partners/ACME/invoice810");
        reqConflict.addHeader("Authorization", "Bearer " + VALID_TOKEN);
        reqConflict.addHeader("Idempotency-Key", "IDEM-INV-9001");
        reqConflict.setContentType("application/json");
        reqConflict.setContent(alteredBody.getBytes(StandardCharsets.UTF_8));
        assertThrows(ResponseStatusException.class, () -> webhookCtrl.receive("ACME", reqConflict));

        // Manual confirm & dispatch to AS2
        var queued = service.queue("ACME", jobId, true, "财务复核无误");
        assertEquals("QUEUED", queued.status());
        when(as2.sendInvoice(eq("ACME"), any())).thenReturn(new As2Runtime.Event(
                "evt-810-1", "ACME", "OUT", "<810@yt.test>", "MDN_VERIFIED", "2026-11-27T00:00:00Z", "MDN OK", "hash", 256));
        service.dispatch(queued);
        assertEquals("SENT", service.get("ACME", jobId).status());
        assertEquals("evt-810-1", service.get("ACME", jobId).eventId());
        assertEquals(1, service.attempts("ACME", jobId).size());

        // Cross-partner RBAC scope filter on /api/admin/invoices
        service.attachWorkflow("BETA");
        service.configure("BETA", new Invoice810Service.ConfigurationInput(
                true, false, VALID_TOKEN, false, new BigDecimal("0.01")));
        service.receive("BETA", "IDEM-BETA-1", sampleInvoiceJson("INV-BETA-01", "PO-B1", "", "1", "20.00", "0.00", "0.00", "20.00"));

        var recordsCtrl = new InvoiceRecordsController(service);
        AdminPrincipalContext.set(new AdminPrincipal("default", "op1", "Operator", RbacRole.OPERATOR, Set.of("ACME"), "OA"));
        var scopedPage = recordsCtrl.page(null, 1, 20, null, null, null, null).getData();
        assertEquals(1, scopedPage.total());
        assertEquals("ACME", scopedPage.items().get(0).partnerCode());
    }

    @Test
    void enforcesThreeWayMatchAgainst850And856WhenEnabled() {
        service.attachWorkflow("ACME");
        service.configure("ACME", new Invoice810Service.ConfigurationInput(
                true, true, VALID_TOKEN, true, new BigDecimal("0.02")));

        // 1) Missing 850 order -> blocked
        when(slots.shipmentOrders(anyList())).thenReturn(List.of());
        String body = sampleInvoiceJson("INV-3WAY-01", "PO-500", "ASN-500", "2", "50.00", "0.00", "0.00", "100.00");
        IllegalArgumentException missingPo = assertThrows(
                IllegalArgumentException.class, () -> service.receive("ACME", "IDEM-3W-1", body));
        assertTrue(missingPo.getMessage().contains("未找到同伙伴、同环境的850采购订单"));

        // 2) 850 ordered 5 units @ $50.00, 856 only shipped 1 unit -> invoicing 2 units is blocked!
        String source850Xml = "<Interchange><BEG><BEG03>PO-500</BEG03></BEG>"
                + "<PO1Loop><PO1><PO101>1</PO101><PO102>5</PO102><PO103>EA</PO103><PO104>50.00</PO104>"
                + "<PO106>VP</PO106><PO107>APAPT014</PO107><PO108>BP</PO108><PO109>SD56821</PO109></PO1></PO1Loop></Interchange>";
        var orderJob = new Order850Models.Job(
                "ord-1", "src-1", "ACME", "PO-500", "T", "hash", json.createObjectNode(), "SYNCED", "OK", "2026-11-25T10:00:00Z");
        when(slots.shipmentOrders(anyList()))
                .thenReturn(List.of(new IOrder850Repository.ShipmentOrder(orderJob, source850Xml)));

        String asnX12Shipped1 = "ISA*00*          *00*          *ZZ*YTSELFISA      *ZZ*ACMEISA        *261126*1200*U*00401*000000001*0*T*>~"
                + "GS*SH*YTSELFGS*ACMEGS*20261126*1200*1*X*004010~"
                + "ST*856*0001~BSN*00*ASN-500*20261126*1200~HL*1**S~HL*2*1*O~PRF*PO-500~"
                + "HL*3*2*P~MAN*CP*TRK1~TD5*****UPS~DTM*011*20261126~HL*4*3*I~LIN*1*VP*APAPT014*BP*SD56821~SN1**1*EA~"
                + "SE*13*0001~GE*1*1~IEA*1*000000001~";
        when(shipments.forOrders(anyList())).thenReturn(List.of(
                new IOrder856Repository.ShipmentReceiptState("asn-job-1", "ACME", "PO-500", "T", "SENT", "OK", 1L, "ASN-500", asnX12Shipped1)));

        IllegalArgumentException overBilledShipped = assertThrows(
                IllegalArgumentException.class, () -> service.receive("ACME", "IDEM-3W-2", body));
        assertTrue(overBilledShipped.getMessage().contains("超过856累计实发数量"));

        // 3) Invoicing 1 unit @ $50.01 (within $0.02 tolerance) -> passes 3-way match and queues!
        String okBody = sampleInvoiceJson("INV-3WAY-OK", "PO-500", "ASN-500", "1", "50.01", "0.00", "0.00", "50.01");
        var saved = service.receive("ACME", "IDEM-3W-OK", okBody);
        assertEquals("QUEUED", saved.status());
        assertEquals(new BigDecimal("50.01"), saved.totalAmount());
    }

    private static PartnerEntity partner(String code, String isaId, String gsId) {
        return PartnerEntity.builder()
                .partnerCode(code)
                .partnerName(code + " Corp")
                .status(EdiEnum.PartnerStatus.ENABLED)
                .mode(EdiEnum.PartnerMode.LIVE)
                .as2Id(code + "_AS2")
                .selfAs2Id("YT_SELF")
                .as2Url("https://as2.example.test/receive")
                .mdnMode(EdiEnum.MdnMode.SYNC)
                .mdnSigned(true)
                .signAlgorithm("SHA-256")
                .encryptAlgorithm("AES256_CBC")
                .isaQualifier("ZZ")
                .isaId(isaId)
                .gsId(gsId)
                .selfIsaQualifier("ZZ")
                .selfIsaId("YTSELFISA")
                .selfGsId("YTSELFGS")
                .x12Version("00401")
                .gsVersion("004010")
                .usageIndicator("T")
                .elementSeparator('*')
                .segmentTerminator('~')
                .componentSeparator('>')
                .build();
    }

    private static String sampleInvoiceJson(
            String invoiceNo,
            String po,
            String asn,
            String qty,
            String unitPrice,
            String tax,
            String charge,
            String total) {
        return """
                {
                  "Invoice": {
                    "InvoiceNo": "%s",
                    "InvoiceDate": "20261127",
                    "OrderDate": "20261125",
                    "PurchaseOrder": "%s",
                    "AsnNumber": "%s",
                    "Currency": "USD",
                    "TermsNetDays": "30",
                    "Carrier": "UPS",
                    "TaxAmount": "%s",
                    "ChargeIndicator": "C",
                    "ChargeCode": "D240",
                    "ChargeAmount": "%s",
                    "TotalAmount": "%s",
                    "BillTo": { "Name": "ACME Distributor", "Code": "ACME01" },
                    "RemitTo": { "Name": "YT Auto Parts", "Code": "4659" },
                    "Items": [
                      {
                        "LineNo": "1",
                        "Quantity": "%s",
                        "Unit": "EA",
                        "UnitPrice": "%s",
                        "VendorPart": "APAPT014",
                        "BuyerSku": "SD56821",
                        "Description": "Ceramic Brake Pad"
                      }
                    ]
                  }
                }
                """.formatted(invoiceNo, po, asn, tax, charge, total, qty, unitPrice);
    }
}
