# 本地文件容量与清理 Dry Run（R021）

本工具只统计文件元数据，不读取 EDI/证书/配置正文，不连接数据库，不归档、不重发、不删除。需要 Python 3.9+ 和支持目录文件描述符、O_NOFOLLOW 的 POSIX 系统。Windows 尚未支持。

先确认实际启动进程的工作目录及生效配置：`edi.as2.data-dir` 对应 `EDI_AS2_DATA_DIR`，默认 `data/as2`；`edi.storage.root` 对应 `EDI_STORAGE_ROOT`，默认 `./data/edi`。默认值不是实际部署路径的证明。两个根目录必须显式提供、互不包含，报告目录必须位于存储根目录之外。

```sh
python3 scripts/storage-dry-run.py \
  --as2-root /absolute/path/to/as2 \
  --storage-root /absolute/path/to/edi \
  --output-dir /absolute/path/to/new-private-report
```

输出 `summary.json`（容量、类型、扩展名、一级目录和各文件系统可用空间）、`files.jsonl`（逐文件相对路径、大小、修改时间和保护理由）、`audit.jsonl`（扫描起止、读错误与零删除记录）。报告目录0700、文件0600；拒绝覆盖既有报告。文件名可能包含业务标识，报告也须按敏感运维资料保护，不提交 Git。修改时间只用于历史清单排序，不代表业务完成时间或合同到期时间。

`apparent_bytes` 是文件逻辑长度；`allocated_bytes_estimate` 按各路径 st_blocks 估算，硬链接可能重复计数；同文件系统的各根目录可用空间不能相加。扫描是非原子观测，不是备份验证。目录遍历流式进行，最大深度64，默认最多100000个目录/文件条目，支持 `--max-entries` 至1000000。触及上限或发生读错误时返回 INCOMPLETE/退出1，不能把部分统计当总量。正常退出0；输入/执行失败退出2。失败后可能留下只有 SCAN_STARTED 的部分报告，应保留以供核验。

## 846 无引用候选

没有引用快照时，全部引用状态为 UNKNOWN，不把文件年龄、扩展名或任务终态当作删除依据。AS2、997、历史迁移、旧链路、配置和临时文件始终保护。

只有经授权从**同一数据库一致性快照**导出的完整 `edi_inventory846_artifact` 加 `edi_inventory846_file_link` 引用清单，才可辅助识别846无引用候选。必须包括全部伙伴、全部任务状态和全部stage；不得过滤 SENT/ERROR/UNCONFIRMED，不得截断分页。Artifact即使没有Job也保留；审计链接即使没有Artifact也必须导出 artifact_id，不能用 INNER JOIN 丢掉悬挂引用。未核对数据库、保留要求、人工审计或迁移完整性时，声明 complete=false。

CSV 必须包含 `relative_path,artifact_id` 列。relative_path为数据库中的 UUID.bin，不带目录；缺失时由合法artifact_id推导以保护悬挂审计引用。可附加 job_status/audit_reference，不输出到文件清单。输入上限50MiB/100000行，超限拒绝候选分析，不接受部分导出。不得把报文正文或秘密配置作为输入。

配套 snapshot.json 示例（SHA256、根目录和时间必须替换为真实导出信息）：

```json
{
  "schema_version": 1,
  "scope": "inventory846-artifact-and-audit-links",
  "as2_root": "/absolute/path/to/as2",
  "complete": false,
  "captured_at": "2026-10-09T00:00:00+00:00",
  "references_sha256": "<refs.csv 的完整 SHA256>"
}
```

使用 `--references /path/refs.csv --snapshot /path/snapshot.json`。工具核对范围、根目录、时区、CSV校验和及读取前后稳定性；完整快照里没有引用、且文件修改时间不晚于快照时间的 UUID.bin，仅标记 NO_REFERENCE_IN_SUPPLIED_SNAPSHOT / review_candidate=true。操作者的 complete 声明不是可信删除授权：在途生成文件尚未入库、快照后新增引用、时间漂移或遗漏外部审计仍可能产生候选。因此所有文件保持 ACTIVE、delete_eligible=false；必须再次核对静默窗口和最新引用。本工具没有删除参数或删除执行路径。

## 生命周期合同

- ACTIVE：配置、在途/待重试任务、未确认发送、待MDN/997核对、人工/合同保留、迁移未完成、引用不明和临时文件均保留。SENT/MDN_VERIFIED不代表997或业务接受，也不自动解除保留。
- ARCHIVED：将来只有归档副本完整性、校验和、访问控制、数据库读取指向和恢复演练得到确认后，才能记录为已归档；本工具不伪造此状态。
- DELETE_PENDING：须确认对应伙伴/文档保留期限、无活跃/审计/回执/迁移引用、无保留令、归档可恢复及明确删除授权。当前没有任何默认30/90天策略。
- DELETED：只有将来获得授权且实际删除、数据库引用处置和审计记录均成功，才可记录；当前没有该执行能力。

待业务/安全确认：各伙伴850/855/856/846/997与AS2/MDN原文保留期限、合同/法律要求、人工保留解除流程、历史迁移完成证明、归档介质与恢复标准、容量告警阈值及删除审批主体。在确认前，容量耗尽风险仍存在，应通过本报告及时安排人工扩容或独立归档决策。
