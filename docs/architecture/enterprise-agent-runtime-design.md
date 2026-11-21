# AI_EDI 企业级 Agent：真实链路、运行时完善与后续设计

日期：2026-10-12。本文逐项回答项目真实性的4组问题和从0到1的8组问题，并记录本次代码改动。**“已实现”指工作区源码与测试，未部署；“设计”指尚未实现的后续能力。** 意图开关保持默认OFF，没有修改本地模型配置，没有调用真实模型或生产伙伴接口。

2026-10-13 已继续实现多轮任务状态与结构化工具结果，具体源码、验证与边界见 [P2 实施记录](agent-runtime-p2-implementation.md)。本轮未实施多模型注册方案。

后续已实现显式只读续跑、合同检查点、成功证据复用与事务认领，见 [恢复 P3](agent-runtime-p3-recovery-implementation.md)。后续 [租约 P4](agent-runtime-p4-lease-implementation.md) 已加入数据库会话互斥、短事务本地写入隔离和租约感知恢复；[派发 P5](agent-runtime-p5-dispatch-implementation.md) 已加入尚未开始任务的持久化派发；RUNNING 任务自动续跑仍待实现。[事件 P6](agent-runtime-p6-events-implementation.md) 已补齐任务/步骤状态事件与查询接口。

2026-10-13 [P10 容量与安全清理基础](agent-runtime-p10-capacity-retention-implementation.md) 已加入跨实例 READY 接纳上限、超限事务回滚，以及默认关闭的终态派发/过期检查点清理。证据、事件、费用账本和已认领祖先继续保留；全局执行并发与完整归档治理尚未实现。

[P11 历史记录分批归档](agent-runtime-p11-archive-implementation.md) 已提供事件、证据和模型用量的事务化冷表迁移、透明回读、容量统计、批次追溯及管理入口；冷表仍在同一数据库，最终生命周期仍待实施。

[P12 归档完整性核验](agent-runtime-p12-archive-integrity-implementation.md) 为新归档记录在同一事务保存 SHA-256 指纹，回读时检测损坏，管理页支持按批分页核验；旧记录保持可读但标为未核验，同库摘要不提供防管理员篡改保证。

[P13 跨实例执行名额](agent-runtime-p13-execution-capacity-implementation.md) 在 READY→STARTED 的事务中领取统一数据库名额，满额保持 READY，终态释放，过期名额由后续领取清理；它不保证外部模型请求的物理并发上限。

[P14 长期记忆跨实例容量](agent-runtime-p14-memory-capacity-implementation.md) 通过每范围数据库 gate、精确行数检查和原子首次插入，使同库多实例保存不超出 50 条上限，也不覆盖并发创建的同键内容；范围仍不是租户级权限。

[P15 管理配置 CAS](agent-runtime-p15-settings-cas-implementation.md) 已使 Agent 循环、意图模式、角色与计价设置在同库多实例竞争时仅一方写入；[P16 长期记忆 TTL 清理](agent-runtime-p16-memory-gc-implementation.md) 增加有界跨 scope 扫描与 CAS 删除。

[P17 长期记忆部署总量](agent-runtime-p17-memory-global-limit-implementation.md) 加入默认 5000 条的同库全局上限；它仍不提供 tenant 级额度或资源授权。

[P18 业务模型角色](agent-runtime-p18-business-model-roles-implementation.md) 将 ACTIVITY、INCIDENT、MAPPING 纳入原有同端点角色策略，调用时限定角色作用域；没有增加跨供应商凭据注册或自动故障切换。

[P19 步骤与尝试状态](agent-runtime-p19-step-attempt-implementation.md) 让任务事件与独立 Step/Attempt 元数据同事务提交，并提供按会话归属的分页查询；没有改变已开始任务不自动重放的安全边界。

[P20 可选只读自动续跑](agent-runtime-p20-auto-readonly-resume-implementation.md) 按游标发现中断候选，复用现有合同与成功证明验证，在没有新会话消息时由同一事务认领续跑；默认关闭。

[P21 MCP 连接配置原子化](agent-runtime-p21-mcp-config-cas-implementation.md) 为配置数量、首次创建和版本更新增加跨实例数据库锁与 CAS；工具发现提交前重新验证连接版本。

[P22 Step/Attempt 状态归档](agent-runtime-p22-state-archive-implementation.md) 将两类状态纳入事件保留策略，支持分批迁入冷表、完整性核验和分页冷热回读。

项目内的 `EdiAgentService` 是EDI业务助手。它与正在修改本仓库的Codex编程助手是两个系统；本项目目前没有任意文件读写、Shell、代码生成器或全仓库索引。不能用Codex的能力来证明AI_EDI已经具备同样能力。

## 1. 本次实际完善了什么

在已完成的P1意图识别之上，本次加入以下基础能力：

- 只读目标依赖校验与计划状态：目标必须等前置目标成功，未满足依赖的选工具决策不会触发实际调用。
- 模型角色配置：INTENT、EXECUTION_SIMPLE、EXECUTION_COMPLEX、ANSWER，以及 P18 的 ACTIVITY、INCIDENT、MAPPING；未配置角色时沿用现有模型、接口与凭据。
- 供应商实际usage解析与独立用量账本：记录请求模型、返回模型、输入/输出、缓存读/写、推理token、耗时、状态和价格版本。缺失项显示未知，价格缺失不显示0元。
- 上下文压缩：保留当前请求、合同、工具定义、观察元数据与最新结果，只压缩旧观察正文。通过任务内只读工具和管理API回读脱敏证据。
- 三个按意图加载的业务skill：订单证据、伙伴草稿、850工作流草稿。
- 人工确认的长期参考记忆：GLOBAL/伙伴范围、意图标签、来源、TTL、版本更新与删除、保存及检索限额。
- 有限重试：仅内置只读工具的特定瞬时故障可原参数重试一次；不重试草稿、外部MCP或授权/校验失败。
- 中断可见性：重启或取消保留已有计划、证据与用量，将执行中的目标标记为INTERRUPTED。
- 前端执行面板展示实际用量、估算费用、计划状态与上下文预算口径。模型角色与记忆目前提供后端API，尚无专用管理表单。

