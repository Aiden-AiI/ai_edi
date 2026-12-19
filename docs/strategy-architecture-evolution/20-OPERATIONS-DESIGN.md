# 20 · 从待办到核销，再到伙伴发布

[评审结论与实施次序](19-REFACTOR-REVIEW.md) · [控制台 UI 设计规范](24-CONSOLE-UI-DESIGN-SPEC.md) · [核心数据与命令契约](25-CORE-DATA-AND-COMMAND-CONTRACT.md) · [自定义业务对账](23-CUSTOM-RECONCILIATION.md) · [切换与回退](16-MIGRATION-REPLACEMENT-PLAN.md) · [交互原型](21-OPERATIONS-PROTOTYPE.html)

2026-12-20 修订 · 本稿定义目标行为。新增路由、字段和接口均为提案。旧 HTML 原型（[21](21-OPERATIONS-PROTOTYPE.html)、[22](22-CONSOLE-PREVIEW.html)）仅保留为历史参考，高保真视觉与导航口径以 [24](24-CONSOLE-UI-DESIGN-SPEC.md) 为准。

## 1. 控制台围绕当班人员的决定组织

运营第一屏必须默认落入「工作台（运营概览 / 我的待办）」（严禁默认进入 AI 对话，确保 `AI_OFF` 下首屏 100% 可用），直接回答三个问题：哪些单需要我处理？现在有何证据？我能做什么？实施工程师可直接切入接入进度，管理员从全局导航进入治理。收敛为 **4 个核心工作区 + 1 个全局独立 AI 助手入口**（详细视觉规范与响应断点见 [24](24-CONSOLE-UI-DESIGN-SPEC.md)）：

| 工作区 | 收敛后的子导航与主要动作 | 复用现有入口 |
|---|---|---|
| **工作台** | 运营概览、我的待办（含异常/审批/迟到回执/对账差异投影）、业务对账（跨单据 + 自定义 Diff 方案）、告警中心 | Monitoring、Exceptions、Alerts、Reconcile |
| **单据** | 报文监控、订单履约（850/855/856/810 与风控/SKU）、库存同步（846） | Messages、OrderSync、Confirmations、Shipments、Invoices、Inventory |
| **接入** | 交易伙伴、连接器、工作流、映射工坊 | Partners、Workflow、实施指南 |
| **治理** | 账号与权限、证书与安全、AI 配置、审计日志 | Governance、EdiSettings、AiSettings |
| **AI 助手（全局独立入口）** | 顶栏全局唤起、单据/异常详情旁上下文诊断抽屉、可展开完整 AI 工作台（智能对话 / 运营分析 / Agent 任务 / 知识库）；关闭 AI 时平滑隐藏/提示规则模式，不影响任何 EDI 业务 | AiWorkbench、IncidentAi、MappingAi |

旧 AI 设置两块面板共享工具搜索和授权展示，分别标明「本平台提供」与「本平台调用」。外部工具自称只读不构成授权。

### 配置和使用业务对账

「工作台 → 业务对账」分为概览、对账方案、执行记录、差异明细和历史报告。原跨单据规则继续检查 850、855、856、810、997 之间的关系。新增的[自定义对账方案](23-CUSTOM-RECONCILIATION.md)按授权账号和同一业务时间段，分别读取 EDI 数据库与目标系统的 Diff 查询接口，由 AI EDI 计算差异。

1. 实施人员选本地数据集、账号和时间字段，绑定外部只读连接器，配置查询参数、结果数组及分页终止条件。界面并排显示两侧样例，允许拖选联合主键、明细键和比较字段。
2. 试算页展示实际查询边界、两侧记录数、重复键和字段差异。离线试算使用样例。真实只读联调单独显示目标系统及授权范围。发布后可手动或按计划执行。
3. 运营从报告进入差异，查看两侧原值、标准化值、规则版本与证据时间。复查只查询，确认差异后可关联异常中心工单。告警订阅单独配置。人工确认交付仍走下文的核对命令。

### 选中一个待办

