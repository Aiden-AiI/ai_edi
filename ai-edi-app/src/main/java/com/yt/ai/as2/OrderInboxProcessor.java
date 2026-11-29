package com.yt.ai.as2;
import com.fasterxml.jackson.databind.*;
import com.yt.ai.domain.mapping.service.OrderMappingEngine;
import com.yt.ai.domain.order.adapter.repository.IOrder850Repository;
import com.yt.ai.domain.order.model.Order850Models.*;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.domain.translation.service.Order850Translator;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import com.yt.ai.types.observability.TechnicalFailure;
import com.yt.ai.workflow.WorkflowPortArchive;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import lombok.extern.slf4j.Slf4j;

import static com.yt.ai.as2.Order850Runtime.BATCH_TEST_ENDPOINT;
import static com.yt.ai.as2.Order850Runtime.TEST_ENDPOINT;

/**
 * File preparation, exclusive snapshot publication and fenced inbox commit.
 */
@Slf4j(topic = "com.yt.ai.as2.Order850Runtime")
final class OrderInboxProcessor {

    private WorkflowPortArchive portArchive;
    void attachPortArchive(WorkflowPortArchive archive) { this.portArchive=archive; }
    private final As2FileStore store;

    private final ObjectMapper json;

    private final PartnerConfigurationService partners;

    private final Order850Database database;

    private final Order850Workers workers;

    private final OrderConfigurationStore policies;

    private record PreparedJob(Job job, String bodyJson) {
    }

    OrderInboxProcessor(As2FileStore store, ObjectMapper json, PartnerConfigurationService partners, Order850Database database, Order850Workers workers, OrderConfigurationStore configuration) {
        this.store = store;
        this.json = json;
        this.partners = partners;
        this.database = database;
        this.workers = workers;
        this.policies = configuration;
    }

    void processInbox(IOrder850Repository.Inbox inbox, Order850Translator translator) {
        String owner = UUID.randomUUID().toString();
        // Exclude stale publishers across workers/processes without holding a database transaction.
        try (var publication = store.tryLease("order850/locks/" + inbox.id() + ".json")) {
            if (publication == null || !database.claimInbox(inbox.id(), owner, workers.leaseMs))
                return;
            try {
                var prepared = prepareInbound(inbox.id(), inbox.partner(), inbox.message(), translator);
                if (!database.ownsInbox(inbox.id(), owner))
                    throw new IllegalStateException("接收任务租约失效");
                if (prepared != null && prepared.snapshot() != null) {
                    store.write("order850/maps/" + inbox.id() + ".json", prepared.snapshot());
                }
                database.transaction(() -> {
                    if (!database.lockInbox(inbox.id(), owner))
                        throw new IllegalStateException("接收任务租约失效");
                    commitInbound(prepared);
                    var source = prepared == null ? null : database.source(inbox.id());
                    database.finishInbox(inbox.id(), owner, source == null || Set.of("WAITING_CONFIG", "WAITING_WORKFLOW").contains(source.status()), "处理完成");
                    return null;
                });
            } catch (Exception failure) {
                recordInboxFailure(inbox, owner, failure);
            }
        } catch (Exception failure) {
            logFailure("inbox-publication", inbox.id(), failure);
        }
    }

    private void recordInboxFailure(IOrder850Repository.Inbox inbox, String owner, Exception failure) {
        try {
            int revision = policies.workflow(inbox.partner()).revision();
            database.transaction(() -> {
                if (database.lockInbox(inbox.id(), owner)) {
                    String detail = "执行异常（" + failure.getClass().getSimpleName() + "），记录保留，等待恢复";
                    source(inbox.id(), inbox.partner(), inbox.message(), "PROCESSING_ERROR", detail, null);
                    trace(inbox.id(), inbox.partner(), inbox.message(), revision, List.of(new Step("SYSTEM", "ERROR", detail)));
                    database.finishInbox(inbox.id(), owner, true, detail);
                    reportFailure(inbox.partner(), "INBOX", inbox.id(), "PROCESSING_ERROR", detail);
                }
                return null;
            });
        } catch (Exception persistenceFailure) {
            logFailure("error-persistence", inbox.id(), persistenceFailure);
        }
        logFailure("ingest", inbox.id(), failure);
    }