仍未实现：动态结果驱动的任务展开、自动重规划、服务重启自动续跑、多租户资源授权、代码向量/AST/调用图索引、长期记忆自动整合、全局账本保留策略、硬金额预算、真实模型准确率评测。单目标多轮与工具结果验收已按 P2 记录接入，其余下文设计不能当作已交付功能。

## 2. 用户请求到答复的完整执行链路

```mermaid
flowchart TD
    U[用户请求 / 会话伙伴选择] --> A[管理接口访问检查]
    A --> Q[消息持久化 / 有界任务队列]
    Q --> B[任务总预算与模型策略快照]
    B --> I{意图模式}
    I -->|OFF| O[现有 ReAct / 最近对话与工具]
    I -->|ENFORCE| R[纯问候与能力规则 / 其余调用识别模型]
    R --> N[严格JSON / 槽位来源 / 范围归一化]
    N --> C[服务器能力路由 / 锁定合同 / 依赖检查]
    C -->|缺信息或能力未开放| X[澄清或限制说明]
    C -->|可执行| P[计划 / 相关skill / 人工参考记忆 / 模型角色]
    P --> L[模型选择 tool 或 final]
    O --> L
    L -->|tool| V[工具白名单 / Schema / 合同 / 依赖 / 预算]
    V --> T[执行工具 / 结果脱敏 / 证据归档]
    T --> S[更新目标状态与消息进度]
    S --> H[上下文组装 / 旧结果压缩 / 证据回读]
    H --> L
    L -->|final| E[查询目标是否都有成功工具证据]
    E -->|缺证据| L
    E -->|满足或停止| F[CAS终态 / 回复 / 用量与费用]
    X --> F
```

代码入口是 `EdiAgentController → EdiAgentService.send/respond/runAgent`。同一会话仅一个执行中任务，任务工作池2项并行、队列16；工具工作池2项并行、队列8。默认8轮模型决策、8次工具调用、180秒；设置上限20轮、20次、300秒。识别和格式修复共用总时间，不在每个step重新开始180秒。

ENFORCE下：

1. **识别需求**：`IntentRecognitionService` 输出业务目标、对话行为、槽位和原文证据。纯问候、能力介绍走严格规则，零模型请求；其余最多一次识别加一次JSON格式修复。识别预算1–10秒。
2. **把文本变成可信条件**：`IntentSlotNormalizer` 验证完整单号、伙伴范围、受支持时间、状态及草稿字段。明确全部伙伴覆盖会话选择；单号保留前导零；缺少关键字段澄清。旧聊天文本不自动改变锁定参数。
3. **生成执行合同**：`IntentRouteService` 根据服务器真实工具清单映射目标，生成允许工具及参数。模型不能自行加入SQL、地址或未注册操作。
4. **编译轻量计划**：目标ID、依赖、工具、状态、尝试次数进入计划。执行器选择下一项，但服务器执行前校验其依赖；这是同一执行器内的子任务，并没有创建多个subagent。
5. **何时调用模型**：意图识别、每轮选择工具或最终答复需要模型。规则答复、参数验证、依赖调度、工具执行、记账和确定性压缩不需要模型。一个查询常见是“识别1次＋选工具1次＋最终答复1次”，不是一次用户消息就一次API调用。
6. **何时调用工具**：模型返回tool动作后，通过合同、Schema、预算检查才调用。工具结果进入下一轮；草稿成功后DRAFT_READY直接终止，交给原有确认入口。
7. **何时能说成功**：查询目标至少要有该目标对应的成功工具证据。模型提前final只允许一次纠正，再缺证据返回INSUFFICIENT_EVIDENCE。零条结果是查询成功，不代表存在订单；工具执行成功也不等于订单业务成功。

OFF继续使用既有全工具ReAct和最近12条已完成消息；本次usage、压缩、证据与有限重试也适用于这条运行时路径。ENFORCE提供严格合同和受控单目标多轮继承，不路由外部MCP。默认OFF不会自动开启新策略。

## 3. 怎么判断简单/复杂，怎么拆任务与排先后

当前代码采用可解释的规则：多个可执行目标、存在依赖，或ORDER_DIAGNOSE，选择EXECUTION_COMPLEX；单个普通业务查询/草稿选择EXECUTION_SIMPLE；纯模型知识解释选择ANSWER。这只是角色路由，不是模型质量已验证的结论。请求长短、模型自报置信度不能代替复杂度判断。

例如“先查PO-001，再查PO-002”生成g1和g2，g2.dependsOn=[g1]。模型先选PO-002时返回BLOCKED观察，不执行工具；最多允许两次这种选择纠正。g1成功后g2才能执行。互不依赖的多个查询目前仍逐项执行，不并行。

当前最多5个业务目标；拒绝重复ID、未知依赖和环。参数必须在当前请求中有来源，不能将“查询后找到的全部订单”提前伪造成单号。草稿与多个目标的组合仍澄清。尚未支持“查询失败订单 → 从结果展开N个诊断任务”的动态fan-out。

