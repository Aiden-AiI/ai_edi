package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.domain.translation.adapter.repository.IControlNumberRepository;
import com.yt.ai.domain.translation.model.valobj.PartnerGuideSpec;
import com.yt.ai.domain.translation.model.valobj.PartnerGuideSpec.ElementRule;
import com.yt.ai.domain.translation.model.valobj.PartnerGuideSpec.ViolationAction;
import com.yt.ai.domain.translation.model.valobj.X12Segment;
import com.yt.ai.domain.translation.service.ITranslationService;
import com.yt.ai.domain.x12.service.FunctionalAckPolicy;
import com.yt.ai.infrastructure.translation.StaediTranslationService;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import com.yt.ai.infrastructure.transport.as2.StreamingAs2Channel;
import com.yt.ai.types.enums.EdiEnum;
import java.io.BufferedWriter;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * PR #3 OPT-005 专项回归测试：
 * 1) >8MiB 与 >64MiB 大文件流式入站不再静默丢 997，X12Runtime 流式读 inbox-large/*.x12 生成合法 997；
 * 2) 多 ST 事务集按单 ST 隔离错误，997 输出合标 AK5*A / AK5*R / AK9*P、纯数字 AK304/AK403、零中文 AK404；
 * 3) OrderInboxProcessor 对 >8MiB 非 850 文件 O(1) 流式跳过（不触发 readAllBytes OOM），对 >8MiB 850 按 ST 流式切分并守卫单笔 8MiB 上限。
 */
class Pr3StreamingAckAndInboxTest {

    @TempDir Path dir;
    private ObjectMapper json;
    private DriverManagerDataSource ds;
    private JdbcTemplate jdbc;
    private Order850Database orderDb;
    private As2FileStore store;
    private ITranslationService translation;
    private PartnerEntity partner;
    private PartnerConfigurationService partners;
    private As2Runtime as2Mock;
    private X12Runtime x12Runtime;
    private Order850Workers orderWorkers;
    private Order850Runtime orderRuntime;

    @BeforeEach
    void setup() throws Exception {
        json = new ObjectMapper();
        ds = new DriverManagerDataSource(
                "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa",
                "");
        jdbc = new JdbcTemplate(ds);
        orderDb = PersistenceTestSupport.orderDatabase(ds, json);
        store = new As2FileStore(dir, json);
        var numbers = mock(IControlNumberRepository.class);
        var seq = new AtomicLong();
        when(numbers.next(anyString(), any(), any())).thenAnswer(i -> seq.incrementAndGet());
        translation = new StaediTranslationService(numbers);

        partner = PartnerEntity.builder()
                .partnerCode("TEST")
                .status(EdiEnum.PartnerStatus.ENABLED)
                .mode(EdiEnum.PartnerMode.LIVE)
                .isaQualifier("ZZ")
                .isaId("PEER")
                .selfIsaQualifier("ZZ")
                .selfIsaId("SELF")
                .gsId("PEER")
                .selfGsId("SELF")
                .x12Version("00401")
                .gsVersion("004010")
                .usageIndicator("P")
                .elementSeparator('*')
                .segmentTerminator('~')
                .componentSeparator('>')
                .build();
        partners = mock(PartnerConfigurationService.class);
        when(partners.get("TEST")).thenReturn(partner);
        when(partners.list()).thenReturn(List.of(partner));

        as2Mock = mock(As2Runtime.class);
        var protocol = PersistenceTestSupport.x12Protocol(partners, ds, translation, orderDb);
        x12Runtime = PersistenceTestSupport.x12Runtime(
                partners, ds, json, as2Mock, translation, orderDb, protocol, dir.toString());

        orderWorkers = new Order850Workers(2, 2, 16, 120_000);
        orderRuntime = new Order850Runtime(
                partners,
                json,
                dir.toString(),
                "test-long-keystore-password",
                (c, body, key) -> new Order850Runtime.Delivery(true, "ok"),
                orderDb,
                orderWorkers,
                PersistenceTestSupport.mappings(ds, json));
        orderRuntime.attachTranslation(translation);
        orderRuntime.migrate();
    }

