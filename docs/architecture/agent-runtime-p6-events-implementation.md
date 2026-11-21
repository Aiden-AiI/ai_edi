# Agent 运行时 P6：任务与步骤事件

后续 [P7 事件时间线](agent-runtime-p7-timeline-implementation.md) 已在对话页接入真实分页事件；下文保留 P6 的阶段记录。

日期：2026-10-13。本文记录工作区实现，未部署、未调用真实模型或伙伴接口。承接 [P5 持久化派发](agent-runtime-p5-dispatch-implementation.md)。本轮聚焦后端事件和查询接口，前端时间线尚未接入。

## 实现结果

消息 execution 和 telemetry 是当前快照，不能单独解释一次工具调用失败后如何再次尝试，或取消与完成竞争时最终保存了哪个状态。本轮在这些快照之外增加不可覆盖的任务事件。事件从成功提交的消息状态变化生成，不从模型文字推断任务成功。

普通提交、续跑提交、worker 开始执行、意图接受、模型决策阶段、工具尝试、成功证据复用、目标状态变化、任务结束、取消及恢复中断都有对应事件。重复发布相同状态的快照不追加事件。记录保存事务内的状态变更；不是独立的业务执行权限来源，也不改变原合同、工具预算、恢复次数或派发策略。

## 数据与顺序

复用 `edi_ai_record`，事件 kind 为 `AGENT_TASK_EVENT`，事件键为 `evt:<taskId>:<8位序号>`；UUID 任务键长度49。另以 `AGENT_EVENT_HEAD / events:<taskId>` 保存任务末序号。事件行只允许唯一插入，不使用 put 覆盖；末序号只在消息事务内更新。

每个任务的 sequence 从1递增。事件包含 version、任务/会话 ID、类型、时间戳、步骤序号、迭代、目标、工具、尝试次数、前后状态、证据 ID、续跑来源任务，以及结构化 outcomeStatus/retryable。没有用户需求正文、提示词、模型推理、工具参数、结果正文、凭据或异常详情。先记录步骤和目标的终止变化，再记录任务终态；同一任务的可靠排序依据是 sequence，不能依赖服务器时钟严格单调。

事件类型：

- `TASK_SUBMITTED / TASK_STARTED / TASK_FINISHED / TASK_CANCELLED / TASK_INTERRUPTED`：任务生命周期。
- `INTENT_ACCEPTED`：当前消息接受的合同意图；续跑可以在提交时接受原意图，事件不表示重新调用识别模型。
- `MODEL_DECISION_STARTED / MODEL_DECISION_FINISHED`：决策阶段状态，不等于供应商确认收到一次请求；实际模型 usage 仍查询原用量账本。
- `TOOL_ATTEMPT_STARTED / TOOL_ATTEMPT_FINISHED`：工具步骤开始与完成，保留最终结构化结果状态和运行时给出的重试许可。
- `TOOL_EVIDENCE_REUSED / TASK_RESUME_BOUND`：成功证明复用及来源任务，复用 attempt 为0，不能计为新增工具调用。
- `GOAL_STATUS_CHANGED`：计划目标状态或已提交尝试计数发生变化。

工具 attempt 是同一任务内相同 goalId/tool 的累计调用序号；OFF 模式缺少 goalId 时按工具累计。它不是相同参数重试的幂等键，参数锁定与是否允许重试继续由原运行时判断。目标事件取自已提交 telemetry；不是独立推测每个目标的隐藏过程。

## 与消息事务的关系

P4 的 `AgentConversationLease.guarded` 已持有租约和消息行锁。本轮在动作完成后读取实际更新的消息，对比事务开始前的消息，追加事件及更新事件头，然后一起提交。P5 的 RUNNING/STARTED 开始事务也通过这一守卫，事件与这两个状态一起落库。

普通/续跑提交在原事务内记录 TASK_SUBMITTED。取消使用消息 CAS、事件追加的同一事务；保留正在终止步骤的 goalId/outcome/observationId，避免取消事件丢失目标归属。启动/超时恢复将恢复 CAS 与中断事件放在同一事务；租约到期接管前代任务也记录中断，包含没有 execution 快照的排队任务。

因此事件写入失败时，相关消息更新、事件插入及序号推进一起回滚。竞争者只有 CAS 胜者能记录状态变化，避免取消/完成产生两个互相矛盾的任务终态事件。数据库消息行锁串行化同一任务的序号推进；不同任务的事件序号独立。

已发出的模型/工具请求、工具证据归档及用量账本仍有各自边界，不属于这个短事务。事件持久化失败不能撤回外部效果，也不会自动授权重放。这里是事务化状态事件日志，尚不是可从事件重建全部执行对象的 event sourcing 系统；没有独立写操作幂等键或业务补偿。

## 查询接口

GET `/api/admin/ai/conversations/{id}/messages/{messageId}/events?afterSequence=0&limit=50`

沿用管理接口鉴权；服务先校验会话存在、消息角色为 assistant 且属于该会话，再读任务事件。afterSequence 范围0–99,999,999，limit 范围1–100。响应 data 包含 events、nextSequence、hasMore；读取 limit+1 判断下一页，用固定宽度事件 ID 做 keyset 查询。空页保持传入游标，方便客户端增量读取。

SQL 位于 AiRecordMapper，经 IAiRecordRepository/AiRecordRepository 端口暴露，没有在应用层嵌入 SQL，也没有复用最多50条的通用 list。事件存储的 partner_code 列使用 taskId 作为分区键，代表任务范围，不表示交易伙伴。

历史消息不会补造缺失事件。仍在进行的历史任务若后续发生更新，只记录新提交的变化；旧消息事件接口可以返回空页。没有有效 id/conversationId/assistant 角色的旧记录保留原恢复行为，不合成事件。

## 验证和边界

新增 AgentTaskEventTest 七项，覆盖有序工具尝试与超时/重试元数据、无敏感正文、重复快照去重、事件及序号已写入后异常导致整体回滚、并发取消/完成仅一终态、中断步骤/任务记录、无 execution 排队任务中断、目标状态变化以及超过50条的游标分页与越权/参数拒绝。控制器新增只读游标接口测试；P3 成功续跑用例检查来源事件、复用 attempt=0 和无重复查询尝试。恢复 mock 仓储显式执行事务回调，保留 CAS 竞争验证。

相关后端回归 **182项全部通过，零失败、零错误、零跳过**，日志 `/tmp/ai-edi-agent-p6-final.log`。覆盖意图、工具执行、多轮、恢复、租约、派发、事件、草稿、时间查询、模型用量、记忆、提示词及持久化架构。`git diff --check` 通过。本轮无前端源码改动，未重复前端构建，未执行 MySQL 多节点故障演练。

尚未实现前端时间线、事件订阅、全局事件检索/清理、独立 Step/Attempt 实体、完整事件重放、输入绑定及动态重规划。事件会增加状态更新的数据库写入量，当前使用每任务有界执行预算控制事件产生，历史保留量仍需后续治理。

## 学习顺序

从 AgentTaskEvent 与 AgentTaskEventJournal 看字段白名单、快照差异与序号；再看 AgentConversationLease.guarded、EdiAgentService.cancel、AiTaskRecoveryService 的事务边界；最后看 AgentRuntimeController 的查询接口、AiRecordMapper.taskEvents 的分页，以及 AgentTaskEventTest 的并发和回滚用例。