后续复杂任务规划器建议输出以下结构，仍交由程序审核：

```json
{
  "planVersion": 1,
  "steps": [
    {"id":"s1","goal":"查询伙伴A最近60分钟异常850","dependsOn":[],
     "capability":"order.search","effect":"PURE_READ","acceptance":"返回有范围、分页和完整性标识的结果"},
    {"id":"s2","goal":"诊断s1的异常订单","dependsOn":["s1"],
     "capability":"order.diagnose","inputBinding":{"orderIds":"s1.result.orderIds"},
     "effect":"NETWORK_READ","acceptance":"每单给出HTTP、OMS证据和未确定项"}
  ]
}
```

这段协议是设计，现有工具结果仍以有界文本为主，未实现inputBinding。落地时需要JSON类型的Result、工具版本、结果引用、最大展开数量、分页完整性、每step预算、取消传播；执行前校验绑定来源和资源权限。planVersion及旧计划保留，重规划不能删除已经发生的副作用。

企业级成功判定应分三层：工具调用技术成功、目标验收成功、整体任务完成。HTTP 200只能证明响应成功；OMS返回拒绝就是业务失败；日志查不到是UNKNOWN。先用业务程序的确定性验收器，模型只帮助解释证据。当前运行时SUCCEEDED主要表示工具成功且证据已归档，尚未提供全通用目标验收DSL。

## 4. 模型如何选择

`AgentModelPolicyService` 的七个可选角色默认均继承既有模型。管理员可为角色设置model/contextTokens/maxOutputTokens，**仍使用原来的endpoint、认证、temperature/topP和超时**。不能只填别家模型名就完成跨供应商路由。Agent任务内基础模型与角色/价格配置冻结；管理员改配置对下一个任务生效。

业务选择建议按验收数据定：

- INTENT：先用成本低、中文槽位与JSON稳定的模型；比较完整单号保持率、范围误放大率、JSON失败率和澄清质量。
- EXECUTION_SIMPLE：低延迟模型配确定性合同；检验工具/参数准确率，而非只看聊天能力。
- EXECUTION_COMPLEX：在诊断证据冲突、多目标依赖时使用推理能力更强的模型；比较任务成功率与单任务总费用。
- ANSWER：没有实时业务查询的解释使用经济模型；不允许解释模型凭空填业务结果。

最终ReAct答复使用该执行循环已选角色，并未单独切换ANSWER做第二次总结。P18 已让活动分析、异常剧本和映射草稿分别选择 ACTIVITY、INCIDENT、MAPPING；未配置时仍继承基础模型。自动模型升级/降级与失败跨供应商fallback没有实现。

后续若引入多供应商ModelGateway，应按业务数据出域限制、JSON/tool能力、真实context/output上限、延迟、费用共同筛选；失败时重新获取用户/企业授权范围内的路由，禁止静默把订单证据发给新供应商。用离线冻结评测集先筛，再做低比例线上对照。本次24条意图种子和mock测试不能证明某一真实模型更优。

## 5. Skill怎么设计

项目运行时skill是class path下的三个审核文件，由 `AgentSkillCatalog` 根据已接受的业务意图按需加载，每个最多8KB：

- `agent-skills/order-evidence.md`：HTTP与OMS证据区别、无日志不等于成功、查询范围/分页、压缩后的证据回读。
- `partner-draft.md`：缺项保留、字段类型、不要猜测凭据、草稿需人工核对。
- `workflow-draft.md`：限定850接收模板、已有伙伴、生成草稿不启用或应用。

skill提供过程知识，工具提供可执行能力，权限由程序授予。加载skill不会新增工具、放宽合同或绕过确认。它也不等同于开发环境 `.agents/skills` 中供Codex使用的技能。

后续每项skill应有id/version/owner、适用意图、前置条件、输入输出、正反例、证据规则和回归用例。执行记录写入skill版本/hash；禁止运行时从任意远端下载并执行skill脚本。需要脚本的skill在专门沙箱中执行，使用工具相同的效果分类和权限检查。skill增长时先按能力检索小目录，再加载本任务需要的正文。

## 6. 长短期记忆怎么区分、存什么、如何控制增长

**短期记忆**是任务与会话的工作状态：当前请求、锁定槽位、依赖计划、已完成step、观察、证据引用和取消/预算。这些可以持久化到数据库用于审计，但“存在数据库”不自动等于长期语义记忆。ENFORCE已从已完成任务投影待补/查询/伙伴草稿状态，按明确对话行为合并当前槽位；OFF读取最近对话，仍不能保证可靠的多轮状态管理。

**长期记忆**是跨任务仍有效且可核验的少量业务指导。本次新增人工维护版本：Entry包含scope、key、适用意图、content、source、verifiedAt、expiresAt、revision；保存必须confirmed=true。GLOBAL用于本部署共用指导，PARTNER:A用于已锁定伙伴A的指导。

适合保存：已确认的伙伴术语、稳定的排障规则、字段解释及来源。权威的AS2配置、工作流定义仍在原业务档案，不复制成另一份可冲突的记忆。拒绝保存已识别凭据；不要存整段聊天、整个日志、推理过程、未经确认的推测、待发送动作，或“以后查询到异常就自动重推”这种权限变更。

当前增长控制：每范围最多50条、正文800字符、来源512字符、TTL 1小时至1年；相同key更新而非追加。检索按意图及明确伙伴范围筛选，最多6条、序列化UTF-8合计6000字节；作为不可信参考数据，不改变合同或实时事实。过期项在读取该scope时被排除并用版本条件删除。更新与删除有CAS保护。

