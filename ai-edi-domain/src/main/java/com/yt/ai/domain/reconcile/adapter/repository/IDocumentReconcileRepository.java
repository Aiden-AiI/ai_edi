package com.yt.ai.domain.reconcile.adapter.repository;

import com.yt.ai.domain.reconcile.model.ReconcileModels.Expected997Anomaly;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileIssue;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileIssuePage;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileIssueQuery;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileReport;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** 跨单据全链路对账仓储端口。 */
public interface IDocumentReconcileRepository {

    record UpsertIssueResult(ReconcileIssue issue, boolean newlyOpened) {}

    record PartnerOrderKey(String partnerCode, String poNumber) {}

    UpsertIssueResult upsertOpenIssue(ReconcileIssue candidate);

    void attachExceptionCase(String orgId, String issueId, String exceptionCaseId, long updatedAt);

    int autoResolveStale(String orgId, Set<String> activeKeys, Set<String> evaluatedOrderIds, long nowMs);

    Optional<ReconcileIssue> findIssue(String orgId, String id);

    Optional<ReconcileIssue> resolveIssue(String orgId, String id, String note, long nowMs);

    ReconcileIssuePage pageIssues(ReconcileIssueQuery query);

    List<ReconcileIssue> openIssuesForOrders(String orgId, List<PartnerOrderKey> orders);

    Map<String, Long> countOpenByRule(String orgId, List<String> allowedPartners);

    List<Expected997Anomaly> find997Anomalies(long nowMs, long sinceMs, int limit);

    ReconcileReport upsertDailyReport(ReconcileReport report);

    List<ReconcileReport> listReports(String orgId, int limit);
}
