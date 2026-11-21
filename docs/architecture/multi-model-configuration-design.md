# AI_EDI 多提供商、多模型与业务选模设计

日期：2026-10-13。状态：待评审方案，尚未实现或修改运行配置。本文依据本项目当前调用代码、用户提供的DSH模型配置截图，以及本地deepseek-harness源码（commit `d743267388`）制定。[界面交互原型](previews/multi-model-configuration.html)仅包含示例数据，交互只在浏览器内存中生效。

## 1. 设计结论与交付范围

将当前单一模型服务升级为 **提供商连接 → 模型目录 → 业务模型绑定 → 统一调用网关**：一个提供商配置接口和凭据，拥有多个模型；每项业务可选择一个已登记模型，也可继承系统默认。AI对话支持会话选模，Agent意图与执行角色仍可独立设置。

首期做到：多个OpenAI Chat Completions兼容端点、多模型目录、提供商/模型管理UI、业务绑定UI、AI对话选择器、所有现有AI业务接入、旧配置迁移、逐调用追踪与费用归属、明确的数据出域检查。包括DeepSeek、Agnes及企业网关这类兼容端点；提供商名称不决定协议。

扩展期再加入OpenAI Responses、Anthropic Messages原生adapter、推理等级、按伙伴覆盖和显式fallback。首期不显示尚无adapter的协议为可用，也不声称仅填写Anthropic地址即可使用其原生接口。不接入OAuth订阅账户、不自动购买模型服务、不自动把业务数据切换到另一供应商。

## 2. 借鉴DSH的具体设计