    @AfterEach
    void tearDown() {
        if (x12Runtime != null) x12Runtime.close();
        if (orderWorkers != null) orderWorkers.close();
    }

    @Test
    void largeFilesOver8MiBAndOver64MiBStreamAckWithoutDroppingOrOom() throws Exception {
        x12Runtime.configure("TEST", new X12Runtime.Configuration(true, false, 30));

        // 1. 生成 ~9 MiB 合法 846 写入 inbox-large/{source}.x12，inbox/{source}.json 仅存 new byte[0]
        String source9m = "large9m-" + UUID.randomUUID();
        Path largeDir = dir.resolve("inbox-large");
        Files.createDirectories(largeDir);
        Path blob9m = largeDir.resolve(source9m + ".x12");
        writeLarge846(blob9m, 9L * 1024 * 1024);
        assertTrue(Files.size(blob9m) > 8L * 1024 * 1024);

        byte[] headSample;
        try (InputStream in = Files.newInputStream(blob9m)) {
            headSample = in.readNBytes(65536);
        }
        store.write("inbox/" + source9m + ".json",
                new As2Runtime.StoredPayload("<msg-9m>", "h9m", new byte[0], true, true));
        x12Runtime.inbound("TEST", source9m, headSample);

        AtomicReference<byte[]> capturedAck = new AtomicReference<>();
        when(as2Mock.sendFunctionalAck(eq("TEST"), any(), eq(source9m))).thenAnswer(inv -> {
            byte[] ackBytes = inv.getArgument(1);
            capturedAck.set(ackBytes);
            return new As2Runtime.Event("ack-9m", "TEST", "OUT", "<ack-9m>", "MDN_VERIFIED", "", "", "", ackBytes.length);
        });

        jdbc.update("UPDATE edi_x12_ack_task SET status='PROCESSING',lease_until=? WHERE id=?",
                System.currentTimeMillis() + 600_000, source9m);
        x12Runtime.process(source9m, "TEST", source9m, true);

        var rec9m = x12Runtime.records("TEST").stream()
                .filter(r -> source9m.equals(r.sourceId()))
                .findFirst()
                .orElseThrow();
        assertEquals("ACK_SENT", rec9m.status(), "9MiB large inbound must produce ACK_SENT, detail=" + rec9m.detail());
        assertNotNull(capturedAck.get());
        var parsedAck = translation.parse(new ByteArrayInputStream(capturedAck.get()));
        assertFalse(parsedAck.hasErrors(), () -> parsedAck.errors().toString());
        var ackTx = parsedAck.interchange().groups().get(0).transactions().get(0);
        assertEquals("A", ackTx.firstSegment("AK9").getElement(1));
        assertEquals("1", ackTx.firstSegment("AK9").getElement(4));

        // 2. 验证 As2Runtime.saveReceivedStream 对 >64MiB 载荷不再静默跳过 x12.inbound，且仅传 <=64KiB 头部样本
        Path blob65m = dir.resolve("wire-65m.x12");
        writeLarge846(blob65m, 65L * 1024 * 1024);
        long size65m = Files.size(blob65m);
        assertTrue(size65m > 64L * 1024 * 1024);

        var x12Spy = mock(X12ProtocolStore.class);
        var as2Real = new As2Runtime(
                partners,
                json,
                dir.toString(),
                "test-long-keystore-password");
        ReflectionTestUtils.setField(as2Real, "x12", x12Spy);
        var streamReceived = new StreamingAs2Channel.StreamReceived(
                "<msg-65m-" + UUID.randomUUID() + ">", blob65m, size65m, true, true, false);
        ReflectionTestUtils.invokeMethod(as2Real, "saveReceivedStream", "TEST", streamReceived);
        // 模拟写入 inbox 后崩溃并由伙伴同 Message-ID 重试：x12.inbound 仍须幂等触发补登 997（PR3-CR-04）
        ReflectionTestUtils.invokeMethod(as2Real, "saveReceivedStream", "TEST", streamReceived);

        verify(x12Spy, times(2)).inbound(eq("TEST"), anyString(), argThat(sample ->
                sample != null && sample.length > 0 && sample.length <= 65536));
        // 验证 As2FileStore 路径穿越防护（PR3-SEC-05）
        assertThrows(IllegalArgumentException.class, () -> store.resolveLargeInbound("../escape"));
    }

