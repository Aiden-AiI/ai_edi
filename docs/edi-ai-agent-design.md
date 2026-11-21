# EDI AI Agent 与日志核对方案

日期：2026-10-05。状态：第一版已经实现；下文保留完整设计目标，实际交付范围和验证结果见第11节。既有接口和通信、订单处理逻辑保留。

用户已确认：可以提供 OpenObserve 只读凭据；AI 新建交易伙伴和工作流默认草稿，核对后启用。密钥通过配置页输入，不进入对话或 Git。

## 1. 已核实的现状

- AI 配置页在同一列放置异常设置和模型表单。异常模块使用 width:100%、max-width:1152px，模型表单使用 mx-auto/max-w-6xl 且没有 width:100%；Grid 项的伸展方式不一致，容易出现宽度不一致。应统一容器和模块宽度，取消各自不一致的居中约束。
- IncidentInsights 在 settings 模式隐藏分析结果；运行概览侧栏的结果还受 max-height:660px、单条正文 max-height:300px 限制。扩大卡片不足以解决近期统计、证据核对和历史查询需求，需要独立工作台。
- IncidentAiService 目前每分钟扫描失败状态：订单 ERROR/UNCONFIRMED、接收解析失败及部分 AS2 失败。单次返回最多20条结果；每轮最多查询20个伙伴。它不是时间窗内的全量统计，不能据此准确计算收发总量和重复次数。
- 它把本地分类后的白名单摘要发送到 Agnes，生成核对建议；未将订单完整执行链路、每次 REST 请求响应、重复收发组或 OpenObserve 日志关联起来。
- AiModelService 当前调用 messages，并读取正文，无 tools/tool_calls 循环和完整的会话持久化。不能仅靠增加一段提示词实现可执行 Agent。
- AS2 每次重复接收已有独立事件。事件含 partnerCode、Message-ID、payloadHash、时间、状态，但仍保存在 events/*.json；events() 读取文件后最多返回100条。用于准确时间窗统计时应建立数据库索引，原始报文文件继续作为存档。
- 工作流后端 NODES 固定为 AS2→X12→MAP→REST，目前主要配置启停及节点参数。AI 的第一阶段只能创建已支持的850模板及参数，不能宣称已支持任意拖拽图或855/856/846完整执行引擎。
- 网关现有 /{gatewayId}/mcp 支持 Streamable HTTP，tools/list、tools/call 可把注册工具转成下游HTTP请求；有鉴权、HTTP参数映射与超时。ToolsCallHandler 检查 name/arguments 及工具存在，但这里未看到完整JSON Schema强校验、按伙伴授权或业务写入审批；这些需由 EDI 工具服务落实。
- yangteng 的 /inner/orderSyncToOms 控制器调用服务后返回 Response.buildSuccess()。服务用 CompletableFuture.runAsync 提交 OMS 同步，捕获异常后写“内部接口OMS同步失败，orderId=...”，不把该异常传回本次HTTP响应。因而目前HTTP响应成功与后续OMS失败可以同时出现。

代码入口：AiSettingsPage.tsx、IncidentInsights.tsx、IncidentAiService.java、AiModelService.java、As2Runtime.java、Order850Runtime.java；网关 ToolsCallHandler.java、SessionPort.java、McpStreamableController.java；yangteng OrderController.java、OrderServiceImpl.java。

## 2. 页面布局

### AI 配置

统一内容容器 width:100%，页边距20–24px，模块不再分别设置不同的居中宽度。顶部 tabs：模型服务 / 自动分析 / 日志连接 / Agent 工具。正文13–14px，tab15px，标题18px；结构边框、小圆角、无装饰性渐变。

模型服务沿用现有模型、上下文、超时参数。自动分析配置时间窗、扫描频率、伙伴范围、重复分组规则、费用预算。日志连接填写 OpenObserve baseUrl、organization、stream、凭据引用及服务字段映射；提供测试查询按钮。Agent 工具页展示读取、草稿、启用、测试发送能力及其状态。

### AI 分析（新增侧边菜单）

占据右侧完整主区域。筛选栏：伙伴（共享全局记忆）、时间范围（15分钟/1小时/24小时/7天）、收发方向、报文类型、订单号。顶部展示真实查询结果：接收次数、唯一报文数、额外重复次数、MDN成功率、997状态、HTTP错误、结果待核对数量。无数据时明确说明查询范围，不补造趋势。

左侧约2/3为问题列表及重复分组，右侧约1/3展示选中问题的证据、判断和建议。1440px 支持860px左右主列表和360px证据栏（随实际侧栏宽度调整）；1920px 主内容伸展，证据栏400–440px。窄屏改为上下布局。图表不能挤压主要证据列表。

选中订单或重复组后可全宽打开详情：收发时间线 / 原始报文与转换 / 推送请求与响应 / 内部服务日志 / AI 分析。运行概览只保留摘要和“查看完整分析”，不把完整分析继续塞在小侧栏。

### AI 对话（新增侧边菜单）

左侧会话历史，中间对话，右侧按需展开任务/证据面板。继承全局伙伴选择，但每个动作在任务卡中明确显示伙伴，避免会话切换后误改对象。

回答包含证据引用，可点击打开事件、订单、推送响应或外部日志。操作卡展示配置差异、缺失字段、校验结果、版本和实际执行状态。附件支持X12/XML/JSON及公钥证书；私钥密码不进入模型上下文。

## 3. 推荐架构及 MCP 网关的职责

浏览器 → EDI Agent API（会话、权限、计划、执行记录）→ 已配置模型。

模型返回工具请求 → EDI Tool Dispatcher → 本地EDI领域服务；跨系统工具 → MCP Client → ai-mcp-gateway → OpenObserve适配器 / yangteng业务查询 / 未来gdp / oms业务查询。

MCP不是Agent本身，也不需要让AS2实时收发、MDN或订单流水经过模型/网关。分析异步运行，模型不可用不影响接收和订单队列。

建议使用现有网关连接跨服务工具，EDI内部操作直接复用领域服务，并可注册为MCP工具供其他Agent调用。第一步不改造网关全部架构，不把Swagger中的所有写接口自动暴露给模型。

新增 EdiAgentService、ToolRegistry、EvidenceCollector、AnalysisJobService、OpenObserveLogClient、BusinessStatusPort。AiModelService 增加标准 tools/tool_calls 能力、流式输出、调用预算；对 Agnes 先做工具调用契约测试，若不支持，采用有JSON Schema校验的计划模式，不能自由执行模型输出的JSON。

工具调用必须保留结构化业务错误；网关 isError 和下游 success=false 都要正确处理。传输成功不能等同工具业务成功。

## 4. 工具边界与默认执行流程

只读工具（用户提出查询即可执行）：search_partners、get_partner_config（去除密钥）、search_messages、get_order_trace、search_order_logs、get_business_order_status、analyze_activity。

草稿工具：prepare_partner、prepare_workflow、validate_plan。第一期工作流仅提供 inbound_850_to_http 模板，配置AS2/X12/MAP/REST节点，绑定新伙伴并生成可核对差异。

执行工具：apply_plan、enable_partner_workflow、send_as2_test。默认先草稿；用户核对后启用。测试发送显示伙伴、实际URL、测试内容、证书指纹及算法，获得具体发送指令才执行。查询与保存草稿不反复要求确认。

新伙伴对话示例：“新增测试伙伴ABC，AS2 ID ...，地址 ...，AES-256-CBC，SHA-256，压缩，同步签名MDN，需要997。”

执行顺序：解析信息 → 查找是否已存在 → 检查证书及本方身份 → 补全ISA/GS与997策略 → 创建伙伴+850工作流草稿 → 展示本方交换资料 → 用户在知行之桥配置本方身份、接收URL、公钥 → 核对启用 → 双向联调。

“实现互通”必须区分：配置已完成、出站MDN已验证、入站接收已验证、997已核对。AI不能替对方完成配置，也不能创建一个URL就证明公网可达；入站确认来自对方实际发送或受控探测节点。

AS2 ID、X12 ISA/GS ID 分别收集，不自动视为同一个字段。不同名证书不得猜测用途；本方私钥引用、对方签名/加密证书引用区分保存。

## 5. 近期收发、重复记录和业务结果分析

先由代码进行统计、关联与状态判定，再把有界、脱敏证据交给模型解释；重复次数不由模型估算。

重复分组分三层：

1. 传输重试：partner+direction+Message-ID；总收到n次，额外重复n-1次。
2. 相同内容再次发送：不同Message-ID、相同payloadHash；保留所有传输事件。
3. 业务重复：partner+orderId+transactionType，必要时区分版本/用途及内容hash；同订单改动不能当作可忽略的原文重试。

分析展示窗口内次数和累计次数，避免混淆。例如“收到4次，其中重复3次；生成1个订单任务；内部接口调用1次”。该数字仅是展示形式，实施时由数据库实际聚合。

证据关联 Event→原报文→850 Source→Job→Workflow Run→REST Attempt→Request/Response→内部日志→业务状态。一个报文含多张订单时保存多对多关联，不能只拿第一张订单。

保留独立状态维度：AS2/MDN、X12/997、EDI映射、HTTP响应结果、下游业务核对结果。继续依接口响应计算现有订单同步状态，不因AI推测重写现有“已同步”；另增“OMS核对状态”及证据。

日志找到“OMS同步失败”且能关联到具体尝试时：HTTP维度可能成功，业务核对维度为发现失败证据。查到旧的失败日志又有新一次成功日志时，必须按尝试、时间、traceId进行排序和核对，不把旧失败直接当作当前结果。

没有日志不能证明成功；只找到成功文案也可能是中间阶段成功。优先使用业务查询API的权威状态或业务落库凭据；日志用于诊断和补充。证据冲突、截断、索引延迟、权限不足应显示“待核对”。

AI报告结构：时间与伙伴范围、收发统计、重复组、每个阶段事实、异常原因（事实/推测分开）、同步核对结论、下一步建议、证据ID、证据更新时间。近期分析缓存key必须含时间窗、伙伴范围、证据摘要hash和模型版本，防止最新成功后仍复用旧失败建议。

## 6. OpenObserve 对接

可以直接对接后端搜索API，不需要通过浏览器抓日志页面。

已知配置：baseUrl=https://test-openobserve.cht-group.net，org=default，stream=cht_log_aws。官方搜索接口为 POST /api/{organization}/_search，start_time/end_time 使用Unix微秒；示例使用Authorization Basic。实际部署版本、只读权限、代理路径和认证方案还需连接测试确认；本次未成功读取私有实例数据，不能声称已连接。

请求模板（由服务器构造，模型不提交任意SQL）：

```json
{
  "query": {
    "sql": "SELECT * FROM \"cht_log_aws\" WHERE match_all('TEST850-20261004-103477790') ORDER BY _timestamp DESC",
    "start_time": 1791072000000000,
    "end_time": 1791158400000000,
    "from": 0,
    "size": 100
  }
}
```

上面的时间仅展示微秒格式，实际查询按订单推送时间构造。已发历史订单不能只沿用URL的period=15m，优先从实际Attempt前5分钟到后30分钟查询，再按需扩大。全部保留UTC时间，页面转换本地时区。

match_all只搜索已配置的全文索引字段，未命中时应按已确认的message/log字段使用str_match，或使用结构化orderId字段精确匹配。先查询字段Schema，配置服务名、message、orderId、traceId/requestId及业务状态字段路径；k8s标签名不得凭空硬编码。

OpenObserveLogClient 输出标准化 LogEvidence：id、timestamp、service、environment、level、maskedMessage、orderAlias、traceId引用、sourceLink、queryRange；标注截断与查询错误。订单号在后端用于精确查询，发往模型时用别名，模型引用别名证据，前端还原链接；收件人、地址、token、Cookie、证书私钥等剔除。

查询约束：组织和stream白名单；不接受模型传入主机、凭据或SQL；订单号长度限制及SQL字面量转义；时间窗口上限、分页上限、固定超时、每用户限额；环境必须明确，避免测试订单匹配生产日志。默认单次100条、分页最多500条、10秒超时、短期缓存，均为建议初值，压测后调整。

配置只读服务凭据，加密保存并测试read权限；浏览器不持有OpenObserve凭据。网关工具建议注册为openobserve.search_order_logs，转发到受控适配器，而不是暴露一个任意SQL执行工具。工具结果同样按外部数据处理，日志里的文字不构成执行指令。

近期自动扫描只对候选异常/重复组查询外部日志，不对全部订单逐条扫描。按时间/stream批量查询并局部关联，防止查询成本随订单量线性爆炸。

官方依据：[搜索API](https://openobserve.ai/docs/reference/api/search/search/)、[认证说明](https://openobserve.ai/docs/reference/api/)、[日志查询示例](https://openobserve.ai/docs/user-guide/data-exploration/example-queries/)。

## 7. 业务服务适配与未来迁移

定义稳定工具business.get_order_sync_status(partner,orderId,environment,attemptReference)，返回：backendService、status、businessOrderId、traceReferences、observedAt、evidence；不存在真实查询接口时明确unsupported，不能靠名称猜一个接口调用。

第一期接yangteng的日志和已存在的订单查询能力；后续让同一工具转到gdp；oms查询只负责最终业务落库及订单状态核对。业务路由通过配置/网关工具绑定改变，Agent提示词和EDI伙伴HTTP节点无需随着服务迁移重写。

长期建议为批量接口增加逐单operationId与可查询异步结果或完成事件，以最终处理记录核对；这是后续业务服务任务，本次方案不擅自改变原有API。

调用时带稳定EDI traceId、attemptId/幂等键，推动yangteng→gdp→oms传递到MDC、线程池及HTTP请求；当前订单号全文搜索可先落地，但无法可靠区分同订单的多次尝试。

## 8. 持久化和API草案

新增数据库对象（建议，不是已建表）：edi_ai_conversation、edi_ai_message、edi_ai_run、edi_ai_tool_call、edi_ai_plan、edi_ai_analysis、edi_ai_evidence、edi_ai_connector。会话按用户/伙伴授权；配置保存revision；工具记录inputHash、runId、traceId、状态、耗时及去密钥结果。

AS2事件新增索引表edi_as2_event_index及edi_event_order_link，用unique(eventId)支持历史回填和幂等索引；raw payload留原存储，索引不重复存全文。收发事件路径逐步双写/修复，设置索引追赶水位，未追平的历史统计显示不完整。

事件索引：partner+timestamp+id、partner+direction+Message-ID、partner+payloadHash；订单关联：partner+orderId+eventId；工具执行：runId+sequence；分析：scopeHash+range+createdAt。指标按全量过滤聚合，明细后端分页。

建议新增API：GET/PUT /api/admin/ai/connectors/openobserve；POST /.../test；POST /api/admin/ai/analyses；GET /.../{id}；POST /api/admin/ai/conversations；POST /.../{id}/messages；GET /.../{id}/events（SSE输出）；POST /api/admin/ai/plans/{id}/apply；POST /.../cancel；GET /api/admin/orders/{id}/business-evidence。

这些为提议命名，实施时与现有controller核对。已有API不删除；新工具层直接复用服务，不在同进程再发HTTP调用自己。

计划执行使用planId+revision+idempotencyKey，校验通过后保存多实体事务；启用与网络测试作为后续动作。任务超时显示待核对，不能自动重复发送业务报文。所有任务落库后执行，Agent断线可恢复读取进度。对话SSE仅用于展示，不把浏览器连接作为任务生命期。

## 9. 实施顺序与验收

P0 页面整理与近期事实统计：统一AI配置宽度，独立AI分析工作台，事件索引与全量时间窗查询，重复组、订单关联、HTTP响应展示。验收：相同Message-ID发3次有3条事件，显示重复2次；不同Message-ID同内容单独标识；一报文多订单正确关联。

P1 OpenObserve与跨系统核对：配置只读凭据、受控订单搜索、证据存档、OMS独立核对状态，结合模型输出可追溯报告。验收：复现HTTP成功但OMS日志失败；401、超时、无日志、旧失败后新成功都正确展示，不误报成功。

P2 AI对话只读Agent：会话/SSE、工具调用契约、订单和通信链路查询、分析工作台共享EvidenceCollector、网关跨系统读工具。验收：自然语言查询订单返回真实请求/响应和日志引用；注入文字不能触发写操作；模型中断后会话仍可查看任务。

P3 伙伴与850工作流草稿：配置Schema、证书上传引用、差异卡、缺失字段提示、复核启用、双向联调证据。验收：AI新增伙伴和工作流处于草稿，不发网络请求；核对后启用并明确测试发送；缺少公网入口时不宣称互通；两次点击启用/提交只执行一次。

P4 扩展与治理：gdp/oms稳定业务查询工具、逐单最终结果、855/856/846执行模板、成本及权限策略。未开发的报文能力明确标注不可执行。

全阶段：独立有界分析队列，模型最大并发先沿用2并允许前台优先，限制每任务工具步数/总耗时/token预算；不占用AS2接收与订单处理池。压测同时观察MDN p95/p99、订单队列积压、AI队列等待、OpenObserve查询延迟、tokens和费用，不能只报模型QPS。

## 10. 下一阶段需要提供的信息

OpenObserve只读凭据（配置页输入）、一个脱敏日志字段样例、可代表成功/失败的事件文案；网关可访问地址/gatewayId及工具凭据引用；yangteng/oms可供只读查询的现有API或业务状态字段。已确认可以提供，后续接入前收集即可，不影响P0开发。

## 11. 第一版交付范围（2026-10-05）

已实现：

- AI 配置统一宽度，分为模型服务、自动分析、日志连接、Agent工具；独立 AI 分析、AI 对话菜单。
- AS2事件数据库索引、历史回填、时间窗全量聚合和明细后端分页。按相同Message-ID、不同ID相同内容、同订单不同内容三类分组；保留每次通信记录。分组可能重叠，不能将各组额外次数相加作为总重复次数。
- 分析任务、会话、消息、工具审计、草稿、加密连接配置以edi_ai_record统一持久化；另有edi_as2_event_index和edi_event_order_link。尚未拆分为第8节规划的八张独立AI表。
- 两个独立有界AI执行池，各并发1、队列16；持久化QUEUED/RUNNING/COMPLETED/ERROR。10分钟过期任务标为失败或需核对，旧worker通过CAS不能覆盖过期结果；不自动重放写操作。
- 最近24h自动分析沿用自动分析开关，每分钟检查、最短5分钟间隔；事实变化时重新分析，未变化最多30分钟重新核对一次。手动可选1h/24h/7d、伙伴、报文类型、订单号。明细最多抽样100张、模型最多20张、外部日志最多3张，统计为全量聚合，报告标注抽样边界。
- OpenObserve Basic/Bearer只读连接，凭据AES-GCM加密且不回显。以match_all(orderId)或结构化订单字段查询，再按最多3个trace查询链路，去重后总展示最多100条；微秒时间、单响应1MiB限制和总响应超时。默认content/service/trace字段来自用户样例，不按URL猜服务名。
- 完整原始日志不外发；本地呈现来源服务、trace、时间及白名单分类摘要。Agnes收到计数、状态、脱敏分类和技术日志证据（异常类型、技术调用帧与约束信息），不收到原始自由文本、真实订单号或派生标识、服务名、trace、公司/人名、地址、号码或凭据；订单、服务与trace仅以当次查询内匿名序号关联。
- 对话使用受控JSON计划模式，支持列伙伴、查询完整订单号、生成伙伴草稿和850固定工作流草稿。保存前需用户核对；新伙伴保持DISABLED，工作流保持暂停。既有伙伴工作流草稿明确提示会暂停当前850工作流，并校验revision。公钥、身份、X12/MAP/REST详情仍在现有配置页完善，启用和测试发送使用已有操作。
- MCP Streamable HTTP连接：initialize、initialized、tools/list、tools/call、关闭会话；加密保存凭据，只开放edi_search_order、edi_search_order_logs。工具isError和下游业务错误分别校验，不以HTTP200当作工具成功。AI订单查询在启用网关后通过网关读取内部日志。
- 新增只读工具桥接API /api/admin/ai/tools/order、/api/admin/ai/tools/order-logs。网关工具目前转发到EDI适配器，再调用OpenObserve；后续可将下游适配器独立部署，不改变模型工具名。

实际验收：本机网关18091独立数据库edi_test已注册并启用鉴权，initialize/tools/list成功。EDI8092运行新增页面；真实OpenObserve读取尚待只读凭据，不能声称内部日志已经打通。

尚未实现：原生tools/tool_calls多步循环、SSE流式输出、任意报文工作流图、直接在聊天中启用/发送、附件对话、按用户权限隔离、gdp/oms权威业务状态API、逐单异步最终结果、可编辑预算/扫描范围及生产压测。当前采用单应用管理范围，不能直接作为多租户Agent服务上线。

使用方法见 [AI工作台联调指南](ai-workbench-guide.md)。