截图体现的是提供商列表，不是每个模型单独重复填一遍密钥。本地指南及源码进一步确认：提供商稳定ID、协议和连接配置；提供商下模型目录；只写凭据；模型发现结果先供选择、保存才生效；默认选择和会话选择分离。参考 [DSH配置指南](https://github.com/deepseek-ai/deepseek-harness/blob/d743267388/docs/user/guide/providers.zh.md)、[提供商配置](https://github.com/deepseek-ai/deepseek-harness/blob/d743267388/packages/llm/llm-pi-ai/src/config.ts)、[模型发现](https://github.com/deepseek-ai/deepseek-harness/blob/d743267388/packages/llm/llm-pi-ai/src/discovery.ts)。

DSH会在组装prompt时捕获provider/model选择，并用于对应请求，避免模型切换导致预算和实际调用不同；默认模型独立管理。参考 [model-selection.ts](https://github.com/deepseek-ai/deepseek-harness/blob/d743267388/packages/core/agent/src/model-selection.ts)、[agent-default-model](https://github.com/deepseek-ai/deepseek-harness/blob/d743267388/packages/core/agent-default-model/src/index.ts)。

AI_EDI据此增加业务绑定、数据类别授权、配置版本、删除引用保护与后台任务路由。企业Web页面保留现有AI配置入口与Mira/Base UI风格；“打开配置文件”改为脱敏配置预览/导出，不要求浏览器编辑服务器文件。

## 3. 当前项目真实限制

- `AiModelService.Config`将provider显示名、baseUrl、completionsPath、model、token预算、参数及apiKey合在一个对象，保存至`ai/model.json`，只有一个全局连接。
- `AgentModelPolicyService`可覆盖INTENT/EXECUTION_SIMPLE/EXECUTION_COMPLEX/ANSWER的模型名与预算，但仍使用同一个原endpoint和credential，没有提供商ID和跨接口路由。
- 前端`AiSettingsPage`的模型服务页只有一个ModelForm；AI对话尚无独立模型选择器。
- `MappingAiController`的修改规则、样本推断使用全局模型；其ai-status也只检查全局配置。
- `AiActivityService`的近期收发分析、`IncidentAiService`的异常摘要分析，以及`EdiAgentService`的旧规划分支存在Agnes目标域名限制。这些限制关联业务数据授权，不能直接删掉字符串就开放任意出域。
- 自动分析是否启用、缓存指纹和Playbook去重包含全局模型revision/model；新增多模型后需要覆盖提供商、模型配置和路由版本。
- AiModelService已有HTTPS、禁止HTTP重定向、凭据加密、并发2、超时、响应大小与上下文预检查；新网关需继承这些边界。

因此，本次不是在现有配置上简单增加`models[]`。身份、调用、预算、统计、授权、自动任务、前端状态与迁移必须一起完成。

## 4. 产品交互

AI配置保留一个页面主标题，模型服务区域新增两个子页：“提供商与模型”和“业务模型”。自动分析、日志连接、Agent工具入口保留。

### 4.1 提供商与模型

提供商列表使用紧凑行：显示名称、预置/自定义、协议、启停、模型数、凭据是否配置、最近测试及操作。已配置凭据不等于连接正常；绿色“测试通过”必须附测试时间，端点/凭据变更后旧测试失效。

新增提供商时可选择预置模板或自定义API。预置模板只填默认端点/协议，管理员核对后保存；不会自动认为其全部模型已可用。字段：不可变providerId、显示名称、基础URL、协议、路径、高级兼容选项、凭据操作。

编辑Drawer内分“连接”“模型目录”“业务数据范围”。模型目录可手动录入或从实际端点发现，按需选择保存；每个模型配置展示名、实际model ID、上下文/输出容量、能力说明和可选价格。没有容量元数据时要求管理员填写，不从模型名猜测窗口。

连接测试选择**具体模型**，只发送固定无业务内容测试prompt；区分认证失败、模型不存在、协议不匹配、超时和容量未知。模型列表发现失败时保留手动录入；列表为空不等于所有模型都不可调用。发现和测试不是保存按钮，不能自动发布表单。

停用/删除前展示受影响业务、系统默认、会话选择和执行中任务。被当前业务/default引用时拒绝删除，提供“更换引用后停用”；历史消息保存可读快照，不依赖模型仍在目录。停用会阻止后续请求，运行任务下一次调用明确中止，不静默替换。

### 4.2 业务模型

页面顶部设置系统默认模型。下方按业务分组，每行包含业务名、模型选择、继承来源、实际生效模型、输出预算、选择是否受限、待保存状态。默认选项写“继承系统默认（当前Agnes / …）”，不要只显示空值。

单行修改先进入草稿；点击“保存业务配置”统一提交，返回冲突时保留输入并提示刷新。保存前可以预览受影响业务，后续任务生效。特定业务缺少数据出域授权时，模型仍可查看，但选项禁用并给出原因；配置提供商不自动授权业务数据。

业务模型不要求每项都指定不同模型。例如：意图识别用经济模型；复杂订单诊断选较强模型；映射样本推断选输出容量较大的模型。实际优劣由业务评测决定，UI不依据“pro/flash”等名称自动贴质量标签。

### 4.3 AI对话与业务操作入口

AI对话输入区增加选择器：“按业务配置”或明确“提供商 / 模型”。选择会话模型后，仅覆盖允许人工选模的执行与回答角色；意图识别继续沿用AGENT_INTENT绑定，选择器说明“执行与回答使用所选模型”。这样保留经济识别与复杂执行分工。

会话选择持久化到Conversation，下一条请求生效；当前任务进行中时不能切换。默认模型调整不覆盖已明确选模的会话。若所选模型失效，阻止发送并要求重新选择，不能静默继承另一模型。需要全流程同模型的团队可在业务策略显式开启，而不是默认覆盖意图模型。

映射AI按钮、收发分析页、异常分析设置显示本业务有效模型。自动后台任务使用对应绑定，不使用某个用户正在聊天时选择的模型。首期不对所有业务操作增加临时覆盖入口；业务绑定与会话选择已满足常用灵活选模需求。

## 5. 业务目录与接入位置

业务ID由程序枚举定义，前端只选择目录中项；不能以任意字符串、模型名或用户prompt充当业务ID。

1. `AGENT_INTENT`：IntentRecognitionService，结构化业务目标识别与一次格式修复。
2. `AGENT_EXECUTION_SIMPLE`：AgentRuntimeService，单目标普通查询或草稿执行。
3. `AGENT_EXECUTION_COMPLEX`：AgentRuntimeService，多目标/依赖/ORDER_DIAGNOSE执行。
4. `AGENT_ANSWER`：纯知识解释；执行循环最终回答仍使用该循环的执行路由，首期不追加一次总结调用。
5. `AGENT_LEGACY_PLANNER`：EdiAgentService的runtime缺失兼容分支，仍纳入目录，不能遗漏成全局旁路。OFF的正常ReAct也走显式业务ID。
6. `MAPPING_EDIT`：MappingAiController.ai-draft，调整映射规则并做既有规则校验。
7. `MAPPING_FROM_SAMPLE`：MappingAiController.ai-from-sample，XML/850样本、目标JSON和映射预览。
8. `ACTIVITY_ANALYSIS`：AiActivityService，近期收发手动/自动分析，使用同一个业务绑定。
9. `INCIDENT_ANALYSIS`：IncidentAiService，后台异常诊断/Playbook生成。

`MODEL_CONNECTION_TEST`是管理诊断用途，必须测试用户选定的已保存/草稿路由，不走默认业务fallback，也不得携带订单样本。

## 6. 数据模型

**Provider**：providerId（稳定）、displayName、origin（PRESET/CUSTOM/MIGRATED）、protocol、baseUrl、endpointPaths、enabled、credentialRef（仅内部）、connectionRevision、compat、并发/超时。一个Provider一个协议；首期协议仅OPENAI_CHAT_COMPLETIONS。

**ModelEntry**：modelEntryId（内部稳定UUID）、providerId、wireModel（实际API值）、displayName、enabled、contextWindow、maxOutputTokens、能力/支持参数、默认参数、metadataSource、revision。目录身份用modelEntryId，不用显示名，也不只用wireModel；不同提供商可以有同名模型。wireModel改变视为新增模型项，保留历史身份。

**ModelReference**：`{providerId, modelEntryId}`。业务/default/会话都保存引用，不复制endpoint和credential。运行快照将它解析为实际wireModel等字段。

**BusinessBinding**：businessId、modelRef或INHERIT、allowedModelRefs、allowSessionOverride、输出/超时等参数覆盖、fallbackRefs（首期为空）、业务数据类别要求。上下文/输出等覆盖只能收紧模型容量，不得扩大真实能力。INHERIT仅表示未指定模型；显式引用无效就是错误，不等同于继承。

**DataGrant**：providerId、endpointFingerprint、允许业务ID和数据类别、批准人/时间、revision。首期数据类别区分固定连接测试、用户业务输入（请求、伙伴范围及槽位）、业务脱敏证据、映射原始样本；“已脱敏”仍需要业务授权。意图识别的输入也可能包含单号和伙伴信息，不能按“意图模型”自动视为无敏感数据。

**RegistrySnapshot**：schemaVersion、revision、providers、models、systemDefault、bindings、dataGrants、priceSchedules；不含明文或密文密钥。密钥存储单独记录，View不返回credentialRef，只返回credentialConfigured和凭据版本。

**ResolvedModelRoute**：业务、引用、选中来源（SESSION/BUSINESS/SYSTEM）、registry/provider/model/binding版本、endpoint、protocol、wireModel、参数、容量、credentialRef、授权版本、价格版本。只读运行快照，不允许模型输出覆盖。

脱敏配置示例（示例不是当前已保存配置；容量需按实际代理核验）：

```json
{
  "schemaVersion": 1,
  "revision": 1,
  "providers": [{"providerId":"legacy-primary","displayName":"Agnes","protocol":"OPENAI_CHAT_COMPLETIONS","baseUrl":"https://apihub.agnes-ai.com","endpointPaths":{"completion":"/v1/chat/completions","models":"/v1/models"},"enabled":true,"credentialConfigured":true}],
  "models": [{"modelEntryId":"m-legacy","providerId":"legacy-primary","wireModel":"agnes-2.5-flash","displayName":"当前模型","contextWindow":524288,"maxOutputTokens":65536,"enabled":true}],
  "systemDefault":{"providerId":"legacy-primary","modelEntryId":"m-legacy"},
  "bindings": [{"businessId":"MAPPING_FROM_SAMPLE","selection":"INHERIT"},{"businessId":"AGENT_INTENT","selection":"MODEL","modelRef":{"providerId":"legacy-primary","modelEntryId":"m-legacy"},"overrides":{"outputLimit":2048}}]
}
```

示例缩写ID便于阅读；正式ID用UUID，providerId限制小写字母/数字/短横线。Registry MVP建议16个提供商、合计128个模型、序列化非凭据配置不超过1MiB；容量上限需要对现有数据库字段和运行限制验证。

## 7. 选模优先级与运行一致性

```mermaid
flowchart TD
    B[服务器业务ID + 任务输入数据类别] --> S{本业务允许会话覆盖且已有明确选择?}
    S -->|是| U[会话模型引用]
    S -->|否| C{业务是否显式绑定?}
    C -->|是| M[业务模型引用]
    C -->|否| D[系统默认引用]
    U --> V[模型/提供商/协议/数据授权/容量检查]
    M --> V
    D --> V
    V -->|无效| E[明确错误 / 不自动换模型]
    V -->|有效| F[冻结全任务路由集合]
    F --> P[用当前阶段冻结模型组装与校验Context]
    P --> G[ModelGateway选择adapter并发送]
    G --> T[规范化结果 / usage / 路由与版本审计]
```

Task开始时解析本次可能用到的所有角色路由，例如INTENT、SIMPLE、COMPLEX、ANSWER；形成同一registryRevision下的TaskModelRoutes，角色切换取对应快照，不在下一轮重新读取管理员配置。阶段/业务ID是显式参数，AgentTrace只负责统计，不作为唯一隐式路由依据。

预算组装与真正HTTP请求必须使用同一个ResolvedModelRoute。先用大模型窗口组装，然后临时换小模型发送会违反窗口；凭据或endpoint也不能从另一轮新配置混入。路由快照中不持久化明文密钥，由安全凭据服务在调用时读取所引用的不可变版本。

参数按“adapter安全默认 → ModelEntry默认 → BusinessBinding覆盖 → 允许的会话参数 → 业务调用硬上限”组合，拒绝不支持参数。输出上限为模型容量、业务限制、调用硬上限的最小值；超时为provider/业务/任务剩余时间的最小值。纯能力说明/问候仍零模型调用。

管理员普通调整默认值/参数不改变执行中任务；紧急撤销授权、停用提供商、撤销凭据在每次发送前重新检查，禁止运行快照继续使用已撤销访问。提供商endpoint变更生成新连接版本，旧授权不能用于新目标地址。

## 8. 统一ModelGateway与代码分层

domain新增AiBusiness、ProviderDefinition、ModelEntry、ModelReference、BusinessBinding、TaskModelRoutes、ModelRequest/ModelResponse及Repository端口。

application新增AiModelRegistryService、AiModelRoutingService、AiProviderCredentialService、AiProviderAccessPolicy、AiModelDiscoveryService及AiModelGateway。Registry管理配置和引用，Routing解析/冻结，AccessPolicy检查目标与业务数据，Gateway只发送已验证快照。

infrastructure放模型Repository事务/Mapper，以及ChatCompletionsAdapter、后续ResponsesAdapter/AnthropicAdapter。SQL继续留在Mapper；业务不能直接构造HttpClient、拼供应商地址或取apiKey。

迁移期间AiModelService保留为兼容facade，新增带业务上下文的入口：

```java
ModelResponse complete(AiCallContext context, ModelRequest request);
// context 包含 taskId、businessId、冻结路由、数据类别及总deadline。
```

把当前models.complete(SYSTEM,prompt)或completeForHost(...,"apihub.agnes-ai.com",...)改为显式业务调用。调试/日志记录actual route，PromptCatalog继续管理业务prompt，模型配置不允许上传替代业务系统指令。

现有ReAct是自定义JSON动作协议，首期不要求模型具有原生function-calling；adapter返回文本交给既有解析/合同/工具校验。多模型不会增加写工具、自动应用草稿或放宽证据验收。

必须一起改：Mapping ai-status按MAPPING业务检查；自动分析启用检查按其实际路由检查；自动分析/Playbook缓存key包含businessId、providerId、modelEntryId/wireModel、参数/连接/授权revision、prompt版本与证据指纹。仅记录全局revision会造成切换后错误复用。

## 9. 凭据、出域及端点规则

凭据操作用KEEP/REPLACE/CLEAR明确表达，不用“空字符串”同时代表保留和删除。KEEP只在同提供商、相同endpoint/protocol下合法；换地址/协议需重新指定凭据并验证授权。提供商协议变更建议新建route，避免复用旧模型和连接语义。

提供商密钥加密存储，按providerId区分加密域、轮换使用新credential版本。旧AES-GCM由`CredentialCipher("edi-ai-model", password)`处理，迁移必须通过旧域解密、再用新域加密；不能把旧密文换一个前缀直接使用。GET、导出、日志、异常、trace都不得返回密钥。

首期继续HTTPS、禁止redirect、拒绝URL用户信息/查询凭据；设置独立目录发现路径，不通过不可靠字符串替换从completion地址猜/models。baseUrl可以含路径前缀，adapter按明确约定追加endpointPaths，并在保存预览中展示最终URL；不能用会丢掉/v1前缀的URI.resolve方式拼接。completion/models端点须属于同一个已授权origin；异域发现服务不得复用此凭据。旧配置迁移以旧endpoint函数实际结果为准，拆分后核对最终地址完全一致。自建内网/本机HTTP作为后续明确的部署白名单能力，不在首期放宽全部地址。

从任意服务器向可编辑URL发请求需要地址策略：默认阻止loopback、link-local、云metadata等目标；企业私网网关使用管理员维护的明确allowlist。DNS、连接目标与TLS需一致验证，不能仅校验输入域名就声称防住地址绕过。鉴权header由adapter固定，禁止任意配置Host/Authorization覆盖。

DataGrant替代散落的Agnes字符串。数据类别按服务器组装的输入来源确定，人工用户文本也按USER_BUSINESS_INPUT处理，不能因为目标被识别为知识解释就降级其数据类别。迁移仅生成与旧业务/旧endpoint对应的授权；新DeepSeek/企业网关起初只有固定无业务内容的连接测试权限。用户输入、伙伴/单号及工具返回必须纳入授权；不依赖模型对内容是否敏感的判断。管理员在保存业务绑定时确认该业务数据类别可发送给具体provider/endpoint，不必在每次自动任务重复确认。映射原始样本与脱敏诊断摘要分别授权。

## 10. 测试、发现、fallback与并发

模型发现返回候选ID/可用元数据、source和目录是否完整，不自动启用/绑定；常见列表只有ID，不能据此声称窗口、价格、图片或推理能力已验证。支持分页的adapter设置页数/数量/响应大小上限；达到上限标记目录部分返回。400/401等错误保留原因，提供手动录入路径。

保存配置不触发真实模型测试。用户点击测试才产生低输出预算请求，结果含所测provider/model、连接配置指纹、时间、实际usage和耗时；测试过一个模型不把同provider所有模型标为正常。数据授权与连接测试状态分开。

首期不启用自动跨模型fallback。后续由业务显式配置最多一个备选，仅在429/允许的瞬时网络/5xx且总预算有余量时尝试；认证、权限、模型不存在、Schema/业务参数错误不fallback。切换前重检数据授权和能力，按新窗口重组context，保留所有调用的费用与原因。fallback不会重放已执行业务工具。

保持全局模型并发限制，同时加入provider并发和provider级故障状态；失败不要阻断其他独立provider。额度等待也计入同一deadline。首期保守继承现有全局并发2，后续按真实限额配置；提供商目录模型数不是吞吐能力。

## 11. 持久化、API与删除保护

MVP可复用edi_ai_record：AI_MODEL_REGISTRY（固定id=model-registry，非凭据catalog/default/bindings/grants快照）、AI_MODEL_CREDENTIAL（不可变UUID凭据版本）、AI_MODEL_TEST（有界诊断历史）。采用**独立Repository事务方法**保存凭据与CAS配置；现有多个store.put再replace不能保证原子发布。初始化时原子insert-if-absent，不靠Java synchronized做跨实例CAS。

配置变更在同一事务校验引用、revision、额度并发布；数据库提交后广播/刷新内存目录，失败不得留下悬空credential。Registry通过get固定ID读取，避免现有list LIMIT 50漏掉模型。后续模型数/租户规模增长再迁移专表。

建议前缀 `/api/admin/ai`，保留原Response包装；所有修改携带registryRevision：

- GET `/model-registry`：完整脱敏目录/default/业务绑定/能力，不含credentialRef。
- POST `/model-providers`、PUT/DELETE `/model-providers/{id}`：创建、编辑、引用安全删除。
- PUT `/model-providers/{id}/credential`：KEEP/REPLACE/CLEAR；CLEAR先处理绑定/启用状态。
- POST `/model-providers/{id}/discover`：已保存连接的发现；draft-discover使用表单草稿，不存储，默认不复用不同endpoint的旧凭据。
- POST `/model-providers/{id}/models`、PUT/DELETE `/model-entries/{entryId}`：模型目录维护。
- POST `/model-entries/{entryId}/test`：确切模型的连接测试。
- GET/PUT `/model-routing`：系统默认、9项业务绑定及校验后的完整配置发布。
- GET `/model-routing/resolve?businessId=...`：有效模型、继承来源与阻塞原因，不返回秘密，不发送业务prompt。
- PUT `/conversations/{id}/model-selection`：会话选择或清除，expectedConversationRevision；任务进行中返回冲突。

默认/业务/会话引用不能被删除悄悄抹掉。会话引用失效时历史仍可展示，新请求要求改选；业务引用失效则业务按钮/后台任务给明确配置错误，不能按“未配置”静默继承。

## 12. 用量、价格与审计升级

当前AgentTelemetry.ModelCall只有requested/reported model等字段，跨provider会有同名碰撞。新增providerId、modelEntryId、businessId、resolvedBy、连接/目录/路由revision、protocol、priceScheduleId/版本与尝试序号；历史字段保持兼容。

价格identity使用providerId＋modelEntryId＋服务层级/时段规则（若配置）；代理返回别名只有管理员明确映射且测试验证后可使用。没有匹配费率或完整分项时继续显示未知。不同币种不直接求和；先按币种汇总，兑换作为独立有来源的估算。

所有业务建立AiCallContext并写独立usage账本，不能只依赖AgentTrace线程存在才有记录。Mapping/Activity/Incident的taskId、业务状态和失败调用也要计入。自动分析缓存命中不请求模型，不新增假usage；网关超时未收到usage保留未知并可对账。

执行面板显示“提供商 / 实际模型 / 所属业务 / 用量”，会话切换在后续消息记录模型变化。后台诊断记录可追溯使用哪个provider/版本，不将密钥、完整prompt或推理正文纳入审计。

## 13. 旧配置迁移与回滚

1. **只读盘点**：识别saved model.json或环境回退、旧Agent角色/价格、模型相关业务开关；生成脱敏迁移预览。不打印密钥。
2. **默认兼容**：旧连接成为稳定providerId=`legacy-primary`；旧模型创建独立ModelEntry，旧显示名/路径/参数/容量保留。未显式设置的业务继承该默认，旧模型角色分别转换为同provider的ModelEntry＋BusinessBinding，沿用原预算。不能在迁移时静默改mapping输出上限。
3. **凭据转换**：旧已保存密文用旧加密域解密并重加密；环境凭据优先保存env引用，不把环境明文复制到脱敏catalog。相同新registry不得每次启动重复导入。
4. **原子提交**：新凭据版本、catalog/bindings/grants和migration marker同一事务写入，校验旧revision/摘要，失败整体回滚；先完成新schema和读路径再切换。
5. **单一事实来源**：迁移后新Registry是权威，旧文件保留只读加密备份。保留旧GET接口为default View兼容；旧PUT通过compat facade修改新default对应provider/model，不再双写文件，显式业务绑定不随旧接口自动重写。
6. **价格与授权**：旧费率只归属旧provider的匹配模型，不套用到新提供商；旧业务出域限制生成相应旧endpoint授权，新provider无继承授权。
7. **可控回滚**：回退旧二进制前检查业务是否都能映射回一个原连接；存在多provider业务配置时阻止自动降级，管理员先收敛或保留新registry。不得丢失新凭据/历史账本后直接读旧文件。

迁移完成前旧调用入口保持兼容；迁移后错误配置不能触发“偷偷回旧模型”的兜底。所有旧无businessId调用点须在上线前归零，只有清楚标注的compat/test facade可保留。

## 14. 实施计划与验收

### P0：协议与兼容样例

冻结9个businessId、目录/路由/参数合并/数据类别、迁移规则；准备旧文件/环境配置、重复模型名、错误凭据、缺usage、并发保存样例。固定Adapter契约，不改现网设置。

### P1：首期完整交付

实现Registry/Credential/事务CAS、ChatCompletionsAdapter、Routing/Gateway、迁移facade与接口；接入上述9项业务和自动任务；前端ProviderManager、ProviderEditor、ModelDirectory、BusinessModelBindings、共享ModelSelect、AI对话选择与业务模型状态。保留hash路由、token仅内存、现有业务确认及Mira/Base UI。

P1验收：

- 至少两个不同endpoint和凭据通过mock服务分别收到指定business的请求；同名wireModel能按provider区分。
- 同一provider两个模型能独立绑定；未指定业务继承default，明确失效引用报错。
- 会话覆盖仅作用允许角色，后台任务不受会话选择影响；当前任务不被管理员普通配置更新改变。
- Context预检查、请求参数、实际输出和usage都来自同一冻结route；换小窗口不会用旧预算。
- 未授权业务样本不发往新provider；endpoint修改、停用、撤权阻止后续请求；GET/日志不泄露密钥。
- 原配置/角色/价格迁移可重复启动且不覆盖新配置；异常注入保证凭据与root发布全成/全败。
- 删除当前default/业务引用被阻止；编辑冲突保留输入；发现失败可手填；测试不等于保存。
- Mapping ai-status、自动分析启用判断与缓存指纹均按具体路由；Agent工具、草稿确认和真实证据规则不放宽。
- 前端build/lint/typecheck与相关回归、后端配置/路由/迁移/授权/协议/并发/usage回归通过；真实provider联调由明确测试动作触发，低预算、无业务数据。

### P2：扩展

原生Responses/Anthropic adapter及usage契约、推理等级/支持参数、图片数据链路、按伙伴模型绑定、有界fallback和限额；每项能力有独立协议与业务验收再开放UI。不因新模型目录写image=true就宣称上传与推理链路已支持图片。

## 15. 本次方案产物与评审重点

已核对原型的提供商新增、HTTPS错误提示/输入保留、业务独立选模、默认继承、业务数据限制和删除引用保护；375px窄屏无整页水平溢出，表格局部滚动；原型JavaScript语法检查通过，无模型API或浏览器存储调用。[业务模型示例截图](previews/multi-model-business-preview.jpg)可辅助评审。

本次新增本方案及示例交互原型；应用Java/React代码与真实配置均未因本方案修改，未测试真实provider或写入新凭据。

建议评审四个具体决策：①首期统一兼容Chat Completions、原生协议后续扩展；②默认＋业务＋会话三级选择，会话不默认覆盖意图模型；③迁移旧Agnes数据授权，新provider需明确业务授权；④首期失败明确返回，跨provider fallback后续显式配置。

通过后可按P0/P1实施；本设计与既有 [企业Agent运行时设计](enterprise-agent-runtime-design.md)配合，并替代其“角色只能共享同一endpoint”的后续目标。实现完成前既有代码限制仍然有效。