边界：P14 已把单个 scope 的 50 条限额改为同库跨实例原子检查，首次创建也采用 insert-if-absent。P17 加入部署总量上限，但仍没有全租户额度；P16 会主动扫描未访问 scope 的过期记录，旧版本超额且被最新 50 条遮住的过期记录可能在轮到清理前导致保守拒绝新增。没有向量召回、重要性评分、自动合并或长期记忆管理 UI；scope 是检索隔离，不是多租户 IAM。管理端仍是共享部署管理权限。

后续 MemoryService 仍需 tenant/user/partner ACL、来源可信度与冲突规则、删除/更正审计。P14 已补单范围容量事务配额，P16 已补有界过期 GC。自动抽取先进入候选区，经过来源验证/人工确认再发布；以访问频率、稳定性、置信度、年龄筛选，归档旧版本而不是全量塞入 prompt。长期记忆与模型供应商的 KV prompt cache 是不同概念。

## 7. Context窗口、实际用量、压缩阈值与信息丢失

### 7.1 本项目实际数字

源码默认contextTokens=32768、maxOutputTokens=6000、timeoutMs=60000。本次只读取本地保存配置的非敏感字段：provider=Agnes、model=agnes-2.5-flash、contextTokens=524288、maxOutputTokens=65536、timeoutMs=60000。它表示本地配置值，不是已验证的供应商窗口，也不能证明正在部署的服务加载了该文件。

Agent识别和每轮ReAct请求output上限为min(角色配置上限,2048)。执行器单轮JSON还限制16000字符，最终答复脱敏后限制约4096字符。因此即使模型配置写65536，当前业务Agent也不是“一次写1000行代码”的工具。

实际输入/输出用量取供应商usage，逐调用记录；输出上限和配置窗口都不是已消费token。历史未存usage，不能事后凭字符长度算出真实账单。

### 7.2 当前已实现的预算与压缩

`AgentContextAssembler` 使用保守UTF-8字节口径，计数含system、当前请求/合同、工具定义、观察及提示说明；不是模型tokenizer：

```text
outputReserve = min(configuredOutput, 2048)
inputLimit = configuredWindow - outputReserve - 1024
trigger = floor(inputLimit × 0.80)
target  = floor(inputLimit × 0.60)
```

以本地配置计算：inputLimit=521216，trigger=416972，target=312729；以默认32768/每轮2048计算：29696、23756、17817。**这些是字节估计阈值，不能解释为实际token使用已达80%。** 1024预留封装开销；模型调用入口还做一次同口径检查。后续应接入供应商tokenizer/count API或经过实测校准的估计器。

超过trigger时，从旧观察开始用明确占位替换正文，保留observationId/tool/arguments/status；最新观察、system、当前请求、合同和工具定义不压缩。目标是降到target，压缩完仍超过inputLimit则明确报错。若100项工具导致无法加入证据回读工具，不压缩旧正文；超预算停止，避免生成不可兑现的回读提示。

### 7.3 压缩后重要信息怎么办

每次业务工具结果先脱敏，最多32768字符独立保存到AGENT_EVIDENCE；普通轨迹和即时模型观察约4096字符，消息telemetry只放240字符预览及证据ID。`read_task_evidence`只读当前任务归档，按observationId/offset/limit切片，每次最多3500字符，并计入工具与循环预算。任务结束后管理API仍可按所属会话/消息回读；不能通过换ID读其他会话。

这让模型在诊断细节丢出窗口时能够拿回原证据，而不是靠摘要猜测。但超过32768字符的源结果仍截断且标注；没有实现无限日志归档。重要原始业务数据应回到原有订单/日志查询接口读取，不能把短证据缓存当作唯一档案。

未来若引入LLM摘要，应固定保留目标、精确ID/时间、权限、已执行副作用、未解决问题、证据指针，结构化摘要后对照原文核验这些字段。压缩失真就回读源数据重建，关键值无法恢复则暂停并标UNKNOWN。阈值应通过峰值token、错误率、压缩后成功率和延迟评测调整；“80/60”是当前工程起点，不是各模型通用最佳值。

## 8. 成本与1000行代码token估算

### 8.1 计费公式与本次实现

一轮API请求的输入包括system、工具schema、上下文、当前提示及重传历史；多轮会重复计算输入，不能只数最后一条用户消息。设供应商报告输入I、缓存读R、缓存写W、输出O，未缓存输入U=I-R-W：

```text
cost = (U×P_input + R×P_cache_read + W×P_cache_write + O×P_output) / 1,000,000
conversationCost = Σ 全部识别、修复、执行、总结、重试请求费用
```

