package com.yt.ai.as2;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.config.As2Settings;
import com.yt.ai.config.OrderWorkerSettings;
import com.yt.ai.domain.as2.adapter.repository.IAs2ExchangeRepository;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.domain.translation.model.valobj.*;
import com.yt.ai.domain.translation.service.*;
import com.yt.ai.domain.translation.service.ack.FunctionalAck997Builder;
import com.yt.ai.domain.x12.adapter.repository.IX12ProtocolRepository;
import com.yt.ai.domain.x12.service.FunctionalAckPolicy;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import com.yt.ai.types.enums.EdiEnum;
import com.yt.ai.types.observability.TechnicalFailure;
import jakarta.annotation.PreDestroy;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.DependsOn;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Partner X12 policy and bounded durable ACK processing, independent of MDN and OMS.
 */
@Slf4j
@Service
@DependsOn("configurationWriterLease")
public class X12Runtime {

    public record Configuration(Boolean autoReply997, Boolean require997, Integer ackTimeoutMinutes) {
    }

    public record Record(String id, String sourceId, String status, String detail, long updatedAt) {
    }

    private final PartnerConfigurationService partners;

    private final IX12ProtocolRepository repository;

    private final Order850Database database;

    private final X12ProtocolStore protocol;

    private final As2FileStore store;

    private final As2Runtime as2;

    private final ITranslationService translation;

    private int globalLimit = 8;

    private int partnerLimit = 2;

    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(2, 2, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(16), new ThreadPoolExecutor.AbortPolicy());

    private IAs2ExchangeRepository exchanges;
    @Autowired
    void attachExchanges(IAs2ExchangeRepository archive) { exchanges=archive; }

    private volatile PartnerGuideService partnerGuides;
    @Autowired(required = false)
    void attachPartnerGuides(PartnerGuideService partnerGuides) { this.partnerGuides = partnerGuides; }

    private volatile com.yt.ai.ops.ExceptionHubService exceptionHub;
    @Autowired(required = false)
    void attachExceptionHub(com.yt.ai.ops.ExceptionHubService hub) { this.exceptionHub = hub; }
    private void reportFailure(String partner, String docType, String stage, String refId, String statusOrCode, String detail) {
        var hub = this.exceptionHub;
        if (hub == null) return;
        try {
            hub.recordFailure(partner, docType, stage, refId, "", statusOrCode, detail);
        } catch (Exception ignored) {}
    }

    @Autowired
    public X12Runtime(PartnerConfigurationService partners, IX12ProtocolRepository repository, ObjectMapper json, As2Runtime as2, ITranslationService translation, Order850Database initialized, X12ProtocolStore protocol, As2Settings settings, OrderWorkerSettings workers) {
        this(partners, repository, json, as2, translation, initialized, protocol, settings.getDataDir());
        globalLimit = workers.getConcurrency().getGlobal();
        partnerLimit = workers.getConcurrency().getPerPartner();
    }

    public X12Runtime(PartnerConfigurationService partners, IX12ProtocolRepository repository, ObjectMapper json, As2Runtime as2, ITranslationService translation, Order850Database initialized, X12ProtocolStore protocol, String dir) {
        this.database = initialized;
        this.partners = partners;
        this.repository = repository;
        this.store = new As2FileStore(Path.of(dir), json);
        this.as2 = as2;
        this.translation = translation;
        this.protocol = protocol;
    }

    public Configuration configuration(String code) {
        return protocol.configuration(code);
    }

    public Configuration configure(String code, Configuration c) {
        return protocol.configure(code, c);
    }

    public List<Record> records(String code) {
        partners.get(code);
        return repository.records(code).stream().map(row->new Record(row.id(),row.sourceId(),FunctionalAckPolicy.receiptStatus(row.status(),row.detail()),row.detail(),row.updatedAt())).toList();
    }

    void inbound(String code, String source, byte[] payload) {
        protocol.inbound(code, source, payload);
    }

    void outgoing(String code, String event, byte[] payload) {
        protocol.outgoing(code, event, payload);
    }

    @Scheduled(fixedDelay = 1000)
    public void poll() {
        long now = System.currentTimeMillis();
        repository.expire(now);
        for (var row : repository.candidates(16)) {
            if (workers.getQueue().remainingCapacity() == 0) break;
            String id=row.id(), code=row.partner(), source=row.source();
            boolean auto=row.autoReply();
            try {
                workers.execute(() -> {
                    if (!repository.claim(id,System.currentTimeMillis()+600000,System.currentTimeMillis()))
                        return;
                    process(id, code, source, auto);
                });
            } catch (RejectedExecutionException ignored) {
                break;
            }
        }
    }