- 桌面端左侧队列，右侧先给出业务影响、阻塞环节、下一步，再显示按时间排列的证据。每行显示发生时间、对象、方向、事实和来源。展开时加载可读 X12、脱敏回执、映射差异。异常聚合不丢单笔尝试。
- 例：850 的「已向伙伴返回 MDN」「已发送 997」「OMS 未知」同时成立。856 的「已发出」「对端 MDN 超时」「收到迟到回执」也能共存。846 用批次、SKU 行数和库存跌幅定位，禁止伪造 PO。一个 PO 多次发货按子单分别展示数量、单位、币种和未核销余额。
- 超宽布局保留导航；中宽收起导航；窄屏列表与详情按层级前进后退，主操作紧随证据。复用 [design-system.css](../../frontend/ai-edi-frontend/apps/web/src/design-system.css) 的明暗令牌。蓝色表示选中，琥珀表示缺证，红色表示明确拒绝，绿色只用于已验证事实。颜色配文字，编号等宽，时区显式，焦点可见。
- 路由例 `#/exceptions?caseId=c7&attemptId=a9&view=mine`。刷新恢复同一尝试，有新事件提示刷新，不切换证据。后退恢复列表筛选、滚动和焦点。旧 `#/order-sync?partner=…&query=…` 继续有效；先补 [首页链接](../../frontend/ai-edi-frontend/apps/web/src/pages/Monitoring/MonitoringPage.tsx#L88) 的 query，支持稳定 jobId 后优先精确定位。新链接只含不透明 ID，不携带报文、令牌或客户资料。
- 无结果给出清除筛选。证据加载失败显示「暂时无法核对」，单独重试该来源。无权限或伙伴已切换时清空旧详情、缓存和未提交草稿，拒绝越权深链。缓存键包括登录态、环境、伙伴范围版本和对象。键盘可选中列表、打开证据、取消确认并回到原按钮。

## 2. 操作边界、七层独立事实与终态

鉴于现有 [OrderSyncResponsePolicy.java:24](../../ai-edi-app/src/main/java/com/yt/ai/as2/OrderSyncResponsePolicy.java#L24) 允许 `HTTP_STATUS` 模式仅凭 HTTP 2xx 判定接口调用成功，即便将 [SafeReplayService.java:247](../../ai-edi-app/src/main/java/com/yt/ai/ops/SafeReplayService.java#L247) 收紧为仅 `SYNCED` 白名单，仍不能将「OMS 接口投递受理」等同于「OMS 实际建单成功」。详情页长期保留 **7 层独立事实**，互不覆盖：

| 事实层 | 示例结果 | 边界约束 |
|---|---|---|
| 1. AS2 通信 | 已收到 850 / 已发送 856 | 仅代表传输层收发动作 |
| 2. MDN | 已返回 MDN / 收到迟到 MDN | 不代表语法或业务接受 |
| 3. X12 解析 | 解析与 IG 校验通过 | 保留原始段位与版本 |
| 4. 997 | 已发送 / 部分拒绝 | 挂功能组或 ST，不证明 OMS 建单 |
| 5. OMS 接口投递 | 接口已受理 / HTTP 超时 | HTTP 2xx 或 `SYNCED` 仅证明接口受理 |
| 6. OMS 实际建单 | 已核实入库 / 尚未确认 | 仅权威 OMS 查询、完整对账或充分人工依据可更新 |
| 7. 业务对账 | 一致 / 数量差异 / 等待补查 | 独立记录证据，不覆盖交付状态、不触发重投 |

| 事实 | 允许的下一步 | 不允许的推断 |
|---|---|---|
| 850 HTTP 超时，UNCONFIRMED | 查询授权 OMS 只读接口，或人工提供工单、系统流水等依据。未接入查询时只提供人工核查 | HTTP 超时、暂时查无、997 成功都不能说明 OMS 未建单 |
| 确认已接收 | 写核对记录，850 变为 SYNCED，同步标记 OMS 实际建单已核实。仅解决与本次推送直接相关且满足结案条件的问题 | 不补发，不关闭该 PO 的发票或发货异常 |
| 确认未接收 | 写核对记录，850 变为 ERROR。另行预览、授权手动重投 | 保存核对不入发送队列。证据不足继续保留原状态 |
| 856 等待 MDN、已超时或有迟到回执 | 查验签名、MIC、Original-Message-ID、身份和方向，追加证据后由授权人员核销 | 不重新发货，不把迟到算准时，不用 MDN 推断 997 接受 |
| 997 部分拒绝 | 按组和 ST 显示接受、拒绝与无法定位项，查看段位、IG 和版本，离线试算修复 | 不能把整批改成已接受或重发已成功子单 |
| 846 质量拦截 | 展示同口径基线、差异和阈值，授权复核具体批次与哈希 | 换文件、阈值或基线后，旧审批不适用。重放不能跳过质量校验 |
| 明确可恢复失败 | 区分无外发的离线重算、内部系统重投、伙伴重发。显示环境、目的方、数量、重复风险、版本与预计副作用 | 页面按钮、AI 建议和旧链接都不能越过当前服务端策略 |

沿用 [订单核对](../../frontend/ai-edi-frontend/apps/web/src/pages/OrderSync/OrderSyncPage.tsx#L939) 的依据长度及 [OrderResolution](../../ai-edi-types/src/main/java/com/yt/ai/types/enums/OrderResolution.java) 的状态映射。结果无默认值，确认前展示状态变化及外发次数。风险审批去掉预填理由。高风险命令不支持批量一键确认。重放沿用 [现有反馈](../../frontend/ai-edi-frontend/apps/web/src/pages/Exceptions/ExceptionsPage.tsx#L120)，区分受理、入队、投递及核销。服务端用成功状态白名单（仅 `SYNCED`）替代 [排除两个失败值](../../ai-edi-app/src/main/java/com/yt/ai/ops/SafeReplayService.java#L247)。

## 3. 一条读路径与一条命令路径

### 读模型（独立 `edi_ops_work_item` 投影表）

为避免跨 `edi_exception_case`、风控拦截、质量门禁、对账差异四表做实时 UNION 游标分页，同时不把正常审批强行塞进异常工单表，新增专用读模型表 `edi_ops_work_item` 与命令表 `edi_ops_command`（完整表结构与映射见 [25 §3](25-CORE-DATA-AND-COMMAND-CONTRACT.md)）：
- 业务表（`edi_850_job` 等）维护真实业务状态，`edi_exception_case` 管理异常工单，`edi_ops_work_item` 在源状态变更同事务内同步投影待办摘要（支持全量离线重建），`edi_ops_command` 持久化幂等键与命令结果。
- 沿用组织、伙伴和环境范围，服务端从认证上下文求交集。先批量取本页对象，再按去重键分批查关联，单批不超过 1000。禁止在行渲染、循环或集合回调里查库或调外部服务。大报文不随首屏加载。
- `GET /api/admin/ops/work-items?kind=…&cursor=…&limit=50` 只返回摘要、风险、截止时间、负责人、最后证据时间和不透明对象引用。`limit` 1–100，排序白名单。交互式队列采用稳定复合排序键 `(risk_rank, due_at, first_seen_at, work_item_id)` + **前端按 `work_item_id` 去重 + 变更提示条手动刷新**，防止状态实时变动导致跨页重复或跳行。
- `GET /api/admin/ops/work-items/{id}?attemptId=…` 返回版本、绑定的单据、尝试、七层独立事实与证据、数据截至时间、缺失来源、允许动作及禁止原因。某层不适用与缺证分开。原始下载另鉴权、短时票据、审计和限额。对无权资源统一隐藏存在性。
- 关联路径为传输消息 → 信封 → 功能组 → ST → 业务单 → 交付任务 → 尝试。拆单和合批用关联表，PO 仅用于查找。MDN 挂传输消息，997 挂组或 ST，OMS 回执挂尝试。协议标识匹配必须同时限定双方身份、方向、环境和有效窗口，多个候选进入待核对。保留前导零。
- 详情显示数据截至时间，所有变更命令永远在事务内重读源表最新状态与版本。

### 核对命令

建议新增 `POST /api/admin/ops/work-items/{id}/resolutions`。沿用响应信封。请求头传 `Idempotency-Key` 和 `If-Match`，请求体例：

```json
{"attemptId":"a9","outcome":"DELIVERED","evidenceRef":"ev17","reason":"已核对内部系统收单流水","confirmed":true}
```

1. trigger 校验枚举、长度、确认、登录、操作权限、伙伴归属及证据引用。只允许当前对象的受控证据或经脱敏的人工依据。禁止 URL 任意抓取。日志不记录正文或完整对象。
2. case 在短事务中按组织、命令类型、请求键原子占位，绑定操作者、对象、尝试和请求摘要。每次先授权。相同键同内容返回已保存结果，不受首次成功导致的版本变化影响；同键异内容冲突。不同键以业务对象版本和尝试条件更新，只有一次能成功。
3. domain 校验关联、当前状态和租约。版本过期返回 412，活动租约或状态不允许返回 409，未落库则整笔回滚。事务内同时写任务、人工尝试、审计和必要的事件。保留原始请求、缺失响应及超时事实。确认提交后才刷新队列。提交超时按原键查状态或重试，禁止换键再次操作。
4. 复用 [既有事务](../../ai-edi-infrastructure/src/main/java/com/yt/ai/infrastructure/adapter/repository/Order850Repository.java#L264) 的原子语义，迁至应用层公开用例时做事务代理集成测试。旧核对、批量推送、单笔推送、重放与 AI 入口共享策略。新接口上线前先让旧入口获得同等保护。
5. 真实重投另走预览和执行。服务端签发短时预览引用，绑定对象版本、目的方、内容摘要、操作者与环境。执行时重新鉴权并消费引用，写唯一投递意图和 Outbox，返回受理引用。失效或证据变化需重新预览；每次外发创建独立 Attempt。不能保证外部系统恰好一次处理。

## 4. 后端先修的三个失效场景

### 两个节点争抢同一回执

[997 任务](../../ai-edi-infrastructure/src/main/java/com/yt/ai/infrastructure/dao/X12ProtocolMapper.java#L51)已有过期转待核对；[MDN Outbox](../../ai-edi-infrastructure/src/main/java/com/yt/ai/infrastructure/dao/As2AsyncMdnMapper.java#L185)允许重领过期 SENDING。分开建模，避免把业务发送的重试策略直接套到回执上。

- 领取原子写 owner、递增 generation、租期和尝试。续约、释放、完成均校验主键、原状态、owner、generation 和数据库时钟下未过期租期。更新 0 行停止推进，迟到结果只追加证据。过期恢复器同样按旧代次及过期条件更新。
- 发送前持久化「可能已外发」并提交，网络调用在事务外。进程暂停后旧请求仍可能抵达对端，数据库条件只能阻止旧节点改写本地结果。未越过发送边界的任务可重新领，越过边界的业务消息和 997 失联转人工。仅伙伴约定允许且报文不可变时可重投同一份 MDN 回执，保持关联与原签名；否则待核对。相同 Message-ID 不同载荷隔离告警。
- 只有通过认证、验签和关联的迟到证据能参与核销。重复证据按来源和摘要去重，冲突证据升级人工。主动禁止超时后创建第二笔业务投递。

### 高峰对账漏单

[扫描和日报](../../ai-edi-app/src/main/java/com/yt/ai/ops/DocumentReconcileService.java#L156)受 500 条上限限制。[页面查询](../../ai-edi-infrastructure/src/main/java/com/yt/ai/infrastructure/dao/Order850Mapper.java#L285)按可变 updated_at 偏移分页，不能直接去掉上限反复调用。

- 增加专用扫描查询，按伙伴业务时区定义半开窗口，存 UTC 边界。以首次接收事实及稳定 jobId 为一行，建立范围、receivedAt、jobId 组合索引，按二元游标正序取下一批。历史关联不唯一先隔离，禁止仅靠 PO 猜测。
- 固定窗口结束时间，分批读取、关联、幂等写问题与检查点。任务唯一范围含组织、伙伴、窗口和规则版本。每批提交前校验租约，事务提交后才推进。迟到入库或关联更新由变更清单触发受影响窗口重算，定期复扫核对数量，保留报表修订版本。未完成标记「计算中」，不发布部分总数。
- 850 批量推送入口（[Order850Runtime.java:474](../../ai-edi-app/src/main/java/com/yt/ai/as2/Order850Runtime.java#L474)）、批量完成回读（[Order850Runtime.java:627](../../ai-edi-app/src/main/java/com/yt/ai/as2/Order850Runtime.java#L627)）以及批量更新（[Order850Repository.java:218](../../ai-edi-infrastructure/src/main/java/com/yt/ai/infrastructure/adapter/repository/Order850Repository.java#L218)）均存在逐条查/改库，统一改造为去重批查 + 保留事务与所有权校验的批改，与对账去截断（[DocumentReconcileService.java:156,262](../../ai-edi-app/src/main/java/com/yt/ai/ops/DocumentReconcileService.java#L156)）分别验证。

### 文件已上传而数据库提交失败

存储接口按流读写、限制大小、保存摘要。先上传不可变对象并校验，后在同一数据库事务写引用、收件记录和待办。失败孤儿经过宽限期和二次引用检查再清理。对象不可读时不确认成功。旧文件先清单校验、复制、影子读，再逐伙伴切换。回退前补齐新写对象，禁止简单切回空目录。票据、凭据、配置与归档分开治理。

## 5. 伙伴上线与映射变更

保留[现有四步向导](../../frontend/ai-edi-frontend/apps/web/src/pages/Partners/PartnerOnboardingWizard.tsx#L25)做通信接入。外层用可续办清单管理身份、连接、约定、回归、批准。证书、业务和实施可分工。测试发送有实际副作用，单列目标与确认。WAITING_MDN 仅表示等待，要求签名回执的约定必须验证通过。

- 发布单位是伙伴、方向、单据和环境的约定版本。草稿引用固定的 Schema、IG、映射、流水线版本和样例摘要。沿用 [SchemaRegistry](../../ai-edi-domain/src/main/java/com/yt/ai/domain/genericworkflow/SchemaRegistry.java) 精确版本查找。变更映射使相关回归与批准失效，变更证书使连接验证失效。跨环境不复制私钥、生产地址和审批。
- 工坊用源位置、目标字段、转换规则、样例差异四列。展示必填、精度、重复段基数、缺省值与时区。黄金样例含通过和拒绝路径。预览无网络、无真实控制号、无生产写入。大文件只取有界片段和差异统计。
- 发布用期望活动版本条件切换。并发发布一方冲突。回退只切换新交易，历史重算固定原版本。真实投递始终检查当前撤销、禁用、伙伴权限及出站目的地；旧凭据不可复活。新旧执行引擎按约定单选，影子任务无出站授权。

## 6. 可执行的验收剧本

| 场景 | 预期结果与证据 |
|---|---|
| 从首页选同号不同伙伴的订单，刷新、后退、撤销权限 | 选中同一授权任务，焦点回原行，撤权后无摘要、原文或缓存泄露 |
| 同一 850 两人核对，一人确认已收，另一人确认未收 | 一个成功，一个冲突；审计一笔，OMS 写请求零次。同键再提交返回原结果 |
| OMS 请求超时后进程崩溃，重启，迟到结果抵达 | 无自动重发，原尝试可查；证据更新使旧确认页失效 |
| 节点 A 过期，B 恢复，A 又完成；重复和冲突 MDN | A 不能覆盖；同证据不重复推进，冲突待查。不可安全重试的任务 B 不外发 |
| 0、500、501、1501 单，同时间戳、跨日、分页中断、事后补单 | 扫描和日报完整、唯一、可续跑；对照独立基准查询，迟到单出修订版 |
| 同一 PO 出现在两个账号，限定一个账号查询 EDI 与 OMS | 只匹配授权账号。双向列出单边记录，数量不同定位到商品行，不把另一账号的同号订单用于核销 |
| OMS 第 2 页超时，恢复后发现跨日建单 | 中断期间标记数据不完整，不产生缺单工单。补齐分页和跨窗证据后修订结果，不修改 850 推送状态、不补发 |
| v7 在途，v8 发布、撤销证书，再回退 | 老单沿用 v7 业务规则，撤销证书无法外发，新单读取当前活动版本 |
| 部分发货、分票和 997 部分拒绝 | 正确显示未履约数量和拒绝子单，其他单据状态不被批量覆盖 |
| 键盘操作、窄屏、暗色、空结果、接口超时、AI 关闭 | 可独立完成核对，不默认成功，不依赖模型或颜色判断 |

回执按时率按伙伴、方向及回执种类分别计算。分母为窗口内到期且约定要求回执的唯一对象，分子为截止前取得可验证回执的对象，另列拒绝数和迟到数。无样本显示「无到期项」。核对积压按未决对象计，年龄从首次进入待核对起算。接入耗时从资料齐备到首笔验证通过，区分内部处理与等待伙伴时间。


## 7. AI 模型供应商接入（2026-12-17 更新）

本节已落地到 [模型供应商面板](../../frontend/ai-edi-frontend/apps/web/src/pages/AiSettings/ModelProvidersPanel.tsx) 与 [模型服务](../../ai-edi-app/src/main/java/com/yt/ai/as2/AiModelService.java)。参考 T3 Code 的 [自定义兼容端点](https://github.com/pingdotgg/t3code/blob/94e0b5d754285e2e19571c5e0b57c68f94c1faba/docs/user/text-generation.md) 和 [连接实例标识](https://github.com/pingdotgg/t3code/blob/94e0b5d754285e2e19571c5e0b57c68f94c1faba/packages/contracts/src/providerInstance.ts)。

- **协议与实例分开**。本期仅支持 OpenAI 兼容 Chat Completions。DSH、WorkBuddy 转发和 Ollama 使用同一个入口，无品牌预设、固定端口或预填模型。基础地址、凭据、路径和目录按连接保存。以后仅在鉴权、请求或流式响应协议确实不兼容时增加适配器。
- **先配置再选模**。高级路径默认折叠。新连接有多个候选时主动勾选，已有连接刷新时预选已登记模型。导入首个模型或手动输入模型 ID 后可修改默认值。发现失败保留手动录入。变更地址、列表路径或密钥使发现结果失效。保存连接后再测试，角色绑定单独保存。
- **兼容存量**。新建连接生成独立 ID。存量 ID、加密凭据和角色绑定保持不变。历史无目录的 WorkBuddy 配置保留原容量。新建连接的容量优先使用接口数据，其次是与地址匹配的本机快照，缺失时使用可调预算。未配置专属快照时兼容读取旧插件文件。[配置方法](../../README.md#接入-openai-兼容模型)
- **三类网络/本机策略显式分离（不强行拉齐为同一判断）**：
  1. **HTTP 本机免密**：前端 [ModelProvidersPanel.tsx:29](../../frontend/ai-edi-frontend/apps/web/src/pages/AiSettings/ModelProvidersPanel.tsx#L29) 与后端保存/发现/测试/推理链路统一限定明确回环 IP（`127.0.0.1`、`[::1]`），仅对存量 `localhost` 配置做显式兼容迁移并提示升级；
  2. **数据治理 `LOCAL_ONLY`**：按 [DataGovernanceRedactor.java:182](../../ai-edi-domain/src/main/java/com/yt/ai/domain/governance/service/DataGovernanceRedactor.java#L182) 校验实际解析 IP，允许受控回环及管理员白名单内的内网私网地址；
  3. **本机容量快照**：仅接受明确回环 IP 且严格校验供应商实例 ID 与实际模型列表地址一致（[AiModelService.java:454](../../ai-edi-app/src/main/java/com/yt/ai/as2/AiModelService.java#L454)）。
- **权限边界与 R4 验收**：连接配置、模型发现、测试与 EDI 业务数据授权分开。以服务端地址校验、外发治理与 AI 开关为准。回环地址仅说明服务位置，本机代理仍可能向外部转发，需另行核实其真实数据流向。鉴于实际 Diff 触及凭据加解密与出站校验，本模块须在 M-A0 独立完成 R4 自动化与安全验收。