    @Test
    void rejectsDelimiterInjectionInControlNumbersAndAcceptsLeadingZeroCounts() {
        // 1. 自定义入站分隔符中夹带 '*' / '~' 的 GS06/ST02 必须被 inspectInbound 拒绝（PR3-SEC-01）
        String injected = ""
                + "ISA|00|          |00|          |ZZ|PEER           |ZZ|SELF           |261212|1200|U|00401|000000501|0|P|>!"
                + "GS|PO|PEER|SELF|20261212|1200|1*AK5~|X|004010!"
                + "ST|850|0001!"
                + "BEG|00|DS|PO-INJ||20261212!"
                + "SE|3|0001!"
                + "GE|1|1*AK5~!"
                + "IEA|1|000000501!";
        assertThrows(IllegalArgumentException.class, () ->
                translation.inspectInbound(
                        new ByteArrayInputStream(injected.getBytes(StandardCharsets.US_ASCII)),
                        partner,
                        dt -> Optional.empty()));

        // 2. 合法前导零计数（SE*0004*0001 / GE*01*1001 / IEA*01*000000502）应被接受（PR3-CR-05）
        String leadingZero = ""
                + "ISA*00*          *00*          *ZZ*PEER           *ZZ*SELF           *261212*1200*U*00401*000000502*0*P*>~"
                + "GS*PO*PEER*SELF*20261212*1200*1001*X*004010~"
                + "ST*850*0001~"
                + "BEG*00*DS*PO-LZ**20261212~"
                + "CTT*0~"
                + "SE*0004*0001~"
                + "GE*01*1001~"
                + "IEA*01*000000502~";
        var inspected = translation.inspectInbound(
                new ByteArrayInputStream(leadingZero.getBytes(StandardCharsets.US_ASCII)),
                partner,
                dt -> Optional.empty());
        assertTrue(inspected.syntaxErrors().isEmpty());
        assertEquals(1, inspected.envelopeInterchange().groups().size());
    }

