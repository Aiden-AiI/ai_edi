# Agent 运行时 P8：结构化任务输入绑定

P7/P8 已提交并推送为 `4796f70`；后续 [P9 受控计划调整](agent-runtime-p9-replan-implementation.md) 已实现，下文保留 P8 阶段记录。

日期：2026-10-13。本文记录工作区实现，未部署、未调用真实模型或伙伴接口。承接 [P7 事件时间线](agent-runtime-p7-timeline-implementation.md)。P7 改动仍在工作区，本轮没有提交或推送。

## 可执行场景

ENFORCE 模式支持当前用户明确提出：“查询最近订单，然后诊断唯一订单”。识别器产生一个 ORDER_QUERY 和一个依赖它的 ORDER_DIAGNOSE；后者使用 orderFrom 来源目标 ID，不填写猜测的单号。

首期只允许这两个目标构成的链路。多来源选择、第一条/随机一条、每条订单、其他工具输出或额外目标不进入绑定执行；原有无绑定只读 DAG 保留。来源必须是列表查询，不能把伙伴列表或按单号查询包装成来源。

只有查询成功且完整结果为恰好一条，后续才从可信结构化结果提取完整订单号和伙伴。单号保留前导零；不从查询正文、URL、模型生成值、历史任务或长期记忆取参数。空结果、多条结果、缺字段、错误类型、被脱敏的身份值、分页不完整或伙伴范围不一致时，诊断工具不会调用，任务 LIMIT_REACHED、stopReason=INPUT_BINDING_UNAVAILABLE，提示提供完整单号重新发起。

## 合同与来源

新增 AgentInputBinding：sourceGoalId、sourceTool、sourcePointer、targetField、valueType。它是服务端生成的声明，模型只提出业务 orderFrom，不提交工具名、JSON 指针或表达式。

IntentRouteService 生成固定配对：

- `search_orders` 的 `/order/orderId` → `search_order.orderId`，STRING。
- 同一个来源的 `/order/partner` → `search_order.partner`，STRING。

仅接收这两个声明且来源一致，不支持任意路径、脚本、反射、模板求值或外部 MCP 输出。绑定的单号不能同时存在另一个静态单号；伙伴必须符合合同已接受范围和来源查询范围，不能利用绑定跨伙伴扩大授权。

IntentSlotNormalizer 要求 orderFrom 为已声明依赖目标 ID，必须有当前原文中的“诊断/排查唯一订单”依据，并有前置查询要求；识别否定查询/诊断的邻近表达，不能通过截短证据去掉“不要”而放行。目标不能额外覆盖来源的时间、状态或分页条件。来源引用存在、无循环与闭集能力仍由原验证流程检查。新增槽位规则同步进入 intent/system.md，实际模型识别准确率仍需后续真实评测。

有绑定的合同标记 `intent-v4-input-binding`；无绑定合同保留 `intent-v3-multi-turn`。Call 和 AgentTaskCheckpoint.Call 增加可选 bindings，空集合不序列化；保留旧三参数构造器，缺失字段读为空，避免旧 JSON 被无意义改写后导致 CAS 失败。

## 结构化输出和执行

search_orders 的 ToolOutcome.data 保留原 total/count/hasMore/window；仅当 total=1、当前页一条且页码1时增加 order 对象，字段为 orderId/partner。它不包含订单正文、访问凭据或任意对象集合。

AgentRuntimeService 在当前任务维护 verifiedOutcomes。只有满足目标的已完成结果才进入此映射，复用结果先经过原证明校验和 safeOutcome 处理。调用 contract.resolve 时，先验证依赖已成功，再按声明从映射解析值；模型省略参数可由服务端填入，模型提供冲突值则拒绝。最终解析参数仍通过当前工具 schema 后才执行。

绑定校验包括 SUCCESS（EMPTY不能供应单号）、total/count 的完整整数1、无后续页、页码1、窗口伙伴/状态一致，以及来源合同已冻结 start/end 时必须严格相等。身份字段必须为非空、长度不超过128的字符串，不能是脱敏占位符。字段类型不做隐式数字→字符串转换，也不执行任意索引选项。

