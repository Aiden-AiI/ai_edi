package com.yt.ai.domain.shared.contract;

import com.yt.ai.domain.shared.contract.OpsWorkItemContracts.CommandRecord;
import com.yt.ai.domain.shared.contract.OpsWorkItemContracts.CommandStatus;
import com.yt.ai.domain.shared.contract.OpsWorkItemContracts.PartnerAccountBinding;
import com.yt.ai.domain.shared.contract.OpsWorkItemContracts.PoUniquenessScope;
import com.yt.ai.domain.shared.contract.OpsWorkItemContracts.ResolutionOutcome;
import com.yt.ai.domain.shared.contract.OpsWorkItemContracts.SourceType;
import com.yt.ai.domain.shared.contract.OpsWorkItemContracts.WorkItem;
import com.yt.ai.domain.shared.contract.OpsWorkItemContracts.WorkItemStatus;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class Ma1ContractsTest {

    private static final String VALID_SHA256 = "a".repeat(64);

    @Test
    void blobRefValidatesRequiredFieldsHashAndByteSize() {
        BlobRef ref = new BlobRef("local-fs", "as2/2026/12/sample.edi", VALID_SHA256, 0L, "application/edi-x12");
        assertEquals(0L, ref.byteSize());
        assertEquals(VALID_SHA256, ref.sha256());

        assertThrows(IllegalArgumentException.class,
                () -> new BlobRef(" ", "key", VALID_SHA256, 1L, "text/plain"));
        assertThrows(IllegalArgumentException.class,
                () -> new BlobRef("s3", null, VALID_SHA256, 1L, "text/plain"));
        assertThrows(IllegalArgumentException.class,
                () -> new BlobRef("s3", "key", VALID_SHA256, 1L, ""));
        // 非法摘要：大写、长度不足、非十六进制
        assertThrows(IllegalArgumentException.class,
                () -> new BlobRef("s3", "key", "A".repeat(64), 1L, "text/plain"));
        assertThrows(IllegalArgumentException.class,
                () -> new BlobRef("s3", "key", "a".repeat(63), 1L, "text/plain"));
        assertThrows(IllegalArgumentException.class,
                () -> new BlobRef("s3", "key", "g".repeat(64), 1L, "text/plain"));
        assertThrows(IllegalArgumentException.class,
                () -> new BlobRef("s3", "key", VALID_SHA256, -1L, "text/plain"));
    }

    @Test
    void connectionRefAndRuleVersionRefRejectBlankFields() {
        ConnectionRef conn = new ConnectionRef("oms-main", "HTTPS", "API_KEY", "vault://oms/prod", "v2");
        assertEquals("oms-main", conn.connectionId());
        assertThrows(IllegalArgumentException.class,
                () -> new ConnectionRef("", "HTTPS", "API_KEY", "vault://oms/prod", "v2"));
        assertThrows(IllegalArgumentException.class,
                () -> new ConnectionRef("oms-main", " ", "API_KEY", "vault://oms/prod", "v2"));
        assertThrows(IllegalArgumentException.class,
                () -> new ConnectionRef("oms-main", "HTTPS", null, "vault://oms/prod", "v2"));
        assertThrows(IllegalArgumentException.class,
                () -> new ConnectionRef("oms-main", "HTTPS", "API_KEY", "", "v2"));
        assertThrows(IllegalArgumentException.class,
                () -> new ConnectionRef("oms-main", "HTTPS", "API_KEY", "vault://oms/prod", " "));

        RuleVersionRef rule = new RuleVersionRef("MAPPING", "map-850", "1.0.0", VALID_SHA256);
        assertEquals("map-850", rule.ruleId());
        assertThrows(IllegalArgumentException.class,
                () -> new RuleVersionRef(null, "map-850", "1.0.0", VALID_SHA256));
        assertThrows(IllegalArgumentException.class,
                () -> new RuleVersionRef("MAPPING", " ", "1.0.0", VALID_SHA256));
        assertThrows(IllegalArgumentException.class,
                () -> new RuleVersionRef("MAPPING", "map-850", "", VALID_SHA256));
        assertThrows(IllegalArgumentException.class,
                () -> new RuleVersionRef("MAPPING", "map-850", "1.0.0", null));
    }

    @Test
    void opsWorkItemContractsMatchSpecificationAndEnforceInvariants() {
        assertEquals(6, SourceType.values().length);
        assertEquals(4, WorkItemStatus.values().length);
        assertEquals(4, CommandStatus.values().length);
        assertEquals(2, PoUniquenessScope.values().length);
        assertEquals(8, ResolutionOutcome.values().length);

        WorkItem item = new WorkItem(
                "wi-1", "default", "ACME", "PROD", SourceType.RISK_850, "job-1",
                "PO-1001", "850", 1, WorkItemStatus.OPEN, null, null,
                1000L, null, 0L, "风控待人工核对", 1000L);
        assertEquals(WorkItemStatus.OPEN, item.status());
        assertThrows(IllegalArgumentException.class, () -> new WorkItem(
                "wi-1", "default", "ACME", "PROD", SourceType.RISK_850, "job-1",
                null, null, 1, WorkItemStatus.OPEN, null, null,
                1000L, null, -1L, "负版本号应被拒绝", 1000L));
        assertThrows(NullPointerException.class, () -> new WorkItem(
                "wi-1", "default", "ACME", "PROD", null, "job-1",
                null, null, 1, WorkItemStatus.OPEN, null, null,
                1000L, null, 0L, "缺少来源类型", 1000L));

        CommandRecord cmd = new CommandRecord(
                "cmd-1", "default", "RESOLVE_WORK_ITEM", "idem-1", VALID_SHA256,
                "wi-1", "ops-alice", CommandStatus.SUCCEEDED, "OK", "{}", 1000L, 1200L);
        assertEquals(CommandStatus.SUCCEEDED, cmd.status());
        assertThrows(IllegalArgumentException.class, () -> new CommandRecord(
                "cmd-1", "default", "RESOLVE_WORK_ITEM", " ", VALID_SHA256,
                "wi-1", "ops-alice", CommandStatus.PENDING, null, null, 1000L, null));

        PartnerAccountBinding binding = new PartnerAccountBinding(
                "pab-1", "default", "ACME", "P", "us-east",
                "OMS", "EXT-01", PoUniquenessScope.PER_ACCOUNT, true, 1000L, 1000L);
        assertEquals(PoUniquenessScope.PER_ACCOUNT, binding.poUniquenessScope());
        assertThrows(IllegalArgumentException.class, () -> new PartnerAccountBinding(
                "pab-1", "default", "ACME", "PROD", "us-east",
                "OMS", "EXT-01", PoUniquenessScope.PER_ACCOUNT, true, 1000L, 1000L));
        assertThrows(NullPointerException.class, () -> new PartnerAccountBinding(
                "pab-1", "default", "ACME", "P", "us-east",
                "OMS", "EXT-01", null, true, 1000L, 1000L));
    }
}