    @Test
    void multiSt997IsolatesErrorsUsesStandardNumericCodesAndEmitsPartialAcceptance() throws Exception {
        x12Runtime.configure("TEST", new X12Runtime.Configuration(true, false, 30));

        // 配置伙伴 850 入站实施指南（REJECT）：要求 N1 段存在且 BEG01 仅允许 "00"
        PartnerGuideSpec guide = new PartnerGuideSpec(
                PartnerGuideSpec.DEFAULT_ORG_ID,
                "TEST",
                "850",
                "INBOUND",
                1,
                false,
                ViolationAction.REJECT,
                List.of("BEG", "N1"),
                List.of(new ElementRule("BEG", 1, true, List.of("00"), 2, 2, "BEG01 必须为 00")),
                "tester",
                System.currentTimeMillis());
        PartnerGuideService guideService = mock(PartnerGuideService.class);
        when(guideService.findActiveGuide("TEST", "850", "INBOUND")).thenReturn(Optional.of(guide));
        x12Runtime.attachPartnerGuides(guideService);

        // 构造同组两笔 ST：ST#1(0001) 合规，ST#2(0002) 缺必填段 N1 且 BEG01="99"
        String multiSt = ""
                + "ISA*00*          *00*          *ZZ*PEER           *ZZ*SELF           *261212*1200*U*00401*000000101*0*P*>~"
                + "GS*PO*PEER*SELF*20261212*1200*1001*X*004010~"
                + "ST*850*0001~"
                + "BEG*00*DS*PO-VALID-1**20261212~"
                + "N1*ST*Ship Name~"
                + "PO1*1*2*EA*10.00**VP*SKU-1~"
                + "CTT*1~"
                + "SE*6*0001~"
                + "ST*850*0002~"
                + "BEG*99*DS*PO-BAD-2**20261212~"
                + "PO1*1*2*EA*10.00**VP*SKU-2~"
                + "CTT*1~"
                + "SE*5*0002~"
                + "GE*2*1001~"
                + "IEA*1*000000101~";

        byte[] raw = multiSt.getBytes(StandardCharsets.US_ASCII);
        String source = "multi-st-" + UUID.randomUUID();
        store.write("inbox/" + source + ".json",
                new As2Runtime.StoredPayload("<msg-multi>", "h-multi", raw, true, true));
        x12Runtime.inbound("TEST", source, raw);

        AtomicReference<byte[]> ackHolder = new AtomicReference<>();
        when(as2Mock.sendFunctionalAck(eq("TEST"), any(), eq(source))).thenAnswer(inv -> {
            byte[] ackBytes = inv.getArgument(1);
            ackHolder.set(ackBytes);
            return new As2Runtime.Event("ack-multi", "TEST", "OUT", "<ack-multi>", "MDN_VERIFIED", "", "", "", ackBytes.length);
        });

        jdbc.update("UPDATE edi_x12_ack_task SET status='PROCESSING',lease_until=? WHERE id=?",
                System.currentTimeMillis() + 600_000, source);
        x12Runtime.process(source, "TEST", source, true);

        byte[] ackBytes = ackHolder.get();
        assertNotNull(ackBytes, "Must send 997 ACK");
        String ackWire = new String(ackBytes, StandardCharsets.UTF_8);
        // 严禁任何非 ASCII 中文字符或内部错误码进入 997 报文
        assertFalse(ackWire.contains("X12_GUIDE_"), "997 must not leak internal code: " + ackWire);
        for (int i = 0; i < ackWire.length(); i++) {
            char c = ackWire.charAt(i);
            assertTrue(c >= 32 && c <= 126 || c == '\r' || c == '\n',
                    "997 must contain only printable ASCII, found char code=" + (int) c + " in " + ackWire);
        }

        // StAEDI 语法校验 + FunctionalAckPolicy.read 闭环校验
        assertTrue(translation.validate(new ByteArrayInputStream(ackBytes)).isEmpty());
        var parsedAck = translation.parse(new ByteArrayInputStream(ackBytes));
        assertFalse(parsedAck.hasErrors());
        var tx997 = parsedAck.interchange().groups().get(0).transactions().get(0);

        var ak5s = tx997.findSegments("AK5");
        assertEquals(2, ak5s.size());
        assertEquals("A", ak5s.get(0).getElement(1), "ST#1 must be accepted (AK5*A)");
        assertEquals("R", ak5s.get(1).getElement(1), "ST#2 must be rejected (AK5*R)");

        var ak9 = tx997.firstSegment("AK9");
        assertEquals("P", ak9.getElement(1), "Multi-ST group with 1 accepted / 1 rejected must emit AK9*P");
        assertEquals("2", ak9.getElement(2));
        assertEquals("2", ak9.getElement(3));
        assertEquals("1", ak9.getElement(4));

        // 核验所有 AK304 为纯数字 1-8，所有 AK401 为正整数、AK403 为纯数字 1-10、AK404 仅含合规 ASCII 值
        List<X12Segment> ak3s = tx997.findSegments("AK3");
        assertFalse(ak3s.isEmpty());
        for (var ak3 : ak3s) {
            assertTrue(ak3.getElement(4).matches("[1-8]"), "AK304 must be numeric 1-8, got=" + ak3.getElement(4));
        }
        List<X12Segment> ak4s = tx997.findSegments("AK4");
        assertFalse(ak4s.isEmpty());
        for (var ak4 : ak4s) {
            assertTrue(ak4.getElement(1).matches("[0-9]{1,2}"), "AK401 must be numeric pos, got=" + ak4.getElement(1));
            assertTrue(ak4.getElement(3).matches("([1-9]|10)"), "AK403 must be numeric 1-10, got=" + ak4.getElement(3));
            assertEquals("99", ak4.getElement(4), "AK404 should contain only bad element ASCII value");
        }

        var policyResult = FunctionalAckPolicy.read(
                tx997,
                List.of(
                        new FunctionalAckPolicy.Transaction("850", "0001"),
                        new FunctionalAckPolicy.Transaction("850", "0002")));
        assertEquals("ACK_PARTIAL", policyResult.status());
    }