不可用绑定是受控停止，不自动重新查询、更换伙伴或选择任意一条。工具预算、识别/执行时间预算、最大纠偏次数、只读重试和证据归档仍沿用现有机制。实际参数保存于工具步骤和证据，声明保存在原合同检查点，可对照来源目标、成功结果和实际调用进行核对。

## 续跑与兼容

检查点捕获和恢复保留 bindings。恢复校验按原 goal 路由重建声明，要求声明、静态参数及 policyVersion 与当前闭集规则相同。校验工具 schema 时只对未解析字段使用内部临时占位以检查字段类型；占位不进入执行参数。

祖先成功证明按依赖顺序恢复 outcome 映射，再重新求值并校验其已完成步骤/归档的实际参数。这样查询成功、诊断失败时可复用查询并只执行诊断；两步都成功但答复失败时可复用两步，新增工具调用为0。模型不重新填写绑定值，来源查询的固定时间窗口不改变。

如果来源证明已经确定空、多条或不满足绑定，resume 资格返回 INPUT_BINDING_UNAVAILABLE，避免用户反复续跑同一不可解析结果。前端执行原因和续跑禁用说明显示补充完整单号的业务提示。旧版无绑定合同仍走原静态参数和只读续跑规则。

## 同时修复的提交竞态

回归暴露出 P4 的窗口：前一任务消息已经提交终态，worker finally 再把租约 expiresAt 改为0；下一次 acquire 若已读到终态租约，其 CAS 可能被这次释放改变而误报 CONVERSATION_BUSY。

现在已提交的终态本身释放会话提交资格，finally 不再修改其租约文档。新任务按原终态检查直接推进 generation，旧 worker 不竞争新提交的 CAS。异常退出仍为活动状态时继续使用原释放逻辑；归属、取消和到期守卫保留。新增用例验证终态租约文档保持稳定、下一代成功认领。

## 验证

相关后端 **193项通过，零失败、零错误、零跳过**，日志 `/tmp/ai-edi-agent-p8-final.log`。新增7项绑定测试、1项租约竞态测试、3项续跑集成测试；覆盖依赖提前选择纠偏、绑定值防篡改、空/多/部分结果、错误类型/字段/范围/脱敏值、否定证据和来源验证、闭集路径、完整检查点和一/两步证明复用。包含原意图、多轮、事件、派发、模型用量、草稿、提示词及持久化架构回归。

前端49文件/170项测试通过，build、lint、typecheck通过。新增2项测试验证执行原因及不可解析来源禁止续跑；本轮首轮全量检查暴露既有归档下拉选项的异步时序问题，将立即 getByRole 改为等待实际出现的 findByRole 后，全量通过，未改变归档业务。日志 `/tmp/ai-edi-agent-p8-frontend-final.log`、`/tmp/ai-edi-agent-p8-build.log`、`/tmp/ai-edi-agent-p8-lint.log`、`/tmp/ai-edi-agent-p8-typecheck.log`，归档测试改动另通过单文件 ESLint。`git diff --check` 通过。

没有执行生产操作、MySQL 多节点故障演练或真实模型评测。尚未提供通用 inputBinding 编辑器、任意类型绑定、动态 fan-out、自动重规划或写工具结果绑定。

## 学习顺序

先读 AgentInputBinding 和 IntentSlotNormalizer 的 orderFrom 规则，再读 IntentRouteService 的固定声明、IntentExecutionContract.argumentsFor 的类型与范围校验；然后看 EdiAgentService 的唯一结果对象、AgentRuntimeService.verifiedOutcomes 和 AgentResumeService 的依赖证明恢复，最后运行 AgentInputBindingTest 与新增续跑用例。

下一阶段建议推进 P9 受控重规划：先明确失败类型、用户补充与重试/重规划边界，继续保留总预算和只读/写权限限制。