    private PreparedInbound prepared(String id, String code, String message, int revision, List<Step> steps, String status, String detail, String xml, List<PreparedJob> jobs, MappingSnapshot snapshot) {
        String now = Instant.now().toString();
        return new PreparedInbound(new Source(id, code, message, status, detail, xml, now), new Run(id, code, message, revision, List.copyOf(steps), now), List.copyOf(jobs), snapshot, List.of());
    }

    private PreparedInbound prepareInbound(String id, String code, String messageId, Order850Translator translator) throws Exception {
        var payload = store.read("inbox/" + id + ".json", As2Runtime.StoredPayload.class);
        if (payload == null)
            return null;
        var workflow = policies.workflow(code);
        var portContext=portArchive==null?null:portArchive.context(code,"850",id,messageId);
        List<Step> steps = new ArrayList<>();
        steps.add(new Step("AS2", "SUCCESS", "签名/解密校验完成，报文已持久化"));
        if (!workflow.enabled()) {
            steps.add(new Step("X12", "WAITING", "工作流已暂停"));
            return prepared(id, code, messageId, workflow.revision(), steps, "WAITING_WORKFLOW", "等待启用工作流", null, List.of(), null);
        }
        byte[] rawBytes = payload.payload();
        if (rawBytes == null || rawBytes.length == 0) {
            java.nio.file.Path largeBlob = store.root().resolve("inbox-large/" + id + ".x12");
            if (java.nio.file.Files.exists(largeBlob)) {
                rawBytes = java.nio.file.Files.readAllBytes(largeBlob);
            }
        }
        String text = new String(rawBytes == null ? new byte[0] : rawBytes, StandardCharsets.UTF_8);
        if (!text.startsWith("ISA")) {
            steps.add(new Step("X12", "SKIPPED", "不是X12报文"));
            return prepared(id, code, messageId, workflow.revision(), steps, "SKIPPED", "不是X12报文", null, List.of(), null);
        }
        if(portArchive!=null) portArchive.capture(portContext,"X12","INPUT","x12","X12","RECEIVED",text,"验签解密后的X12原文");
        Order850Translator.Parsed parsed;
        try {
            parsed = translator.parse(text, partners.get(code));
            steps.add(new Step("X12", "SUCCESS", "交换头、控制号、段数校验完成，生成XML"));
            if(portArchive!=null) portArchive.capture(portContext,"X12","OUTPUT","xml","XML","SUCCESS",parsed.xml(),"执行时解析出的XML");
        } catch (IllegalArgumentException failure) {
            steps.add(new Step("X12", "ERROR", failure.getMessage()));
            if(portArchive!=null) portArchive.capture(portContext,"X12","OUTPUT","error","XML","ERROR",null,failure.getMessage());
            reportFailure(code, "X12_PARSE", id, "INVALID", failure.getMessage());
            return prepared(id, code, messageId, workflow.revision(), steps, "INVALID", failure.getMessage(), null, List.of(), null);
        }
        var types = parsed.transactions().stream().map(tx -> tx.transactionSetCode()).distinct().toList();
        if (!types.contains("850")) {
            steps.add(new Step("ROUTE_850", "SKIPPED", "ST01=" + String.join(",", types) + "，未进入850订单分支"));
            return prepared(id, code, messageId, workflow.revision(), steps, "SKIPPED", "非850事务，未调用订单接口", parsed.xml(), List.of(), null);
        }
        if (types.size() > 1) {
            steps.add(new Step("ROUTE_850", "ERROR", "混合事务交换暂不支持，未推送任何订单"));
            reportFailure(code, "X12_PARSE", id, "X12_MIXED_GROUP", "混合事务交换暂不支持");
            return prepared(id, code, messageId, workflow.revision(), steps, "INVALID", "混合事务交换暂不支持", parsed.xml(), List.of(), null);
        }
        steps.set(steps.size() - 1, new Step("X12", "SUCCESS", "交换头、控制号、段数校验完成，识别ST01=850并生成XML"));
        var configuration = policies.stored(code);
        if (configuration == null) {
            steps.add(new Step("MAP", "WAITING", "等待伙伴映射配置"));
            return prepared(id, code, messageId, workflow.revision(), steps, "WAITING_CONFIG", "等待保存850映射配置", parsed.xml(), List.of(), null);
        }
        Order850Translator.Translation result;
        MappingSnapshot snapshot;
        try {
            var rules = policies.mapConfiguration(code);
            if ("XML".equals(rules.outputFormat()))
                throw new IllegalArgumentException("订单HTTP节点需要JSON，请将MAP输出格式设为JSON");
            var base = translator.map850(parsed, OrderConfigurationStore.mapping(configuration));
            if(portArchive!=null) portArchive.capture(portContext,"MAP","INPUT","source-r"+rules.revision(),"XML","RECEIVED",OrderMappingEngine.sourceXml(parsed,base),"MAP实际输入模型；含默认值上下文");
            result = OrderMappingEngine.apply(parsed, base, rules);
            snapshot = new MappingSnapshot(code, rules.revision(), OrderMappingEngine.sourceXml(parsed, base), result.mappedXml(), rules.template() != null && !rules.template().isNull());
            steps.add(new Step("MAP", "SUCCESS", "映射规则 v" + rules.revision() + "，直接生成接口JSON，共 " + result.orders().size() + " 张订单"));
        } catch (IllegalArgumentException failure) {
            steps.add(new Step("MAP", "ERROR", failure.getMessage()));
            if(portArchive!=null) portArchive.capture(portContext,"MAP","OUTPUT","error","JSON","ERROR",null,failure.getMessage());
            reportFailure(code, "MAP", id, "INVALID", failure.getMessage());
            return prepared(id, code, messageId, workflow.revision(), steps, "INVALID", failure.getMessage(), parsed.xml(), List.of(), null);
        }
        List<PreparedJob> jobs = new ArrayList<>();
        int outputIndex=0;
        var evaluatedRisks = new ArrayList<com.yt.ai.domain.ops.model.P2AiModels.RiskGateRecord>();
        for (var order : result.orders()) {
            byte[] body = json.writeValueAsBytes(order.json());
            json.readTree(body);
            if(portArchive!=null) portArchive.capture(portContext,"MAP","OUTPUT",(outputIndex++)+":"+order.orderId()+":r"+snapshot.revision(),"JSON","SUCCESS",new String(body,StandardCharsets.UTF_8),"映射规则 v"+snapshot.revision()+"；单订单输出");
            String jobId = As2FileStore.hash((code + "\n" + result.usageIndicator() + "\n" + order.orderId()).getBytes(StandardCharsets.UTF_8));
            Job candidate = new Job(jobId, id, code, order.orderId(), result.usageIndicator(), As2FileStore.hash(body), order.json(), configuration.enabled() ? "READY" : "PAUSED", "已转换；等待启用推送或手动联调", Instant.now().toString());
            if (riskService != null) {
                var risk = riskService.evaluate(candidate);
                if (risk.status() == com.yt.ai.domain.ops.model.P2AiModels.RiskStatus.BLOCKED) {
                    candidate = new Job(jobId, id, code, order.orderId(), result.usageIndicator(), candidate.payloadHash(), candidate.body(), "PAUSED", "触发850智能风控拦截，待人工确认放行", candidate.timestamp());
                }
                if (risk.status() != com.yt.ai.domain.ops.model.P2AiModels.RiskStatus.PASSED) {
                    evaluatedRisks.add(risk);
                }
            }
            jobs.add(new PreparedJob(candidate, new String(body, StandardCharsets.UTF_8)));
        }
        return new PreparedInbound(new Source(id, code, messageId, "PARSED", "850已校验并转换；997由独立X12回执队列按配置处理", result.xml(), Instant.now().toString()), new Run(id, code, messageId, workflow.revision(), List.copyOf(steps), Instant.now().toString()), List.copyOf(jobs), snapshot, List.copyOf(evaluatedRisks));
    }