    @Test
    void orderInboxSkipsLargeNon850InConstantMemoryAndSplitsLargeMultiSt850() throws Exception {
        orderRuntime.configure(
                "TEST",
                new Order850Runtime.Configuration(
                        true,
                        Order850Runtime.TEST_ENDPOINT,
                        "DIST",
                        "SUP",
                        "US",
                        "STANDARD",
                        "",
                        false,
                        "dummy-token"));
        Path largeDir = dir.resolve("inbox-large");
        Files.createDirectories(largeDir);

        // 1. >8MiB 非 850 (846) 文件：流式探测 ST01=846，直接 SKIPPED，不创建订单且不读入整块堆内存
        String non850Id = "large-846-" + UUID.randomUUID();
        writeLarge846(largeDir.resolve(non850Id + ".x12"), 9L * 1024 * 1024);
        store.write("inbox/" + non850Id + ".json",
                new As2Runtime.StoredPayload("<msg-846-large>", "h-846", new byte[0], true, true));
        orderDb.enqueue(non850Id, "TEST", "<msg-846-large>");
        orderRuntime.poll();
        orderRuntime.awaitIdle();

        var non850Source = orderDb.source(non850Id);
        assertNotNull(non850Source);
        assertEquals("SKIPPED", non850Source.status());
        assertTrue(orderRuntime.jobs("TEST").isEmpty());

        // 2. >8MiB 多 ST 850 文件：按 ST*850..SE 流式切分并生成全部订单
        String large850Id = "large-850-" + UUID.randomUUID();
        int txCount = writeLargeMultiSt850(largeDir.resolve(large850Id + ".x12"), 8_600_000L);
        assertTrue(Files.size(largeDir.resolve(large850Id + ".x12")) > 8L * 1024 * 1024);
        store.write("inbox/" + large850Id + ".json",
                new As2Runtime.StoredPayload("<msg-850-large>", "h-850", new byte[0], true, true));
        orderDb.enqueue(large850Id, "TEST", "<msg-850-large>");
        orderRuntime.poll();
        orderRuntime.awaitIdle();

        var large850Source = orderDb.source(large850Id);
        assertNotNull(large850Source);
        assertEquals("PARSED", large850Source.status(), "Large multi-ST 850 must stream-split to PARSED: " + large850Source.detail());
        assertEquals(txCount, orderRuntime.jobs("TEST").size());

        // 3. 单笔 ST 超过 8MiB 安全上限 -> 立即拒绝为 INVALID（防单笔畸形 850 OOM）
        String oversizeSingleStId = "oversize-single-850-" + UUID.randomUUID();
        writeOversizeSingleSt850(largeDir.resolve(oversizeSingleStId + ".x12"), 8_600_000L);
        store.write("inbox/" + oversizeSingleStId + ".json",
                new As2Runtime.StoredPayload("<msg-850-single-big>", "h-850-big", new byte[0], true, true));
        orderDb.enqueue(oversizeSingleStId, "TEST", "<msg-850-single-big>");
        orderRuntime.poll();
        orderRuntime.awaitIdle();
        var oversizeSource = orderDb.source(oversizeSingleStId);
        assertNotNull(oversizeSource);
        assertEquals("INVALID", oversizeSource.status());
        assertTrue(oversizeSource.detail().contains("8MiB"));
    }

