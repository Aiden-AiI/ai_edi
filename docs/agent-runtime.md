# AI 对话 Agent 使用与开发说明

2026-10-14 模型预算修复：Agent 决策和意图识别均使用当前任务生效的模型角色配置中的上下文窗口和最大输出长度，不再对请求额外固定截成 2048 tokens。上下文预检与实际请求使用相同输出预算；供应商若仍返回 `finish_reason=length`，明确报告本次配置的 token 上限，不解析截断内容或触发工具。单次输出上限不等于实际消耗 token，真实用量仍以供应商回报为准。

2026-10-14 P22 增强：Step/Attempt 状态采用与任务事件相同的保留天数，按批迁入冷表；分页查询合并冷热记录并校验归档摘要，管理页可预览、执行和核验。详见 [P22 实施记录](architecture/agent-runtime-p22-state-archive-implementation.md)。

2026-10-14 P21 增强：MCP 连接首次创建、版本更新和八连接容量改为同库事务串行校验；工具发现结果在保存前复核最新连接版本，且目录记录使用独立键，避免与连接记录主键冲突。详见 [P21 实施记录](architecture/agent-runtime-p21-mcp-config-cas-implementation.md)。

2026-10-14 P20 增强：可选的只读任务自动恢复扫描，仅在服务中断、原合同仍有效且会话没有新消息时创建受事务认领的续跑子任务；默认关闭，不自动重放已开始的写操作。详见 [P20 实施记录](architecture/agent-runtime-p20-auto-readonly-resume-implementation.md)。

2026-10-14 P19 增强：任务事件提交时同步保存独立的脱敏 Step/Attempt 状态，新增所属会话下的有界游标查询；状态记录只供恢复检查与运维，不会触发工具重放。详见 [P19 实施记录](architecture/agent-runtime-p19-step-attempt-implementation.md)。

2026-10-13 P18 增强：模型角色配置扩展到活动分析（ACTIVITY）、异常剧本（INCIDENT）和映射草稿（MAPPING）。三类业务继续使用已授权的同一端点与密钥，角色只改变模型名及上下文/输出预算；活动分析和异常剧本仍受 Agnes 主机限制。详见 [P18 实施记录](architecture/agent-runtime-p18-business-model-roles-implementation.md)。

2026-10-13 P17 增强：长期记忆增加默认 5000 条的部署总量上限，不同 scope 的并发首次保存也由数据库全局 gate 串行校验。详见 [P17 实施记录](architecture/agent-runtime-p17-memory-global-limit-implementation.md)。

2026-10-13 P16 增强：长期记忆新增按 ID 游标的有界 TTL 清理，每分钟最多检查 100 条，校验范围与正文后 CAS 删除。详见 [P16 实施记录](architecture/agent-runtime-p16-memory-gc-implementation.md)。

2026-10-13 P15 增强：Agent 循环、意图模式、模型角色/价格设置改为首次原子插入与后续 JSON CAS，避免多实例覆盖。详见 [P15 实施记录](architecture/agent-runtime-p15-settings-cas-implementation.md)。

2026-10-13 P14 增强：长期记忆保存改用每范围数据库锁和精确行数检查，同键首次创建使用原子插入；跨实例争最后一个名额不再超额。详见 [P14 实施记录](architecture/agent-runtime-p14-memory-capacity-implementation.md)。

2026-10-13 P13 增强：READY→STARTED 时领取跨实例数据库执行名额；满额任务保持待执行，终态释放，过期名额由下一次领取清理。详见 [P13 实施记录](architecture/agent-runtime-p13-execution-capacity-implementation.md)。

2026-10-13 P12 增强：新归档记录写入内容和元数据的 SHA-256 指纹，冷表回读校验，新增只读批次分页核验；旧归档明确标为未核验。详见 [P12 实施记录](architecture/agent-runtime-p12-archive-integrity-implementation.md)。

2026-10-13 P11 增强：历史任务事件、工具证据和模型用量可按策略分批迁入冷表，原查询接口继续回读；新增容量统计、批次审计和设置页维护入口。迁移默认关闭，详见 [P11 实施记录](architecture/agent-runtime-p11-archive-implementation.md)。

2026-10-13 P10 增强：普通请求和显式续跑增加数据库串行接纳的 READY 容量限制，默认128条；超限回滚并返回503。新增默认关闭的分批清理，仅处理终态DONE派发与未被续跑认领的过期检查点，保护证据、事件和费用账本。详见 [P10 实施记录](architecture/agent-runtime-p10-capacity-retention-implementation.md)。

