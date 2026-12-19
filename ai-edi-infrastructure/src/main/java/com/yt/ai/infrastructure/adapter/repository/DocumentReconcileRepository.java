package com.yt.ai.infrastructure.adapter.repository;

import com.yt.ai.domain.reconcile.adapter.repository.IDocumentReconcileRepository;
import com.yt.ai.domain.reconcile.adapter.repository.IDocumentReconcileRepository.PartnerOrderKey;
import com.yt.ai.domain.reconcile.model.ReconcileModels.Expected997Anomaly;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileCheckpoint;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileIssue;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileIssuePage;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileIssueQuery;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileReport;
import com.yt.ai.infrastructure.dao.DocumentReconcileMapper;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Repository;

/** 跨单据全链路对账仓储适配器。 */
@Repository
public class DocumentReconcileRepository implements IDocumentReconcileRepository {

    private final DocumentReconcileMapper mapper;

    public DocumentReconcileRepository(DocumentReconcileMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public UpsertIssueResult upsertOpenIssue(ReconcileIssue candidate) {
        return mapper.upsertOpenIssue(candidate);
    }

    @Override
    public void attachExceptionCase(String orgId, String issueId, String exceptionCaseId, long updatedAt) {
        mapper.attachExceptionCase(orgId, issueId, exceptionCaseId, updatedAt);
    }

    @Override
    public int autoResolveStale(String orgId, Set<String> activeKeys, Set<String> evaluatedOrderIds, long nowMs) {
        return mapper.autoResolveStale(orgId, activeKeys, evaluatedOrderIds, nowMs);
    }

    @Override
    public int autoResolveStale(
            String orgId, Set<String> activeKeys, Set<String> evaluatedOrderIds, boolean sweep997, long nowMs) {
        return mapper.autoResolveStale(orgId, activeKeys, evaluatedOrderIds, sweep997, nowMs);
    }

    @Override
    public Optional<ReconcileIssue> findIssue(String orgId, String id) {
        return mapper.findIssue(orgId, id);
    }

    @Override
    public Optional<ReconcileIssue> resolveIssue(String orgId, String id, String note, long nowMs) {
        return mapper.resolveIssue(orgId, id, note, nowMs);
    }

    @Override
    public ReconcileIssuePage pageIssues(ReconcileIssueQuery query) {
        return mapper.pageIssues(query);
    }

    @Override
    public List<ReconcileIssue> openIssuesForOrders(String orgId, List<PartnerOrderKey> orders) {
        return mapper.openIssuesForOrders(orgId, orders);
    }

    @Override
    public Map<String, Long> countOpenByRule(String orgId, List<String> allowedPartners) {
        return mapper.countOpenByRule(orgId, allowedPartners);
    }

    @Override
    public List<Expected997Anomaly> find997Anomalies(long nowMs, long sinceMs, int limit) {
        return mapper.find997Anomalies(nowMs, sinceMs, limit);
    }

    @Override
    public List<Expected997Anomaly> find997AnomaliesByCursor(
            long nowMs, long sinceMs, Long cursorUpdatedAt, String cursorId, int limit) {
        return mapper.find997AnomaliesByCursor(nowMs, sinceMs, cursorUpdatedAt, cursorId, limit);
    }

    @Override
    public Optional<ReconcileCheckpoint> findCheckpoint(String jobKey) {
        return mapper.findCheckpoint(jobKey);
    }

    @Override
    public void saveCheckpoint(ReconcileCheckpoint checkpoint) {
        mapper.saveCheckpoint(checkpoint);
    }

    @Override
    public Optional<ReconcileReport> findDailyReport(String orgId, String reportDate) {
        return mapper.findDailyReport(orgId, reportDate);
    }

    @Override
    public ReconcileReport upsertDailyReport(ReconcileReport report) {
        return mapper.upsertDailyReport(report);
    }

    @Override
    public List<ReconcileReport> listReports(String orgId, int limit) {
        return mapper.listReports(orgId, limit);
    }
}