    private static void writeLarge846(Path target, long minBytes) throws Exception {
        long written = 0;
        long segCount = 2; // ST + SE
        try (BufferedWriter w = Files.newBufferedWriter(target, StandardCharsets.US_ASCII)) {
            String header = ""
                    + "ISA*00*          *00*          *ZZ*PEER           *ZZ*SELF           *261212*1200*U*00401*000000201*0*P*>~"
                    + "GS*IB*PEER*SELF*20261212*1200*2001*X*004010~"
                    + "ST*846*0001~"
                    + "BIA*00*MB*INV-LARGE*20261212~";
            w.write(header);
            written += header.length();
            segCount++; // BIA
            long item = 0;
            while (written < minBytes) {
                item++;
                String chunk = "LIN*" + item + "*VN*SKU-" + item + "*PD*DESC-0123456789ABCDEF~"
                        + "QTY*33*10*EA~";
                w.write(chunk);
                written += chunk.length();
                segCount += 2;
            }
            String trailer = "CTT*" + item + "~"
                    + "SE*" + (segCount + 1) + "*0001~"
                    + "GE*1*2001~"
                    + "IEA*1*000000201~";
            w.write(trailer);
        }
    }

    private static int writeLargeMultiSt850(Path target, long minBytes) throws Exception {
        long written = 0;
        int txCount = 0;
        try (BufferedWriter w = Files.newBufferedWriter(target, StandardCharsets.US_ASCII)) {
            String header = ""
                    + "ISA*00*          *00*          *ZZ*PEER           *ZZ*SELF           *261212*1200*U*00401*000000301*0*P*>~"
                    + "GS*PO*PEER*SELF*20261212*1200*3001*X*004010~";
            w.write(header);
            written += header.length();
            // 每笔 ST 约 900KB（4000 条 NTE 备注 + 1 条 PO1，单笔远小于 8MiB 上限），合计 > 8.6 MiB 且映射耗时 <1s
            String padLine = "NTE*GEN*" + "X".repeat(220) + "~";
            StringBuilder padBlock = new StringBuilder(padLine.length() * 4000);
            for (int l = 0; l < 4000; l++) {
                padBlock.append(padLine);
            }
            String padding = padBlock.toString();
            while (written < minBytes) {
                txCount++;
                String ctrl = String.format("%04d", txCount);
                String tx = "ST*850*" + ctrl + "~"
                        + "BEG*00*DS*PO-BIG-" + txCount + "**20261212~"
                        + "N1*ST*Buyer " + txCount + "~"
                        + "N3*100 Main St~"
                        + "N4*Austin*TX*78701*US~"
                        + padding
                        + "PO1*1*2*EA*12.50**VP*PART-" + txCount + "~"
                        + "CTT*1~"
                        + "SE*" + (4000 + 8) + "*" + ctrl + "~";
                w.write(tx);
                written += tx.length();
            }
            String trailer = "GE*" + txCount + "*3001~IEA*1*000000301~";
            w.write(trailer);
        }
        return txCount;
    }

    private static void writeOversizeSingleSt850(Path target, long minBytes) throws Exception {
        try (BufferedWriter w = Files.newBufferedWriter(target, StandardCharsets.US_ASCII)) {
            w.write("ISA*00*          *00*          *ZZ*PEER           *ZZ*SELF           *261212*1200*U*00401*000000302*0*P*>~");
            w.write("GS*PO*PEER*SELF*20261212*1200*3002*X*004010~");
            w.write("ST*850*0001~");
            w.write("BEG*00*DS*PO-TOO-BIG**20261212~");
            String padLine = "NTE*GEN*" + "Y".repeat(220) + "~";
            long written = 0;
            int segs = 2; // ST + BEG
            while (written < minBytes) {
                w.write(padLine);
                written += padLine.length();
                segs++;
            }
            w.write("PO1*1*1*EA*10.00**VP*BIG-SKU~");
            w.write("CTT*1~");
            w.write("SE*" + (segs + 3) + "*0001~");
            w.write("GE*1*3002~IEA*1*000000302~");
        }
    }
}
