# Agent P10：待执行容量与安全清理基础

日期：2026-10-13。已实现工作区源码与测试，未部署、未提交或推送。本轮接续 P9；默认意图 OFF 和现有业务确认流程保持原配置。

## 1. 本轮交付

普通请求与显式只读续跑增加跨实例的持久化待执行任务容量限制。默认最多 128 条 READY 派发记录，配置键为 `ai.agent.max-pending-tasks`，允许 1–10000。所有连接同一数据库的服务实例应配置一致。

`send → admissionTransaction → lease/user/message → dispatch.save → reserveAgentDispatchCapacity → outbox/event → commit`；续跑路径还包含源检查点锁、认领和子检查点。容量不足抛出 `AgentQueueFullException`，事务整体回滚，用户消息、标题、租约、事件和续跑认领不会部分落盘。管理接口返回 HTTP 503、`AGENT_QUEUE_FULL` 与 `Retry-After: 5`。这只是建议稍后重试，没有自动重发用户请求。

接纳事务明确使用 READ COMMITTED。`agent:dispatch-capacity` 单行 upsert 获取数据库排他锁；在持锁期间检查 READY 数量并写入新派发记录，锁直到提交/回滚才释放。读取派发记录不加锁，避免与执行器的会话租约/消息/派发锁顺序形成环路。READ COMMITTED 保证等待上一提交者后能看到其提交结果，避免 MySQL REPEATABLE READ 的旧快照漏算。普通持久化事务的隔离级别未改变；错误隔离级别调用容量检查会明确失败。

容量直接从派发记录计算，没有需要崩溃补偿的预留计数器。STARTED/DONE 不占待执行容量；READY 即使对应消息已终止，也在原派发扫描将其关闭前保守计入。这是全局待执行积压限制，不是跨节点执行并发限制、租户配额或金额预算。数据库查询仍需过滤派发 JSON，成本随历史派发记录增长，不承诺常数时间。

## 2. 清理边界

新增 `AgentRetentionService`，默认 `ai.agent.retention.enabled=false`，默认保留 30 天，配置键 `ai.agent.retention.days`，允许 1–3650。年龄按数据库 `updated_at` 判断；每分钟最多处理两种记录各 100 个候选，不依赖历史列表的最近 50 条限制。

只接受以下两种记录：

- `AGENT_DISPATCH`：版本 1、状态 DONE，ID 和归属匹配，所属 assistant 消息已终止。
- `AGENT_CHECKPOINT`：版本 1、已过期、ID 和归属匹配，所属 assistant 消息已终止，并且没有该源任务的 `AGENT_RESUME` 认领。已认领的祖先检查点保守保留，即使其子任务也结束。

活动任务、未到期检查点、READY/STARTED 派发、未知版本、损坏 JSON、缺失或不匹配的所属消息都受到保护。不会清理 MESSAGE、CONVERSATION、业务 PLAN、TOOL、AGENT_EVIDENCE、AGENT_TASK_EVENT、AGENT_EVENT_HEAD、AI_MODEL_USAGE、AGENT_RESUME、AGENT_LEASE、容量锁、设置或长期记忆。

因此，证据回读、原始费用记录、任务时间线和恢复成功证明仍可用。本轮不声称解决所有历史数据增长；事件/证据/费用账本归档与引用计数留到后续阶段。

实际删除在逐记录短事务中使用原始 JSON CAS 获取记录锁、复核资格并删除。扫描后内容变化或更新时间被刷新则不删除；资格锁只增加 revision，不刷新年龄。续跑创建认领前锁住相同源检查点并重新检查过期时间，防止清理与认领同时提交。

## 3. 管理接口与配置

现有 `/api/admin/ai` 管理权限边界下新增：

```text
GET  /api/admin/ai/agent/retention?kind=AGENT_DISPATCH&cursor=&limit=50
POST /api/admin/ai/agent/retention?kind=AGENT_DISPATCH&cursor=&limit=50
```

GET 只预览；POST 重新扫描和复核，且必须开启清理配置。kind 仅允许上述两种；limit 1–100，cursor 最长 64 字符。返回 dryRun、scanned、eligible、deleted、protectedRecords、eligibleIds、nextCursor、hasMore。eligibleIds 是本批初步合格项；并发更新可能使 deleted 小于 eligible，不能将预览当作删除成功证明。protectedRecords 指扫描时不合格项，不含 CAS 冲突项。

按 `nextCursor` 分页到 `hasMore=false`，后续巡检从空游标重新开始，能再次检查此前受保护或并发改变的记录。自动巡检各实例均可运行；相同 JSON CAS 使同一条记录最多成功删除一次。配置关闭时自动巡检不执行，POST 拒绝，GET 仍可预览。未新增前端维护页面。

可在部署配置中显式设置，生产启用前先预览并备份：

```yaml
ai:
  agent:
    max-pending-tasks: 128
    retention:
      enabled: false
      days: 30
```

## 4. 验证

后端定向回归 216 项通过，0 失败、0 错误、0 跳过，包括 P1–P9 既有相关回归与本轮新增 13 项：

- 两个并发提交者竞争最后一个名额，只有一个成功，另一个提交回滚。
- 回滚不泄漏容量；STARTED 释放待执行名额；隔离/事务及配置边界。
- 普通请求超限回滚消息、标题和租约；续跑超限回滚认领，可在容量恢复后再次续跑。
- GET 预览与 POST 清理分离；普通请求和续跑均返回 503。
- 默认关闭不删除，开启后可删除合格记录，保留所属消息。
- 65 条历史记录通过游标全部到达，同时保护新记录、活动记录和独立用量/证据。
- 未过期检查点、活动检查点及已认领祖先受到保护。
- 扫描后变更记录、正文不变但更新时间刷新均导致 CAS 删除失败；未知版本、缺失归属、非法 kind/limit 拒绝或保护。

本机日志：`/tmp/ai-edi-agent-p10-final.log`。使用 H2 MySQL 模式、真实事务/CAS和 mock 模型；尚未对真实 MySQL 并发、线上容量阈值或生产数据清理做验收。前端本轮没有新增修改，未重复执行前端检查；P9 的前端验证记录见其实施文档。`git diff --check` 通过。

## 5. 下一阶段

继续完善引用感知的历史归档：将事件、证据和费用账本分别设定保留策略，支持恢复祖先保护、可审计的删除批次和容量统计，再增加维护界面。跨节点执行并发、租户资源授权/配额，以及多供应商模型注册与路由仍分别需要独立实施。
