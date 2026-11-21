# Agent 下一阶段：多轮任务状态与结构化工具结果

日期：2026-10-13。承接意图识别 P1 与企业运行时基础增强。本轮实现于工作区，未部署，未改变真实模型、伙伴或意图开关配置；新多轮策略仅在 ENFORCE 生效，默认仍为 OFF。多模型注册与业务选模方案留待后续实施。

后续已经实现显式只读续跑和事务认领，见 [可靠恢复 P3](agent-runtime-p3-recovery-implementation.md)。以下功能边界与验证数字保留为 P2 当轮记录。

## 已实现的交互

- “创建850工作流草稿”缺少伙伴时先澄清；下一轮“伙伴编码是 B”以 SUPPLY_SLOT 补充同一目标。
- “诊断一个订单”缺少单号时先澄清；下一轮“订单号是 000123”保留前导零并执行完整单号查询。
- 订单列表有后续数据时，“下一页”按原伙伴、状态、时间范围查询下一页；识别阶段不调用模型，实际执行仍受 ReAct 预算控制。没有上次成功查询、查询过期或已到最后一页时不调用订单工具。
- “改为所有伙伴已同步订单”以 CHANGE_FILTER 修改显式条件，保留未修改的时间条件，并从第 1 页重新查询。ALL 始终覆盖会话选择的伙伴。
- 伙伴草稿可补充或纠正本轮明确字段。程序合并原草稿字段，生成带 parentPlanId 的新草稿，并用 CAS 将旧版本标为 SUPERSEDED。旧版本不能再确认保存；新版本仍需核对并确认。
- 已有草稿伙伴编码可以从缺失状态补齐；已有非空伙伴编码的修改需要独立新草稿，不跨伙伴混合字段。
- “不做了”“取消待补任务”“取消当前任务”直接结束待补状态，不保存、删除或应用草稿。运行中任务仍使用原有停止执行按钮。
- NEW_TASK 不继承上次条件。任务切换领域、失败、停止、执行中断后，旧查询不能被隐式接续。

只有明确 SUPPLY_SLOT、CORRECT_SLOT、CHANGE_FILTER 才能合并槽位，且类型必须与待补目标相符。模型看到受限 TASK_STATE，仅输出当前消息的字段与 CURRENT_USER 原文证据；服务器生成 TASK_STATE 来源证据，不接受模型伪造的历史来源。缺少对应字段的证据会被拒绝。未指定伙伴与安全默认时间不覆盖已继承的明确条件。

## 状态与持久化

ConversationTaskState 是已持久化 MESSAGE、intent、execution.steps.outcome 和 PLAN 的有界投影，不是另一份可以与消息状态冲突的可变状态表。只有上一轮 COMPLETED 消息可以成为来源，执行中的中间步骤不会成为新任务的完成证明。消息终态沿用既有数据库 CAS，取消后的晚到响应不能重建可续接状态。

查询状态保留 15 分钟，待补订单号/工作流伙伴与伙伴草稿保留 30 分钟，以来源消息创建时间计算。无法使用的 SUPPLY_SLOT/CORRECT_SLOT 回复最多向前查找 5 个澄清轮次，仅保留待补任务或伙伴草稿，不延长原 TTL，不回退恢复旧查询。会话历史读取仍受现有 50 条记录限额约束。

服务重启后可以重新投影已完成的待补任务；正在执行的任务仍被标记中断，不自动重放工具。待处理消息与用户请求在入队时绑定，执行时使用该请求；选择上一轮来源也限制在当前任务开始之前，避免晚到线程读取后续任务条件。

查询工具结构化结果中的 window 是 ENFORCE 分页的已提交窗口，包含 partner/status/start/end/minutes/period/page。下一页把 start/end 锁定为 queryStart/queryEnd 工具参数，即使兼容路径 ORDER_QUERY 记录后来变化也不会漂移。ORDER_QUERY 继续供旧路径使用，但 ENFORCE 不凭它判断是否可续接。

固定时间窗口不等于数据库结果快照：窗口内订单状态或数量仍可能变化。本轮没有增加 MVCC 游标或快照分页。

新增只读 API：`GET /api/admin/ai/conversations/{id}/task-state`。沿用会话校验和管理接口鉴权；意图 OFF 时返回空投影。没有新 DDL，旧消息/步骤/草稿缺少新增可选字段时仍可读取。

## 结构化结果与目标验收

AgentRuntimeService.Result 保留 text、planId、references、terminal 以及兼容旧构造函数，新增 ToolOutcome。执行步骤增加可选 outcome：

- SUCCESS：工具获得结果或准备了草稿。
- EMPTY：查询正常结束但没有命中，是合法结果，不触发无意义重试。
- PARTIAL：查询或证据不完整，不能证明当前合同目标已完成。
- ERROR：工具失败。
- TIMEOUT：内置只读调用超时。
- UNKNOWN_EFFECT：外部工具超时等导致操作结果未知，不能据此自动重复操作。