缓存写是输入分区，不是在全部输入费用上再加一次。推理token若已经在completion_tokens中就不能再叠加。[OpenAI缓存计费说明](https://developers.openai.com/api/docs/guides/prompt-caching)、[推理模型说明](https://developers.openai.com/api/docs/guides/reasoning)。

`ProviderUsage`读取Chat Completions prompt_tokens/completion_tokens、cached_tokens或DeepSeek prompt_cache_hit_tokens，以及可选cache_write_tokens/reasoning_tokens。非法数值或缺失字段保留null。没有实现Responses、Anthropic原生usage或所有代理私有字段转换；不同口径必须补adapter与样例测试。

`AgentModelPolicyService`按供应商**返回模型名**与配置价格精确匹配，使用BigDecimal，保存币种和priceVersion。缺少输入/输出/缓存读、无匹配价格，或不同写价但缺少写token时，费用未知；缓存写价恰等于普通输入价时可代数计价，写token仍保留未知。超时/取消可能已在供应商计费，但未收到usage，因此不能把未知当成免费。

独立AI_MODEL_USAGE记录与消息终态分开，取消后的已返回用量仍可记账。进度telemetry是某一时刻快照，最终核对用model-usage接口。账本持久化失败会记录日志，不会伪造统计；这是估算账本，不是金融级完整收费流水。没有实现硬费用预扣或金额达到上限自动停止。

### 8.2 百万token价格与一次对话例子

2026-10-12查询的OpenAI **Standard短上下文**标价，美元/百万token：gpt-6.1-sol普通输入2、缓存读0.10、缓存写2.50、输出10；gpt-6-luna为0.10/0.01/0.125/0.50。长上下文、Batch/Flex/Fast等有不同费率，不能混用。[官方价格](https://developers.openai.com/api/docs/pricing)。

以下是按前者价格的算术示例，不是AI_EDI实测，也不是Agnes价格：

- 4000未缓存输入＋1000输出，缓存写0：0.018美元。
- 1000未缓存输入＋3000缓存读＋1000输出：0.0123美元。
- 1000未缓存输入＋3000缓存写＋1000输出：0.0195美元。
- 多轮任务合计150000未缓存输入＋20000输出、缓存写0：0.50美元。

DeepSeek当前官方页面列出deepseek-flash高峰输入未命中0.30、缓存命中0.006、输出1.20美元/百万，非高峰减半；deepseek-v4-pro分别1.32/0.044/3.96，非高峰减半。这说明费率也可能随时段变化。[DeepSeek官方价格](https://api-docs.deepseek.com/quick_start/pricing/)。本次价格配置是每模型一组固定费率，尚未自动判断时段、长上下文档位、地区或服务层级，遇到这些条件必须标明采用的估算档位，并用供应商账单对账。

本地模型agnes-2.5-flash的代理合同价格未提供，不能由“flash”或别名推断底层模型/官方价。API token计费、ChatGPT/Claude订阅和第三方代理费用也不能互相替代。人民币换算需按实际结算汇率，不在本次写死。

### 8.3 写1000行代码到底多少token

行数不能精确换算token。用于容量规划的假设是每行45字符，则1000行约45000字符；不同语言、注释和tokenizer可能产生约1万至2万输出token，这只是粗估，必须用目标模型tokenizer验证。还要加读仓库、方案、工具schema、测试日志、重复上下文与修复输出。

假设一次编程请求25000输入＋15000输出，按上述Standard短上下文价格且无缓存写，约0.20美元；多轮反复测试可明显增加总量。当前EDI Agent的2048输出/4096字符答复边界无法完成这一交付；若需要代码生成，应增加独立编程worker，按文件patch保存产物，而不是让业务聊天一次输出长文件。

优化优先级是：缩小工具集合和任务上下文、减少无效循环、稳定system/skill前缀以利用供应商缓存、按验收数据选经济模型；其次才是换更大的窗口。是否命中KV缓存由供应商usage确认，本次没有为了拿到低价而假设命中。

## 9. 企业级Agent系统从0到1怎么拆

先保留Java模块化单体，沿现有domain/application/infrastructure分层抽出接口；不要为每个名词先建一个微服务：

1. **入口与身份**：Conversation API、tenant/user/partner资源授权、输入大小/速率/并发限制。
2. **任务控制面**：Task/Goal/Plan/Step状态机、版本、预算、人工确认、取消、持久化事件和恢复。
3. **模型网关**：角色路由、供应商adapter、结构化输出、窗口、超时、并发、usage/价格版本和数据出域。
4. **规划与调度**：意图、槽位、能力匹配、DAG验证、ready队列、验收、失败分类、重规划。
5. **工具网关**：注册、版本化schema、效果分类、资源权限、幂等键、超时、沙箱、真实结果。
6. **知识与上下文**：skills、长期参考记忆、业务检索/代码检索、上下文预算、压缩、证据引用。
7. **产物与审计**：草稿、差异、业务证据、执行轨迹、用量、可观测性、评测和保留策略。

只有worker需要水平扩容、编程任务需要强隔离、向量/AST索引需要独立资源时再拆进程。现有AiRecordMapper与Repository保持基础设施职责；本次新增记录复用edi_ai_record，不引入向量库/额外DDL。将来结构化task/step表和事务事件日志比不断扩大一个消息JSON更适合复杂恢复。

现有AdminAccessFilter对/api/admin/统一管理访问检查：配置token时需Bearer；未配置时仅允许无转发头的本机直连并检查Origin。它不是多用户OAuth/RBAC体系。新增API沿用这一边界，不能声称实现了企业租户级隔离。

## 10. Step失败、工具超时、retry和重新规划

当前单次工具等待上限min(30秒,总剩余预算)；模型请求上限min(模型超时,剩余预算)。超时取消future并记录真实失败；线程中断和远端取消不是事务回滚，远端已收到请求仍可能执行完。

本次只允许list_partners/search_orders/search_order出现SQLTransientException、HttpTimeoutException、SocketTimeoutException、ConnectException或TimeoutException等类型的瞬时故障时原参数重试一次，间隔100ms，总计最多两次，消耗原工具/循环/时间预算。工具连续重复成功、非瞬时失败、草稿和外部MCP都不自动重试；不根据含糊错误文本猜测可重试。

后续ToolOutcome建议包含SUCCESS/PARTIAL/EMPTY/RETRYABLE_ERROR/PERMANENT_ERROR/UNKNOWN_EFFECT、errorCode、retryAfter、artifacts、evidence和完整性标志。重试是同一个step/同一幂等键；重规划是新planVersion，不是重复调用。按失败类型处理：

- 参数/Schema错误：在锁定目标内修正；关键用户信息缺失则澄清。
- 临时网络/限流：受工具幂等性与剩余预算约束，指数退避＋抖动并尊重Retry-After。
- 权限或未开放能力：停止或等授权，不通过换工具绕过。
- 结果为空：扩大范围必须有用户依据，不能把伙伴A自动改全部伙伴。
- 证据不足/部分结果：追加相关只读证据或明确未完成，不把UNKNOWN写成成功。
- 前置假设失效：只重新规划未完成目标，保留成功step和副作用记录；限制重规划次数与金额。
- 写操作超时：先查实际业务结果，进入UNKNOWN_EFFECT核对；不要立即重放。

当前仅有格式修复、依赖选择纠正、一次缺证据纠正以及有限只读重试，没有通用自动重规划器。模型不能自主改已锁定目标或越权扩范围。

## 11. 服务执行一半挂了怎么恢复

当前：消息/计划/工具进度通过CAS保存，证据和用量独立记录。`AiTaskRecoveryService → AiTaskRecoveryPolicy`在重启或任务过期时将运行中消息ERROR，执行中目标INTERRUPTED，保留已成功目标、意图、证据和用量；配置保存中断需REVIEW_REQUIRED。没有自动重新调用模型或工具。取消也将运行目标标中断，晚到响应不能覆盖终态。

这是“恢复可核对的状态”，不是“断点自动续跑”。目前消息ID＋用户消息关联、绝对时间窗、原始合同、step输入绑定/结果等还不足以形成完整可重放checkpoint；仅有后台启动扫描不等于分布式可靠任务引擎。

后续自动resume必须落地：

1. 执行前持久化Task和Plan，冻结用户请求ID、绝对查询时间窗、允许能力、工具/skill版本、模型策略、预算与上下文证据引用。
2. worker领取task lease，使用fencing token与CAS防止旧worker回写；到期后只能一个新worker接管。
3. tool attempt先落库STARTED与幂等键，完成后在同一事务保存outcome、证据引用、step状态及outbox事件。
4. 恢复时SUCCESS复用且检查证据/资源是否过期；只读RUNNING可在新预算内重试；写RUNNING进入UNKNOWN_EFFECT，通过业务状态/幂等查询核对。
5. 重新验证当前身份、权限、工具版本、配置revision；被撤权或条件改变进入REVIEW_REQUIRED。
6. 显式resume产生新runId，保留原审计，原预算不静默无限延长；恢复后的模型使用已验证结构化checkpoint组装上下文。

查询与写端跨系统无法只靠本地事务做到exactly-once；应采用至少一次调度＋业务幂等/核对。对推送/发送/启用等不可撤销动作，批准应绑定具体参数hash、资源版本、操作者和有效期，恢复时校验批准是否仍有效。

## 12. 大型仓库如何构建当前任务需要的Code Context

本节是独立编程worker的设计，本次未安装向量库、AST parser或生成代码索引。

以“给AI_EDI增加实际用量统计”为例，先定位AiModelService的API解析，再查EdiAgentService、AgentRuntimeService、domain DTO、AiRecordMapper、前端services/ai.ts、AgentExecutionPanel及相关测试，而不是把全部订单/协议实现搬进prompt。

检索流水线建议：

1. **仓库地图**：模块、构建入口、路由、公开符号、关键配置、测试索引；索引repoId/commit/blobHash/语言/路径/权限，不存凭据和构建产物。
2. **关键词/符号搜索**：完整类名、订单错误码、路由、字段名用rg/BM25精确召回。它对罕见标识符通常比只做向量检索可靠。
3. **语义召回**：按AST类/方法分块，加入签名和邻接摘要，embedding用于“费用如何记录”这样的概念搜索；只取Top-K，不整库加载。
4. **融合与重排**：关键词和向量结果用RRF合并，再按路径/调用关系、任务相关性和近期diff重排；删除重复chunk。
5. **AST与类型**：JavaParser/语言服务或tree-sitter生成定义、引用、接口实现、参数/返回类型；tree-sitter语法树本身不等于完整类型解析。
6. **调用链扩展**：从入口沿调用图取有限1–2跳，同时看注入绑定、MyBatis XML、Spring路由/事件和测试。反射、代理及运行时分派存在不确定性，用配置和trace补证，不伪称完整静态调用图。
7. **任务上下文包**：当前任务、关键签名、必要方法正文、调用边、相关测试和失败日志；每chunk带path/行号/blobHash/证据原因，按真实token预算分配。
8. **增量与工作区一致性**：commit索引叠加未提交文件、删除标识和新增文件；读取前核对blob/hash，避免旧索引引用过时行号。
9. **执行中再检索**：模型发现缺实现再查；工具返回代码是数据，不能覆盖system权限。搜索/读取同样按用户可访问repo过滤。

向量库负责语义候选，AST负责结构，调用图负责关联，文本/测试与运行证据负责事实验证。大型窗口不能替代这套选择机制。评测包括符号召回率、任务所需证据覆盖、陈旧索引率、context token、完成率和泄露率。

## 13. 工具注册、Schema、只读/写入与高风险权限

当前Tool包含name/description/inputSchema/source，内置工具在EdiAgentService注册，外部MCP来自tools/list后人工白名单。`AgentToolSchema`检查常见内联JSON Schema的核心类型、必填、枚举与范围；拒绝未解析$ref，不是完整JSON Schema标准实现。模型调用的工具必须存在于本任务工具集，参数先过Schema再过业务校验。

现有内置：list_partners/search_orders是业务读取，search_order还读取HTTP/OMS日志证据，prepare_partner/prepare_workflow会持久化草稿但不应用业务配置。外部声明readOnlyHint:false不开放；缺少hint时需要管理员确认白名单，hint不是安全保证。ENFORCE暂时只允许内置业务工具及本次任务证据回读，不把外部声明直接当可信意图标签。

企业注册协议建议新增id/version/capabilities/effect/resourceScope/inputSchema/outputSchema/timeout/retryPolicy/idempotency/costLimit/dataEgress：

- PURE_READ：本地业务读取，仍按资源授权。
- NETWORK_READ：外部搜索/日志读取，控制出域字段、目标域名、限额和超时。
- DRAFT：产生可审查产物，需要区分草稿存储副作用和实际业务写入。
- WRITE：保存/更新配置，批准绑定参数与revision，并记录操作者。
- DESTRUCTIVE或EXTERNAL_SEND：删除/发送/重推/启用等，必须通过专门业务策略、明确确认及幂等核对。

高风险权限必须在工具网关和业务服务校验，不能靠提示词“请不要写”或意图模型输出readOnly。本项目Agent循环没有订单发送、重推、启用、删除或自动应用工具；既有草稿确认保存保留原审批路径。后续开放这类能力前补资源级RBAC、批准记录与审计，不能只在工具描述加一句确认。

## 14. dsh、OpenCode、Claude Code、Codex Harness的对比与使用

Harness承担模型外的循环、上下文、工具、权限、会话、产物和恢复。模型能力、模型权重是否开放与Harness许可证是三个不同问题。以下为官方资料核对，未在本项目安装运行，也没有做性能排行。

### DeepSeek Harness（dsh）

MIT，Cordis驱动的插件架构，模型adapter、工具、循环及会话日志等按插件组合，适合学习可替换运行时和事件钩子。官方示例 `npx @deepseek-ai/dsh web` 启动本地Web服务，默认127.0.0.1:3080；还有headless/SDK/ACP等profile。[仓库](https://github.com/deepseek-ai/deepseek-harness)、[架构](https://github.com/deepseek-ai/deepseek-harness/blob/master/docs/architecture.md)。

官方SAFETY明确其处于开发者预览、未完成安全审计，不应被视作生产就绪。企业引入须使用独立隔离worker和自身工具权限边界；不能把它的审批提示作为唯一隔离措施。[安全说明](https://github.com/deepseek-ai/deepseek-harness/blob/master/SAFETY.md)。可借鉴插件注册、追加会话事件与工具生命周期，不直接替换EDI业务策略。

### OpenCode

MIT的开放编程Agent，支持primary agent/subagent、按agent配置模型、工具权限和steps预算；权限支持allow/ask/deny，适合研究多模型与可配置编程工作流。安装后在repo运行`opencode`，先配置provider和模型，再按任务采用受限agent。[仓库](https://github.com/anomalyco/opencode)、[Agent配置](https://opencode.ai/docs/agents/)、[权限](https://opencode.ai/docs/permissions/)。

适合开发者工具或隔离编程worker，不因支持subagent就自动具备EDI任务恢复、OMS业务验收或企业资源权限。并行子agent应各自限额/上下文，只返回产物及证据，避免共享可写业务状态竞争。

### Claude Code

它是编程Harness产品，但不能因有公开GitHub仓库就称为MIT/Apache完整开源项目；官方仓库许可证是商业使用条款。适合使用其产品能力及公开文档/插件示例，不能按开源源码复用假设开展二次分发。[许可证](https://github.com/anthropics/claude-code/blob/main/LICENSE.md)。

官方说明的运行循环包含模型决策、工具观察、上下文管理；skill按需加载，subagent隔离上下文，压缩优先清理旧工具结果再总结。文件checkpoint不涵盖外部API副作用。安装配置后在仓库使用`claude`；memory机制应按其CLAUDE.md/自动记忆文档理解，不能把它与本项目人工业务记忆混用。[工作原理](https://code.claude.com/docs/en/how-claude-code-works)、[记忆](https://code.claude.com/docs/en/memory)。

### Codex

Codex CLI源码是Apache-2.0，本地编程Agent核心可研究；桌面产品、订阅和模型不是由此自动全部开源。CLI配置后在仓库运行`codex`，按官方配置使用沙箱与审批；自动化集成应使用对应官方接口并核对版本。[CLI仓库](https://github.com/openai/codex)、[CLI说明](https://developers.openai.com/codex/cli)、[权限与安全](https://developers.openai.com/codex/security/)。

对AI_EDI的取舍：业务Agent继续保留Java闭集工具、订单证据和草稿确认；借鉴这些Harness的任务事件、上下文回读、权限分层、按需skills。需要仓库理解/代码修改时新增独立编程worker和工作区沙箱，通过受限任务协议返回patch、测试和证据，不把Shell直接接进生产EDI业务循环。

## 15. 本次接口、落点和验收

### 管理API

全部前缀 `/api/admin/ai`，沿用AdminAccessFilter：

- GET/PUT `/agent/model-policy`：revision、profiles、prices。
- GET/PUT `/agent/memory`：按scope列出，显式confirmed保存；DELETE `/agent/memory/{key}?scope=GLOBAL&revision=1`。
- GET `/conversations/{id}/messages/{messageId}/model-usage`：所属assistant任务的独立账本。
- GET `/conversations/{id}/messages/{messageId}/evidence/{evidenceId}?offset=0&limit=3500`：归属检查与有界证据切片。
- 原GET/PUT `/agent/intent/settings`保持OFF/ENFORCE及revision语义。

角色配置示例只调整现有已授权模型的角色预算，不虚构供应商价格；PUT前先GET读取实际revision：

```json
{"revision":0,"profiles":{"INTENT":{"model":"agnes-2.5-flash","contextTokens":32768,"maxOutputTokens":2048}},"prices":[]}
```

人工记忆示例仅演示协议，不代表这条规则已保存；revision=0用于新key：

```json
{"revision":0,"scope":"GLOBAL","key":"oms-evidence-rule","intents":["ORDER_DIAGNOSE"],"content":"HTTP成功与OMS业务接受应分别核对，日志缺失时保留未确定项。","source":"内部订单排障手册，经管理员核验","ttlHours":720,"confirmed":true}
```

P15 已为 profiles/价格、意图和循环设置补齐同库多实例首次插入与版本 CAS；P14 已为记忆首次创建和单范围容量补事务保护，P17 又补部署总量上限。仍没有 tenant 级总配额。价格配置不校验模型是否实际可用，也不会发起真实模型测试。

### 代码落点

- domain/ai/model：IntentDecision及AgentTelemetry；domain/ai/service：中断状态转换。
- app/as2/intent：识别、槽位、路由、合同与依赖。
- app/as2/runtime：AgentTrace、AgentModelPolicyService、ProviderUsage、AgentContextAssembler、ToolFailurePolicy、AgentSkillCatalog、AgentMemoryService。
- AiModelService：冻结模型策略、解析实际usage、估算与账本；AgentRuntimeService：依赖、重试、压缩及证据；EdiAgentService：接入与归属检查。
- IAiRecordRepository → AiRecordRepository → AiRecordMapper：参数化版本条件删除，SQL仍在基础设施层。
- frontend services/ai.ts及AgentExecutionPanel：可选telemetry兼容旧消息，并区分已报告tokens、字节估算和未知费用。

### 验证范围

测试使用H2、mock模型、注入的假HttpClient及本机模拟协议服务；没有调用真实模型、真实伙伴或外部Harness。新增覆盖目标依赖、有限重试、压缩关键条件、归档回读/归属、usage缺项、缓存分区计价、不重复计算推理tokens、策略快照、记忆范围/容量/TTL/CAS、中断进度保留与管理接口。

前端build/lint/typecheck及全部148项测试通过。后端最终定向回归102项通过；完整protocol结果见 [实施与验证记录](enterprise-agent-runtime-implementation.md)；原有DatabaseConfigurationSecurityTest.devDatabasePasswordRequiresExplicitInjection失败不能记成通过，也没有为让测试通过而修改环境密码或隐藏检查。意图真实模型评测、供应商usage兼容与实际价格需要后续在已授权测试环境验证。

## 16. 后续实施顺序与完成标准

1. **结构化结果与多轮状态**：ToolOutcome/ConversationTaskState、单目标槽位补充、分页和伙伴草稿更新已接入。接下来扩展多目标澄清和业务专属验收规则，保持会话隔离与明确保存入口。
2. **可靠恢复**：显式只读resume、合同/成功证明检查点与事务认领已实现。数据库会话租约及本地发布隔离已在P4实现。P5已加入QUEUED任务outbox派发。P6已加入事务化状态事件，P19 已补独立 Step/Attempt 元数据与分页查询，P20 已补默认关闭的中断只读自动续跑。P7已接入对话事件时间线。P8已加入“查询唯一订单→诊断”的闭集结构化输入绑定和证明恢复。P9已加入最多两次原合同内的剩余只读计划调整。P10–P13已加入READY容量、历史归档和跨实例执行名额；接下来增加通用绑定扩展与引用感知的最终生命周期治理，继续验证崩溃边界和未知写效果不自动重放。
3. **企业资源权限与配额**：tenant/user/partner RBAC、批准hash、跨节点CAS与原子容量、用量账本retention和供应商对账。
4. **动态规划**：有界fan-out、结构化验收、有限重规划及金额预算；用工具故障/证据缺失/计划失效案例证明有效。
5. **代码检索worker**：关键词＋向量＋AST＋调用图、commit增量和工作区overlay；先只读检索，验证证据覆盖后再加patch与测试。
6. **评测与发布**：补齐至少300条冻结真实业务意图用例，覆盖伙伴/单号/否定/范围/时间/复合/对话行为；真实模型离线评测后灰度开启ENFORCE。当前mock通过不是业务上线验收。

## 17. 参考资料与设计关系

[Hello-Agents](https://github.com/datawhalechina/hello-agents)提供ReAct、规划、记忆与上下文工程的教学实现；[AI Agents in Depth](https://bojieli.github.io/ai-agent-book/book/chapter1/)帮助划分模型决策与Harness工程职责。这里的具体类、状态、阈值、接口和企业恢复设计均为结合AI_EDI的工程方案，并不是两份资料原有实现。

本项目早期设计见 [意图识别方案](agent-intent-recognition-design.md)，历史P1范围与验证见 [P1实施记录](agent-intent-recognition-p1-implementation.md)，日常配置说明见 [Agent运行文档](../agent-runtime.md)。阅读时以本文“已实现/设计”标识及最新验证记录为准。
