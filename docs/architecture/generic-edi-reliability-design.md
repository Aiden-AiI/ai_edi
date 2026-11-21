# Generic EDI V1 reliability design

Scope: isolated single-instance development on the generic workflow branch. The engine remains off by default. Existing 850/855/856/846/997 queues, SQL remediation and production bootstrap are not migrated.

## Persistence boundary

Domain `WorkflowRepository` is the state port. The JDBC implementation lives in `infrastructure/dao/genericworkflow/JdbcWorkflowRepository`; raw SQL and migration stay in infrastructure. `V1Runtime` composes the port, durable artifacts, built-ins and real connectors. Its private DataSource is never registered as a Spring DataSource bean, preventing legacy MyBatis/transaction auto-configuration from switching databases.

The additive, explicitly invoked `infrastructure/src/main/resources/generic-workflow/v1.sql` creates eight `gw_v1_*` tables: definition, revision, schema, execution, attempt, artifact, audit and test control counter. The older proposed generic schema is unchanged. No automatic migration is attached to application bootstrap. Runtime DML and migration/admin DDL need separate deployment principals in a future rollout.

Draft updates use expected-version CAS. Publication locks the draft, inserts an immutable revision and enables that exact publication in one database transaction; validation failures roll back. Revision and schema rows reject UPDATE/DELETE through database triggers. Canonical JSON and SHA-256 bind frozen definitions despite MySQL JSON key ordering. Runs bind the immutable revision by foreign key and never switch to the current draft after a restart.

A reservation uses workflow/revision/idempotency digest, with a unique key and canonical input digest. Reusing the key with different input fails before another send. Execution state and node Attempt records are authoritative in MySQL; temporary maps only hold the currently running callback and loaded checkpoints. Operation identity is SHA256(executionId/nodeId), stable across safe retry Attempts. Each Attempt has a monotonic attempt number and CAS terminal update.

## Files and database consistency

`DurableArtifacts` bounds blobs at 1 MiB and admits JSON, X12 and MDN MIME. It writes a temporary file, fsyncs data, atomically renames it, fsyncs the directory, checks bytes/digest and only then registers the database reference. The root is exclusively locked by a process FileLock. Symlink artifacts, corrupt bytes and oversized blobs fail closed.

Database rollback may leave an orphan file. Orphans are retained for diagnosis; there is no automatic deletion. A database result must never be committed before its referenced bytes are durably present. Restoring a success checkpoint verifies the persisted result evidence, input and nested artifact digests. Missing/corrupt evidence blocks execution as UNCONFIRMED. This is not a cross-resource distributed transaction, a backup policy, an object-store implementation or a power-loss durability certification.

Connector evidence is appended to the audit table before and after networking. Audit callbacks bind the concrete Attempt number before connector dispatch. A late worker retains that identity; the repository CAS on the original RUNNING Attempt rejects updates after completion/reconciliation, preventing attribution to a new Attempt. Rejected late artifacts may be retained as orphans, and do not authorize a resend. Final Attempt evidence can point to the result while audit rows retain earlier request/response references. AS2 results retain raw MDN references for both successful and unsuccessful validation. Logs correlate executionId and terminal state without printing payloads or credentials.

## Recovery and retries

The recovery operation selects RUNNING/RETRYABLE only. It never selects UNCONFIRMED or WAITING_EXTERNAL. Successful checkpoints are loaded and reused without invoking or republishing their node handlers. Conditional branches and joins are re-derived from the pinned graph and preserved branch result.

Interrupted admitted pure nodes (WEBHOOK, MANUAL, MAP, VALIDATE, CONDITION, X12_GENERATE, EDI_VALIDATE, X12_PARSE) become RETRYABLE. Other node types are treated as effectful by default. An interrupted effectful Attempt becomes UNCONFIRMED, even if no network send can be proven. No expired task lease authorizes another external call.

Safe retryable nodes have a three-Attempt ceiling. Resumption is explicit through `resume` or a recovery pass; there is no background retry timer. Validation/business failures are terminal. HTTP may report RETRYABLE for refused connection under a read-only or receiver-idempotency contract, or saturation before dispatch. Timeout, lost response, unverified MDN and interruptions remain UNCONFIRMED regardless of the generic lease mechanism.

Manual reconciliation requires an operator evidence note and an accepted result, definitive failure or proof of no remote commit. It records the decision and frozen result evidence transactionally. Confirmed SUCCESS is reused and never resent; a confirmed no-commit outcome can become RETRYABLE and still respects the Attempt ceiling. An accepted-but-unfinished HTTP 202 uses WAITING_EXTERNAL and requires the same manual conclusion; no polling/async callback worker is implemented.

## Management entry points

V1 API is under `/api/admin/generic-workflows/v1`, guarded by existing AdminAccessFilter and a 1 MiB body filter. Explicit properties `edi.generic-workflow.v1.enabled`, jdbc-url/user/password/artifacts and a trusted versioned `V1Runtime.Registry` bean are required. The development configuration only accepts the dedicated local test URL/user. It does not read or modify production datasource settings.

Endpoints provide draft save/publication/disable, run, scoped history/execution/Attempts/audit, safe resume, node reconciliation and recovery. Existing React editor still uses the earlier TEST_ONLY API; it has not been silently switched to V1. Administration was verified with MockMvc and real MySQL, not a deployed production servlet environment.

## Native verification and remaining limits

Dedicated native MySQL 8.0.32 / Connector-J 8.0.28, InnoDB and fresh schema were used. Real Repository calls verify initialization/repetition, all 20 original baseline tables preserved during additive upgrade, old task row preserved, immutable triggers, durable execution/Attempts, rollback, unique/idempotency conflicts, concurrent CAS and restart reads. Additional tests abruptly halt actual child JVMs during pure computation and after a real local HTTP commit.

The temporary instance has binlog disabled so the schema-scoped migration principal can create triggers without global SUPER. Production binlog/replication, DBA trigger installation, full MIG-005 target variations, backups, capacity and filesystem/platform portability remain deployment gates. The SQL specialist's files and migrations were not changed.

R013 is not started. Multiple application instances or different artifact roots accessing the same database are unsupported; FileLock and CAS are not distributed ownership/fencing. A scheduler, asynchronous MDN, partner confirmation integration and production reconciliation permissions remain future work.


## Local development acceptance

Official OCR Delegation Mode plus Codex per-file semantic review covered 25 substantive incremental files (21 code/config/test/script and four documents), including untracked additions. Two High and one Medium issues were reproduced and fixed. Latest Java/native regression passes 737 of 771 with 34 disclosed existing conditional skips; all 43 new V1 cases and 30 actual native MySQL cases execute successfully. These results support isolated single-instance DEV_VERIFIED, replacing the historical external-OCR prerequisite. Raw rules, coverage, actual conclusions and Diff hashes are archived in `evidence/generic-workflow-v1/delegation-review/`; rule matching is not semantic acceptance. Partner/deployment/multi-instance conditions above remain outside this acceptance.