2026-10-13 P9 增强：有合同时允许最多两次剩余只读计划调整，保留成功证明、阻断失败及传递依赖，只继续不受影响的原目标。部分成功仍为未完成，权限/未知效果或需要补充条件时停止。事件及执行面板记录调整，详见 [P9 实施记录](architecture/agent-runtime-p9-replan-implementation.md)。


2026-10-13 P8 增强：ENFORCE 下可明确请求“查询最近订单，然后诊断唯一订单”。只接受一个列表查询和一个依赖诊断；完整唯一结果的单号/伙伴由结构化成功证明绑定，空/多/不完整结果停止并要求补单号。检查点和只读续跑保留绑定，详见 [P8 实施记录](architecture/agent-runtime-p8-input-binding-implementation.md)。


2026-10-13 P7 增强：对话 assistant 消息新增真实任务事件时间线，按需展开、每页50条游标分页；仅活动末页自动刷新，结束/关闭后停止。明确证据复用与重试许可，旧任务无事件显示空状态。详见 [P7 实施记录](architecture/agent-runtime-p7-timeline-implementation.md)。


2026-10-13 P6 增强：任务状态和步骤变化新增事务化事件日志，与消息更新一起提交。新增 `GET /conversations/{id}/messages/{messageId}/events?afterSequence=0&limit=50`，按任务有序分页；事件只记录生命周期、目标/工具/尝试、结果状态和证据 ID 等元数据，不保存正文或凭据。前端时间线尚未接入，详见 [P6 实施记录](architecture/agent-runtime-p6-events-implementation.md)。


2026-10-13 P5 增强：消息/租约与派发 outbox 同一事务提交。队列满或提交后进程退出时，尚未开始的 QUEUED/READY 任务可由启动或5秒定时扫描派发；消息 RUNNING 与派发 STARTED 原子更新，只有胜者开始执行。绑定原始用户消息/续跑检查点，已经开始的任务不自动重放。详见 [P5 实施记录](architecture/agent-runtime-p5-dispatch-implementation.md)。


2026-10-13 P4 增强：普通发送和只读续跑共用数据库会话租约，提交记录在同一事务落库；有效租约保护的任务不会被另一实例启动恢复误伤。租约期限为提交后10分钟（含排队），不做心跳续租。过期或取消的旧任务不能继续发布消息、保存草稿或更新查询窗口；已发出的外部请求仍不保证撤回。实现、验证及学习顺序见 [P4 实施记录](architecture/agent-runtime-p4-lease-implementation.md)。


## 打开与配置

项目根目录执行 `bash scripts/dev.sh`（macOS启动器会自动查找JDK 17），前后端一起启动在 http://127.0.0.1:8091 。前端或后端源码更新后执行 `bash scripts/dev.sh restart` 重新构建并启动。已手动或在 IDEA 启动同项目时不要重复启动；运行设置和 MCP 配置保存后直接对新任务生效。

1. 打开 **AI 配置 → 模型服务**，配置并测试现有 OpenAI-compatible 模型接口。Agent 使用此处保存的模型；建议上下文预算至少 32768 tokens。
2. 打开 **AI 配置 → Agent 工具 → Agent 运行设置**。默认循环 8 次、工具调用 8 次、总耗时 180 秒；可分别设置 1–20 次、1–20 次、10–300 秒。
3. 打开 **AI 对话**，直接描述任务，如“查询最近一小时订单，再说明失败原因”。消息下方的 **执行过程** 可查看当前轮次、工具次数、耗时、决策说明和工具参数/结果。处理中可点击 **停止执行**。

“你能做什么？”等单独的能力介绍问题根据当前已开放工具直接生成说明，记录1轮、0次工具调用，不查询伙伴/订单，也不请求大模型。其他普通解释和闲聊由模型直接答复；工具仅在当前任务需要实际数据时调用。当前问题与历史对话在模型上下文中分开标记，历史只用于指代与查询条件。

### 意图识别首期（2026-10-12）

**AI 配置 → Agent 工具 → 意图识别** 新增独立开关，默认关闭（OFF）。ENFORCE 对新任务先做结构化意图识别，再锁定允许工具、伙伴范围、完整订单号、时间条件和草稿字段。使用当前已经配置的模型，不新增供应商或凭据。识别最多调用模型2次（首次和一次格式修复），超时1–10秒，计入同一任务总时间，不重新获得执行超时预算。纯能力介绍和问候不请求模型。

