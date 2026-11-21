# Agent 运行时 P9：受控剩余计划调整

日期：2026-10-13。P7/P8 已提交并推送至 `codex/agent-runtime-p5-delivery`，提交 `4796f70`。本文为后续 P9 工作区实现，未部署、未调用真实模型或伙伴接口。

## 本轮行为

ENFORCE 有执行合同时，原请求的一个只读目标失败，不再只能让模型盲目重复失败调用。服务端分类失败，保留已有成功证明，并计算失败目标及所有传递依赖；如果还有独立的原目标，可以调整本轮剩余执行范围。

例如 g1 成功、g2 失败、g3 依赖 g2、g4 独立：保留 g1，阻断 g2/g3，只允许继续 g4。g4 成功也不会让整项任务成为 COMPLETED，最终为 LIMIT_REACHED / PARTIAL_PLAN，说明仍有失败或受阻目标。模型选回 g2/g3 时直接 PLAN_BLOCKED，不会再次调用工具。

本轮重规划指原合同内的剩余目标调整，不是模型自由生成新 DAG。不能新增/替换目标、工具、伙伴、订单号、时间窗口、绑定声明或写权限；原依赖和参数锁定继续校验。最多两次调整，仍使用同一总时间、模型循环和工具调用预算，调整不新建任务或续租。已有成功目标不重放。

## 失败分类

AgentReplanPolicy 返回服务端决定：

- RETRY_SAME_CALL：运行时已经批准的内置只读瞬时故障，相同参数最多再试一次。它不计为计划调整，仍受原重复计数、迭代和时间预算限制。
- CONTINUE_INDEPENDENT：非可重试失败还有不受影响的原只读目标，保留成功、阻断失败及传递依赖，调整剩余范围。
- REQUEST_INPUT：工具参数需要用户明确修正，或不完整证据没有独立目标可继续，TASK_INPUT_REQUIRED 后停止。
- REVIEW_REQUIRED：未知外部效果、非内置只读工具失败、结构化 ACCESS_DENIED 或异常链中的 SecurityException，TOOL_REVIEW_REQUIRED 后停止，不自动重放或继续其他目标。
- STOP：没有可继续目标，维持 INSUFFICIENT_EVIDENCE，不能将失败解释为空结果或成功。
- LIMIT：第三次失败需要再调整时，以 REPLAN_LIMIT 停止；剩余独立目标不会在无限调整中继续执行。

ToolFailurePolicy 增加服务端异常分类：SecurityException→ACCESS_DENIED，IllegalArgumentException→INVALID_TOOL_ARGUMENTS；其他使用已有超时/瞬时/一般工具失败类型。不会从任意异常文字猜测可重试权限。SUCCESS/EMPTY 仍可满足查询，businessStatus=UNKNOWN 不代表 OMS 成功。

REQUEST_INPUT 当前提示用户补充完整条件重新发起，不新增持久化 WAITING_INPUT 状态或把任意下一句自动绑定回失败目标。模型不能自己修正合同参数；原 P2 的待补槽位流程保留。

## 执行与记录

AgentRuntimeService 在任务本地维护失败与禁用目标集合。每次工具结果先经过 safeOutcome 和原服务端重试许可计算，再调用 AgentReplanPolicy。失败闭包阻断传递依赖，成功证明及 verifiedOutcomes 保留；模型请求须通过 IntentExecutionContract 的新增禁用目标守卫。

计划调整通过 AGENT_REPLAN 资源提示词传达剩余允许/禁用目标，登记在 PromptCatalog；它不增加一个预算之外的规划模型请求。模型仍在原 ReAct 循环中选择下一步，忽略调整或过早结束时按现有纠偏/预算限制停止，不保证模型一定执行完所有独立目标。

AgentTelemetry 新增可选 replans，字段为 revision、iteration、失败 goalId、结果 reason，以及 retainedGoals/disabledGoals/eligibleGoals。列表为不可变快照，空值不序列化，四/五参数构造器保留，旧 JSON CAS 兼容。取消时保留已经发生的调整历史。

P6 事件日志从新 revision 生成 PLAN_REVISED，状态 REPLANNED，与消息同事务提交；重复快照和取消不会重复生成同次调整事件。字段仅为元数据，不存提示词、工具参数、异常正文或模型推理。

## 显式续跑

原合同检查点不因本轮调整而改写。P3 显式只读续跑恢复原合同，复用已完成的独立证明，只执行仍缺成功证明的目标；新执行不继承前代任务的禁用集合或调整次数。新预算仍受原15分钟根任务期限和最多3次显式续跑约束，不是自动重放。

未知写效果和草稿继续受原只读恢复白名单限制；本轮没有扩大恢复权限。权限异常的失败步骤也不会变为成功证明，重新读取仍须通过原工具授权。

## 前端

执行面板显示“本轮计划调整（N / 2）”、当时保留/阻断/可继续的目标，并明确独立目标成功不等于整项完成。时间线识别 PLAN_REVISED / REPLANNED 为计划调整，不显示为任务成功。停止原因新增部分完成、阻断、调整上限、需要输入和人工核对的业务说明。

使用真实 React 组件与仅本地的模拟数据检查1440、1920、390px视口，无页面横向溢出。模拟页和临时服务已清理，浏览器视口恢复；移动截图 `/tmp/ai-edi-agent-p9-mobile.png` 仅为模拟验证。

## 验证与边界

相关后端 **203项全部通过**，日志 `/tmp/ai-edi-agent-p9-final.log`。新增 AgentReplanTest 八项，覆盖传递依赖、独立目标、禁止重放、成功证明保留、两次调整上限、预算不重置、瞬时重试与调整区分、权限/未知效果/输入修正/草稿拒绝；新增调整事件去重及取消保留用例、部分计划后显式续跑的真实持久化集成用例。原六种 ToolOutcome 和 PARTIAL 依赖测试更新为明确的输入/核对停止分类，仍验证失败不解锁依赖。

前端 **49文件/172项测试**以及build/lint/typecheck通过，新增两项组件测试。日志 `/tmp/ai-edi-agent-p9-frontend-tests.log`、`/tmp/ai-edi-agent-p9-build.log`、`/tmp/ai-edi-agent-p9-lint.log`、`/tmp/ai-edi-agent-p9-typecheck.log`。`git diff --check` 通过。

OFF 无合同路径保留原循环和重复调用防护，没有开放自由重规划。尚未实现动态 DAG、替换工具/参数的审批、写幂等/补偿、自动恢复 RUNNING 任务或全局资源配额；未做真实模型评测、MySQL 多节点故障演练或部署。

## 学习顺序

先读 AgentReplanPolicy 的分类和失败闭包，再看 AgentRuntimeService 的结果后处理、IntentExecutionContract 的 PlanBlocked；随后看 AgentTelemetry.Replan / AgentTrace、AgentTaskEventJournal 的去重，最后看八项运行时测试和显式续跑集成用例。

下一阶段建议 P10：为事件、证据、检查点和用量记录设计保留/清理策略，以及全局积压和并发容量治理。

P10 已交付待执行容量与保守清理基础，范围、配置及后续归档边界见 [P10 实施记录](agent-runtime-p10-capacity-retention-implementation.md)。