    private record PreparedInbound(Source source, Run run, List<PreparedJob> jobs, MappingSnapshot snapshot, List<com.yt.ai.domain.ops.model.P2AiModels.RiskGateRecord> risks) {
    }

    private void commitInbound(PreparedInbound prepared) {
        if (prepared == null)
            return;
        boolean conflict = false;
        int created = 0;
        for (var candidate : prepared.jobs()) {
            var job = candidate.job();
            var old = database.job(job.id());
            if (old != null) {
                if (!old.payloadHash().equals(job.payloadHash()))
                    conflict = true;
                continue;
            }
            if (database.insertJob(job, candidate.bodyJson()))
                created++;
            else {
                var concurrent = database.lockedJob(job.id());
                if (concurrent == null || !concurrent.payloadHash().equals(job.payloadHash()))
                    conflict = true;
            }
        }
        Source source = prepared.source();
        Run run = prepared.run();
        if (prepared.snapshot() != null) {
            var steps = new ArrayList<>(run.steps());
            steps.add(new Step("REST", conflict ? "ATTENTION" : created == 0 ? "SKIPPED" : "WAITING", conflict ? "订单内容冲突，保留原任务" : created == 0 ? "重复订单未创建新任务，请查看原订单同步结果" : "已进入持久化订单队列"));
            run = new Run(run.id(), run.partnerCode(), run.messageId(), run.revision(), List.copyOf(steps), run.timestamp());
            if (conflict)
                source = new Source(source.id(), source.partnerCode(), source.messageId(), "CONFLICT", "同一订单号内容变化，保留原订单，需人工核对", source.xml(), source.timestamp());
        }
        database.run(run);
        database.source(source);
        if (riskService != null && prepared.risks() != null) {
            for (var j : prepared.jobs()) {
                if (prepared.risks().stream().anyMatch(r -> r.jobId().equals(j.job().id()))) {
                    riskService.evaluateAndPersist(j.job());
                }
            }
        }
    }

    private void source(String id, String code, String message, String status, String detail, String xml) throws Exception {
        database.source(new Source(id, code, message, status, detail, xml, Instant.now().toString()));
    }

    private void trace(String id, String code, String message, int revision, List<Step> steps) throws Exception {
        database.run(new Run(id, code, message, revision, List.copyOf(steps), Instant.now().toString()));
    }

    private volatile com.yt.ai.ops.ExceptionHubService exceptionHub;
    private volatile com.yt.ai.ops.Order850RiskService riskService;

    void attachExceptionHub(com.yt.ai.ops.ExceptionHubService hub) {
        this.exceptionHub = hub;
    }

    void attachRiskService(com.yt.ai.ops.Order850RiskService riskService) {
        this.riskService = riskService;
    }

    private void reportFailure(String partner, String stage, String refId, String statusOrCode, String detail) {
        var hub = this.exceptionHub;
        if (hub == null) return;
        try {
            hub.recordFailure(partner, "850", stage, refId, "", statusOrCode, detail);
        } catch (Exception ignored) {}
    }

    private void logFailure(String stage, String id, Exception e) {
        log.warn("EDI_FAILURE stage={} reference={} evidence={}", stage, id, TechnicalFailure.capture(e));
    }
}