    private void finish(String id, String state, String detail) {
        repository.finish(id,state,detail,System.currentTimeMillis());
    }

    void process(String id, String code, String source, boolean auto) {
        boolean sending = false;
        try {
            var saved = store.read("inbox/" + source + ".json", As2Runtime.StoredPayload.class);
            if (saved == null)
                throw new IllegalStateException("Original X12 not stored");
            var p = partners.get(code);
            String text = new String(saved.payload(), StandardCharsets.UTF_8);
            // strict envelope, partner IDs and segment/control counts
            var envelope = new Order850Translator().parseEnvelope(text, p);
            var errors = translation.validate(new ByteArrayInputStream(saved.payload()));
            if (errors != null && !errors.isEmpty())
                throw new IllegalArgumentException("X12 validation failed; ACK not sent");
            var inbound = envelope.interchange();
            boolean replied = false, matched = false, guideRejected = false;
            String guideRejectedSummary = "";
            for (var g : inbound.groups()) {
                for (var t : g.transactions()) if ("997".equals(t.transactionSetCode())) {
                    var ak1=t.firstSegment("AK1");
                    if(ak1==null)throw new IllegalArgumentException("997缺少AK1");
                    String control=FunctionalAckPolicy.control(ak1.getElement(2));
                    var matches=repository.expected(code,ak1.getElement(1),inbound.usageIndicator(),control).stream()
                        .filter(e->FunctionalAckPolicy.control(e.groupControl()).equals(control)).toList();
                    // Validate each candidate first, before changing any durable confirmation state.
                    var results=new LinkedHashMap<IX12ProtocolRepository.Expected,FunctionalAckPolicy.Result>();
                    for(var expected:matches) {
                        if(exchanges!=null) exchanges.linkReceivedAck(expected.event(),source);
                        List<FunctionalAckPolicy.Transaction> transactions=null;
                        if(expected.transactionsJson()!=null) transactions=new ObjectMapper().readValue(expected.transactionsJson(),new TypeReference<List<FunctionalAckPolicy.Transaction>>(){});
                        if(transactions!=null) for(String flow:transactions.stream().map(FunctionalAckPolicy.Transaction::type).distinct().toList())
                            if(Set.of("850","855","856","846","810").contains(flow)) {
                                as2.linkPortCommunication(code,flow,source,expected.event());
                                as2.capturePortCommunication(code,flow,source);
                            }
                        results.put(expected,FunctionalAckPolicy.read(t,transactions));
                    }
                    if(matches.isEmpty()) FunctionalAckPolicy.read(t,null);
                    for(var entry:results.entrySet()) {
                        var expected=entry.getKey();var result=entry.getValue();
                        int updated = repository.acknowledge(expected.id(), result.status(),
                                result.detail() + "; source=" + source, System.currentTimeMillis());
                        if ("ACK_REJECTED".equals(result.status())) {
                            reportFailure(code, "997", "GUIDE_VALIDATE", expected.event(), "ACK997_REJECTED_AK5_R", result.detail());
                        }
                        if (updated == 0) {
                            // The matching snapshot may predate another receipt's commit. Re-read
                            // this exact expected row, retaining the first confirmation's evidence.
                            var committed = repository.forEvents(List.of(expected.event())).stream()
                                    .filter(row -> row.id().equals(expected.id())).findFirst()
                                    .orElseThrow(() -> new IllegalStateException("997确认记录已不存在，需人工核对"));
                            String state = FunctionalAckPolicy
                                    .receiptStatus(committed.status(), committed.detail());
                            if (!Set.of("ACK_RECEIVED", "ACK_ACCEPTED_WITH_ERRORS", "ACK_PARTIAL", "ACK_REJECTED").contains(state))
                                throw new IllegalStateException("997确认未持久化为可核验终态，需人工核对");
                            if (!state.equals(result.status()))
                                throw new IllegalArgumentException("997与已保存的确认结果冲突，需人工核对");
                        } else if (updated != 1) {
                            throw new IllegalStateException("997确认更新影响行数异常，需人工核对");
                        }
                    }
                    matched|=!matches.isEmpty();
                }
                if (g.transactions().stream().anyMatch(t -> "997".equals(t.transactionSetCode()))) {
                    if (g.transactions().stream().anyMatch(t -> !"997".equals(t.transactionSetCode())))
                        throw new IllegalArgumentException("Mixed ACK and business group not supported");
                    continue;
                }
                List<X12ValidationError> ackErrors = List.of();
                String groupDocType = g.transactions().isEmpty() ? "" : g.transactions().get(0).transactionSetCode();
                var guideService = this.partnerGuides;
                if (guideService != null && !groupDocType.isEmpty()) {
                    var guideOpt = guideService.findActiveGuide(code, groupDocType, "INBOUND");
                    if (guideOpt.isPresent()) {
                        var guideSpec = guideOpt.get();
                        var guideErrors = translation.validate(new ByteArrayInputStream(saved.payload()), guideSpec);
                        if (guideErrors != null && !guideErrors.isEmpty()) {
                            String guideCode = guideErrors.stream().anyMatch(e -> "X12_GUIDE_MISSING_SEG".equals(e.code()))
                                    ? "X12_GUIDE_MISSING_SEG"
                                    : "X12_GUIDE_CODE_INVALID";
                            String detail = guideErrors.stream()
                                    .limit(5)
                                    .map(X12ValidationError::message)
                                    .collect(java.util.stream.Collectors.joining("; "));
                            reportFailure(code, groupDocType, "GUIDE_VALIDATE", id, guideCode, detail);
                            if (guideSpec.onViolation() == PartnerGuideSpec.ViolationAction.REJECT) {
                                guideRejected = true;
                                guideRejectedSummary = detail;
                                ackErrors = guideErrors;
                            }
                        }
                    }
                }
                if (!auto || !configuration(code).autoReply997())
                    continue;
                var single = new X12Interchange(inbound.delimiters(), inbound.senderQualifier(), inbound.senderId(), inbound.receiverQualifier(), inbound.receiverId(), inbound.date(), inbound.time(), inbound.version(), inbound.controlNumber(), false, inbound.usageIndicator(), List.of(g));
                var ack = translation.wrapOutbound(p, EdiEnum.DocType.FUNCTIONAL_ACK_997, FunctionalAck997Builder.build(single, ackErrors));
                var bytes = new ByteArrayOutputStream();
                translation.writeTo(ack, bytes);
                store.write("x12-ack/" + id + "-" + As2FileStore.hash(g.controlNumber().getBytes(StandardCharsets.UTF_8)) + ".json", Base64.getEncoder().encodeToString(bytes.toByteArray()));
                if (!repository.owns(id,System.currentTimeMillis()))
                    throw new IllegalStateException("ACK lease expired; delivery requires review");
                if (!database.acquireSlots(code, id, globalLimit, partnerLimit, 600000)) {
                    if (!replied)
                        repository.releaseToReady(id,System.currentTimeMillis());
                    else {
                        finish(id, "UNCONFIRMED", "Partial group replies sent; remaining groups require review");
                        reportFailure(code, "997", "GUIDE_VALIDATE", id, "UNCONFIRMED", "Partial group replies sent; remaining groups require review");
                    }
                    return;
                }
                sending = true;
                As2Runtime.Event result;
                try {
                    result = as2.sendFunctionalAck(code, bytes.toByteArray(), source);
                } finally {
                    database.releaseSlots(id);
                }
                if (!Set.of("MDN_VERIFIED", "SENT_NO_MDN", "WAITING_MDN").contains(result.status())) {
                    finish(id, "UNCONFIRMED", "997 send delivery uncertain; AS2 event=" + result.id());
                    reportFailure(code, "997", "GUIDE_VALIDATE", id, "UNCONFIRMED", "997 send delivery uncertain; AS2 event=" + result.id());
                    return;
                }
                replied = true;
            }
            if (guideRejected) {
                finish(id, "GUIDE_REJECTED", (replied ? "违反伙伴实施指南，已回传 AK5=R 997；" : "违反伙伴实施指南，已拦截标记；") + guideRejectedSummary);
                return;
            }
            finish(id, replied ? "ACK_SENT" : matched ? "ACK_MATCHED" : "ACK_SKIPPED", replied ? "997 sent with verified MDN; source=" + source : matched ? "Received 997 correlated to outbound group" : "997 is not acknowledged; automatic reply disabled or no matching outgoing group");
        } catch (Exception e) {
            log.warn("EDI_FAILURE stage=x12-ack partner={} task={} source={} sending={} evidence={}", code, id, source, sending, TechnicalFailure.capture(e));
            String errStatus = sending ? "UNCONFIRMED" : "ACK_ERROR";
            String errMsg = e instanceof IllegalArgumentException || e instanceof IllegalStateException ? Objects.toString(e.getMessage(), "X12 processing failed") : "X12 ACK processing failed; inspect configuration and storage";
            finish(id, errStatus, errMsg);
            reportFailure(code, "997", "GUIDE_VALIDATE", id, errStatus, errMsg);
        }
    }

    @PreDestroy
    void close() {
        workers.shutdownNow();
    }
}