businessStatus 独立表达业务结果。当前订单工具返回 UNKNOWN：本方 HTTP 状态、查到了订单或日志，都不能直接证明 OMS 最终成功。伙伴列表返回 NOT_APPLICABLE；草稿返回 DRAFT_ONLY，表示尚未保存配置。

errorCode、retryable、data 提供错误、重试资格和有界机器可读元数据。retryable 由服务器再次核验工具白名单、瞬时错误类型、剩余次数与预算；仅内置只读 ERROR/TIMEOUT 的允许错误最多重试一次。草稿与外部 MCP 不自动重试。工具自称 retryable 不扩大权限。

只有 SUCCESS/EMPTY 能满足意图合同目标并解锁依赖。PARTIAL/ERROR/TIMEOUT/UNKNOWN_EFFECT 不进入已完成目标集合；模型若提前 final，收到一次证据不足纠正，再次提前结束则返回 LIMIT_REACHED / INSUFFICIENT_EVIDENCE，并保留实际已取得内容。terminal 草稿标记同样不能绕过结果状态。

单号工具候选超过 100、日志未配置/查询失败/链路部分失败、日志被截断或超过工具展示的 10 条时返回 PARTIAL。日志无命中但正常查询结束可以返回 SUCCESS，businessStatus 仍为 UNKNOWN，不据此声称同步成功。没有候选且查询完整返回 EMPTY。

结构化 data 最多 8192 个序列化字符；超出限额降为 PARTIAL，不截断成非法 JSON。递归脱敏保留 JSON 类型和语义空值；空 partner/status 分别表示全部伙伴/不筛选状态，不能替换为日志展示占位文字。观察压缩保留 outcome，工具结果正文仍按既有证据归档机制处理。旧文本工具执行器的兼容结果按技术成功处理，下游业务结果仍为 UNKNOWN。

## 前端与阅读路径

AI 对话从真实 task-state API 展示待补任务、当前查询页码与“下一页”入口；点击只填入输入框，仍由用户发送。过期或执行中的状态不提供续接按钮。草稿卡片随任务更新重新读取状态，旧版本被替代后停止提供保存入口。

执行面板区分空结果、部分证据、失败、超时、未知效果与下游业务结果未知，兼容旧步骤无 outcome 的消息。

推荐按以下源码顺序阅读：

1. `EdiAgentService.send/respond/runAgent/taskState`：请求绑定、状态来源与合同入口。
2. `ConversationTaskProjector` 与 `ConversationTaskState`：投影、TTL、待补目标与草稿校验。
3. `IntentRecognitionService → IntentSlotNormalizer → IntentContinuationPolicy → IntentRouteService`：当前原文校验、受控合并、分页窗口锁定与工具路由。
4. `ToolOutcome → AgentRuntimeService.run`：状态验收、依赖门控、重试限制与观察脱敏。
5. `AgentMultiTurnTest` 与 `AgentEnterpriseRuntimeTest`：真实 H2 持久化、mock 模型的跨轮次与结果验收用例。

## 边界与后续

本轮支持单一目标的待补/纠正/查询续接和伙伴草稿更新；复合只读目标仍沿用已有静态 DAG，同一轮多个待补目标不进入多轮投影。工作流草稿的字段修改、任意页跳转、绝对历史区间、多状态查询、外部 MCP 意图路由、动态 fan-out、自动重规划尚未实现。

仍无跨实例执行 lease/fencing、跨记录事务、自动 resume 或自动回滚。草稿版本替代会先写新记录再 CAS 旧记录；普通竞争失败会条件删除未发布的新记录。进程在两次写入之间退出可能留下未被消息引用的草稿，需人工核对；没有自动再次应用配置。TTL 使状态失效，不删除审计消息、证据或账本；全局保留清理另行设计。

验收使用 H2、mock 模型和模拟结果，不调用真实模型或真实伙伴接口，也不等同于真实模型意图准确率评测。

## 验证记录

- 最终 Agent 定向 Java 回归：144 项通过，0 失败/0 错误，覆盖多轮补充与纠正、服务重建、会话隔离、默认条件不覆盖继承值、时间窗口冻结、筛选重置、过期、取消、草稿替代及应用竞争、结构化状态验收与依赖阻断、数据脱敏和旧协议读取。
- 完整 Java 协议回归：app 模块 732 项，699 通过、32 跳过，唯一既有失败为 `DatabaseConfigurationSecurityTest.devDatabasePasswordRequiresExplicitInjection`；0 错误，其余模块成功。开发数据库配置与 HEAD 一致，未打印或修改凭据，也未禁用该检查。
- 前端全量 47 个测试文件、154 项测试通过；build、lint、typecheck 通过。覆盖真实接口轮询终态、任务提示、分页按钮、状态到期隐藏、草稿提示及结果状态展示。
- 界面保留既有1440/1920与移动断点和输入区布局，新增提示使用自动换行、36px按钮；没有进行真实模型会话的浏览器联调。
- `git diff --check` 通过。代码未提交或部署，没有修改真实 Agent 开关或模型/伙伴配置。