当前支持单轮伙伴查询、850订单按接收时间窗口/完整单号查询、按单号诊断、伙伴草稿和850工作流草稿，以及无工具知识解释。明确“全部伙伴”覆盖会话伙伴选择；单号保留前导零。查询没有相关成功工具证据时不能标为完成。伙伴字段不全仍可生成缺项草稿，确认保存接口与业务启用边界保持原有行为。

后续 P2 已开放待补订单号/工作流伙伴、多轮纠正、查询下一页与筛选修改、伙伴草稿补充，支持内置只读目标的依赖顺序。外部MCP语义路由、多个草稿或不支持能力的部分执行仍未开放。日期具体区间、多状态筛选和非850报文不转换成近一小时/单状态/850查询。识别失败不自动切回全工具执行器。

消息新增可选 `intent`，执行面板显示目标及识别请求次数；旧消息缺字段仍正常显示。澄清和不支持能力是COMPLETED终态，轮询停止；模型失败或超时使用ERROR/TIMEOUT。意图决策在执行前乐观保存，并随最终消息保留；取消后的晚到响应不能覆盖终态。已完成消息中的结构化结果可以投影为受控多轮状态。

设置接口：GET/PUT `/api/admin/ai/agent/intent/settings`，请求含 `revision`、`mode`（OFF/ENFORCE）和 `timeoutMs`（1000–10000）。默认 `{revision:0,mode:"OFF",timeoutMs:10000}`。设置沿用管理接口鉴权和 `edi_ai_record`，不新增表。SHADOW在线双跑因缺少隔离资源尚未开放；本期提供离线用例和mock回归，不宣称已测得真实模型准确率。

详细范围、验证及待办见 [意图识别首期实施记录](architecture/agent-intent-recognition-p1-implementation.md)，后续设计见 [意图识别方案](architecture/agent-intent-recognition-design.md)。

### 多轮任务与结构化结果（2026-10-13）

ENFORCE 下，“创建850工作流草稿”缺少伙伴时，可下一轮回复“伙伴编码是 B”；“诊断订单”缺少单号时，可回复完整单号。有更多查询数据时输入“下一页”，沿用已完成查询的伙伴/状态与固定时间窗口；筛选修改从第1页重新查询。查询状态保留15分钟，待补目标与伙伴草稿保留30分钟。“不做了”结束待补任务，新任务不会继承旧条件。

伙伴草稿可继续补充明确字段，产生关联父版本的新草稿；旧版本标记已替代并禁止保存。新草稿仍通过确认保存入口处理，聊天不会自动应用或启用配置。已有伙伴编码的更换需要独立草稿。对话下方提示从真实 `GET /conversations/{id}/task-state` 读取，按钮只填入输入框，过期或执行中隐藏。

执行步骤新增可选 outcome，区分正常结果、空结果、部分证据、错误、超时及外部操作结果未知。EMPTY可以完成查询；PARTIAL等不能证明合同目标成功，也不能解锁后续依赖。订单 businessStatus=UNKNOWN 表示OMS最终结果未确认，不根据HTTP结果推断成功。旧工具结果/步骤兼容读取。

重启可恢复已完成的待补状态，正在执行的任务仍显示中断，需要人工核对，不自动重放。完整合并规则、TTL、草稿竞争处理与实现边界见 [P2 实施记录](architecture/agent-runtime-p2-implementation.md)。

任务完成、失败或停止后，前端停止每秒刷新消息，并固定最终耗时；再次发送消息后恢复刷新。切回可见页面仍会读取一次最新状态。

每一轮是一次模型决策：选择工具或生成最终答复。工具执行后结果进入下一轮上下文，因此“1次工具 + 最终答复”通常需要2轮。循环和工具预算分别计算；达到上限、总超时或重复相同调用会停止并保留已取得的结果。停止不会撤回已经发送到外部服务的请求。

执行过程展示简明的操作目的和真实调用记录，不请求、不保存、不展示供应商的 `reasoning_content`、完整思维链或其他内部推理字段。

## 企业运行时基础完善（2026-10-12）

### 显式只读续跑（2026-10-13）

ENFORCE 下，具有可信检查点的失败、超时、达到上限或已停止任务，可点击“继续只读任务”。系统保持原目标与时间窗口，复用已提交成功步骤的原有证据，执行剩余目标；只有答复失败时可“继续整理答复”。执行面板标记“复用证据”，新任务计数与费用仅统计新调用。复用结果代表原查询时的事实，需要当前状态时应明确新查询。

续跑仅开放伙伴列表和订单查询三种内置只读工具，不能重放草稿、外部MCP或写操作。原任务资格15分钟，每个根任务最多续跑3次，子任务不延长资格；每次明确操作按当前设置分配新预算。认领与新消息/检查点在同一数据库事务中写入，同一来源只会创建一个子任务。服务重启仍不自动执行，需要人工点击续跑；没有检查点的旧任务保持原有行为。

GET/POST `/api/admin/ai/conversations/{id}/messages/{messageId}/resume` 分别查询资格/创建续跑任务。详细故障边界、测试与源码阅读顺序见 [可靠恢复 P3](architecture/agent-runtime-p3-recovery-implementation.md)。

完整执行链路、skills、记忆、context、成本、恢复、仓库检索及dsh/OpenCode/Claude Code/Codex对比见 [企业Agent设计与实现说明](architecture/enterprise-agent-runtime-design.md)。此说明明确区分已接入源码和后续设计，尚未自动续跑或构建代码索引。

执行面板新增可选telemetry：目标依赖与状态、每次模型实际usage、估算费用和上下文预算。未返回usage或无对应费率时显示未知；UTF-8字节预算不是实际token。只读瞬时故障最多额外重试一次，草稿和外部MCP不自动重试。任务中断保留证据与成功目标，不重放操作。

管理API新增GET/PUT `/api/admin/ai/agent/model-policy`，配置七种可选角色及每百万token价格；角色继承既有接口/凭据，不会自动开通另一供应商。Agent任务内冻结配置。GET/PUT `/agent/memory`及版本条件DELETE提供人工确认、带来源/TTL、GLOBAL或伙伴范围的参考记忆，最多50条/范围、部署总量默认5000条，检索最多6条/6000字节。记忆不授予工具权限；目前这两项提供API，尚无管理表单。

GET `/api/admin/ai/conversations/{id}/messages/{messageId}/model-usage`读取独立用量账本；GET同路径 `/evidence/{evidenceId}?offset=0&limit=3500`回读有界脱敏证据。接口检查所属会话/assistant消息，沿用共享管理访问控制；尚未实现多租户资源IAM。记录复用edi_ai_record的AGENT_MODEL_POLICY、AI_MODEL_USAGE、AGENT_MEMORY和AGENT_EVIDENCE，不增加DDL。证据/账本的定期保留清理尚待实现。

## 接入网页搜索、网页阅读等外部 MCP

外部工具需要实际可用的 MCP 服务端点。本功能没有内置搜索引擎账号，也不会通过模型知识伪造实时网页搜索。

在 **AI 配置 → Agent 工具 → 外部 MCP 服务**：

1. 点击 **新增 MCP 服务**，填写服务名称和完整 MCP 端点，例如 `https://你的服务/mcp`。本机开发服务可以使用 `http://127.0.0.1:端口/mcp`。
2. 选择认证方式和协议版本。标准服务一般使用 Bearer Token；无需认证时选择“无需认证”。本项目网关使用“网关 API Key”，完整端点如 `http://127.0.0.1:18091/api-gateway/edi_test/mcp`，协议选择 `2024-11-05`。端点不填写查询参数或密码，凭据单独填写并加密保存。
3. 先 **保存 MCP 服务**，再点击 **读取已保存服务的工具**。工具列表来自真实 `tools/list`，支持分页。
4. 检查工具用途和参数，勾选你确认的搜索/阅读等查询工具，勾选 **启用已选择的工具**，再次保存。服务器明确声明 `readOnlyHint:false` 的工具不会开放。缺少该声明时仍需人工确认是否只读。
5. 在 AI 对话提出需要该工具的请求，例如“查询网页中关于 AS2 MDN 的说明并给出来源”。调用时显示 `mcp__服务标识__工具名`，返回结果将参与下一轮决策。

可连接最多8个服务，每个最多开放30个工具；Agent 的总工具定义上限100项。新发现的工具不会自动开放。修改端点或认证方式后需重新填写凭据、读取工具清单并选择工具。凭据仅用于连接所配置服务，不出现在模型上下文、API配置返回值或执行记录中。支持普通文本和结构化工具结果；外部网页和工具描述作为数据处理，不能改变系统指令。

当前实现支持 Streamable HTTP 的 JSON/SSE POST 响应、有会话或无会话服务、协议协商和会话结束。不支持启动本地 stdio 进程、旧版独立 `/sse` 端点、OAuth交互登录、服务端 sampling/elicitation 或断线恢复。现有 **MCP 网关连接** 保留，用于订单查询中的日志证据；通用外部服务管理独立配置。

## EDI 工具与业务边界

内置 `list_partners`、`search_orders`、`search_order`、`prepare_partner`、`prepare_workflow`。订单查询沿用接收时间、分页、HTTP结果和OMS证据规则，未命中日志不会被认为成功。模型只可调用注册工具，不能指定SQL、后端地址、任意函数或自动应用配置。

内置工具定义集中在 `EdiAgentToolCatalog`，标明只读或仅生成草稿；执行分支未明确实现的工具会拒绝执行。`get_order_status` 的只读结果增加 `findingCount`、有界 `findings` 和 `findingsTruncated`，根据已读取的850/855/856发送状态、MDN与997结果列出需关注事项。查询成功与业务异常分开表示；未生成855或856本身不推断为逾期，结果不明时也不会触发自动重发。

伙伴和850工作流工具仅产生草稿；草稿产生后停止循环，等待用户检查并确认保存，配置仍保持停用。循环不提供订单推送、启用、删除等写工具。普通回复可以直接生成最终答复；需要实时网页信息但未配置外部查询工具时会说明无法查询。

## 实现结构

- `AgentRuntimeService`：有界 ReAct 执行器，模型返回结构化 `tool` / `final` JSON。兼容已有 Chat Completions 接口，无需依赖模型原生 function-calling。负责循环、工具次数、总超时、重复调用拦截、结果回传、上下文预算和过程记录。
- `EdiAgentService`：会话/消息、内置工具、业务草稿、任务队列和取消。最多2个并行会话，队列16项；同一会话只允许一个执行中任务。工具工作池2项并发，等待也受总预算控制。
- `ExternalMcpService`：工具发现、显式白名单、认证、参数核心类型/必填/枚举/范围检查、HTTP JSON/SSE响应和有界网络请求。当前参数校验覆盖常用内联JSON Schema，未解析的 `$ref` 会被拒绝；不宣称完整JSON Schema实现。
- `AgentRuntimeController`：`/api/admin/ai/agent/settings`、`/agent/tools`、`/mcp/servers`、`/mcp/servers/{id}/tools`、`/mcp/servers/{id}/discover`、`/conversations/{id}/messages/{messageId}/cancel`。
- `AgentExecutionPanel`：实际执行轨迹。现有消息接口增加可选 `execution` 字段，旧消息仍可读取；运行记录、设置和MCP配置保存在原MySQL的 `edi_ai_record`，不需要新建表。重启中断的任务显示失败，不自动重放工具或写配置。

工具结果先脱敏：即时轨迹和模型观察约4096字符，独立证据归档最多32768字符，消息用量面板仅放240字符预览。旧观察超出上下文预算时仅压缩正文，保留参数/状态/证据ID及最新结果；当前任务可调用read_task_evidence按位置回读，定义和最新结果仍过大时明确报错。归档本身超长仍截断，不代表保存了无限原始日志。

设计参考用户提供的《深入理解 AI Agent：设计原理与工程实践》中的 ReAct、上下文轨迹与工具工程章节，以及《Hello-Agents》中的 ReActAgent / max_steps 和 MCP 章节。HTTP交互核对 [MCP传输规范](https://modelcontextprotocol.io/specification/2025-06-18/basic/transports) 与 [工具规范](https://modelcontextprotocol.io/specification/2025-06-18/server/tools)。文档中的样例不是系统执行权限。

## 验证

前端：`cd frontend/ai-edi-frontend && npm run build && npm run lint && npm run typecheck && npm run test --workspace web`。

后端使用 JDK 17：`mvn -pl ai-edi-app -am test -DskipFrontend=true`。在禁止动态附加测试代理的环境中，可将本地 Byte Buddy agent 的路径通过 `-DargLine=-javaagent:/你的路径/byte-buddy-agent.jar` 传给测试 JVM。

新增测试使用本地 H2、mock 模型和模拟MCP响应，覆盖结果反馈、预算、重复调用、参数检查、工具失败后修正、取消、重启恢复、草稿确认边界、脱敏、stateless MCP、JSON/SSE和工具白名单。外部网页服务的实际可用性取决于所配置服务及其权限，需在配置后进行实际联调。

## 持久化分层

Agent 记录通过领域 `IAiRecordRepository` 接口访问，SQL 位于基础设施 `AiRecordMapper`。重启/超时恢复由应用 `AiTaskRecoveryService` 调用领域 `AiTaskRecoveryPolicy`，支持分批遍历和原始 JSON 乐观更新。完整边界及回归约束见 [持久化分层规范](persistence-layering.md)。
