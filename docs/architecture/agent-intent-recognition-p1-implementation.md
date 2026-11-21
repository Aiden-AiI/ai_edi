# Agent 意图识别首期实施记录

最新补充见 [企业Agent设计与实现说明](enterprise-agent-runtime-design.md)：已加入只读目标依赖、角色模型与用量、上下文证据回读、业务skill和人工长期记忆。本文保留原设计/首期范围；后续实现状态以新说明为准。

日期：2026-10-12。范围：P1单轮识别与执行合同，以及P0的协议、边界用例起步。默认OFF，未修改实际运行配置、未调用真实模型、未发布或重启应用。完整方案见 [技术设计](agent-intent-recognition-design.md)。

## 已交付

- 领域 `IntentType`、`DialogueAct`、`IntentDecision`：业务目标独立于工具名，决策带槽位来源、缺项、歧义、策略版本和识别模型请求次数。
- 应用 `IntentRecognitionService`：完整语句能力/问候快速路径，独立JSON识别提示词，最多一次格式修复；重复JSON键、尾随JSON、未知字段、重复目标ID和循环依赖被拒绝；失败不进入全工具旁路。
- `IntentSlotNormalizer`：原文证据验证、ALL/SELECTED/EXPLICIT/UNSPECIFIED范围分离、完整单号保留、受限相对时间/今天、状态与伙伴字段校验。默认最近60分钟、850接收时间；参数及证据继承现有脱敏逻辑。
- `IntentRouteService`：服务器生成五个内置工具的执行合同；知识解释无业务工具，未知/缺单号/缺伙伴进入澄清，写请求及未开放能力返回明确说明；部分伙伴配置仍生成缺项草稿。
- `IntentExecutionContract`：工具名和参数锁定；省略参数（包括草稿字段子项）由已接受合同补齐，不能新增或改写范围、单号、时间和配置值。
- `TaskBudget`：识别、模型等待、执行与回复共用单调时钟deadline；ReAct预算在任务创建时冻结，设置修改对后续任务生效。
- `AgentRuntimeService`：执行前合同及Schema校验；查询目标无相关成功工具记录时仅允许一次纠正，仍缺证据则返回未完成。失败工具不算成功证据，真实零条结果可以完成查询。草稿仍在DRAFT_READY终止。
- `EdiAgentService`：ENFORCE接入新链路，OFF沿用旧链路；意图与最终消息同一次CAS保存，取消后的晚到结果不能改终态。旧 `runtime == null` 分支在ENFORCE下明确拒绝运行，不能绕过合同。
- 新GET/PUT `/api/admin/ai/agent/intent/settings`，保存 `revision/mode/timeoutMs`；模式OFF/ENFORCE，识别预算1000–10000ms。复用 `edi_ai_record`，kind为AGENT_INTENT_SETTINGS，id为intent，现有32字符kind列与64字符id列足够，不增加DDL。
- Agent工具页提供独立模式/预算表单，只有点击保存才修改；执行面板显示可选真实intent摘要、请求次数、识别步骤及澄清/能力未开放/证据不足原因。旧消息、取消和终态轮询保持兼容。

识别结果目前保存在消息可选intent中，没有重复写入独立AGENT_INTENT记录，也没有新增可续接会话状态。本期使用单条消息CAS，避免提前写入待澄清状态；跨消息多轮状态的原子提交留在P2。

## 目前明确限制

1. ENFORCE只接入当前用户原文与会话选择伙伴，不继承历史槽位。“下一页”、条件续接、草稿补充均需完整重新描述；未实现澄清ID、活动草稿状态或候选按钮。
2. 有依赖的任务、多个草稿、草稿与其他目标组合需拆开处理。独立的多个只读目标和能力说明组合可进入ReAct；含未开放目标或关键歧义时本期暂停整组，不做自动部分执行。
3. 外部MCP语义路由和可信能力标签未开放。OFF继续使用原有已配置MCP路径。ENFORCE的能力说明和配置页明确提示这一限制，不把远端工具描述当授权。
4. 仅支持850订单接收时间、单个状态，以及850接收工作流草稿。明确历史日期区间、今天的具体时段、复合时长、多状态或其他报文不会静默退化成默认查询。
5. 时间解析第一期支持数字及一至十、半等有限表达；其他表达返回能力限制。LLM候选分钟数不作为计算依据，以用户原文归一化为准。
6. 诊断复用现有查询/日志证据，本期完成门控只保证相关工具成功，不能保证自然语言每句都忠实。完整结构化证据状态、根因不确定性门控和回答评估继续按方案推进。
7. 未开放SHADOW在线双跑，防止共享模型并发资源被旁路识别占用。真实模型分类质量、时延、token和费用基线尚未测量，不能声称达到设计中的F1或准确率门槛。

## 验证结果

使用JDK17、离线Maven缓存、启动时加载本地Byte Buddy测试代理，模型为mock；H2/临时证书/本地临时HTTP端口用于集成与协议测试。未读取或输出模型/数据库凭据。

- 新增 `IntentRecognitionServiceTest` 30项、`IntentExecutionContractTest` 8项、`EdiAgentIntentIntegrationTest` 9项、`AgentIntentControllerTest` 1项：共48项，全部通过。
- 上述新增测试加现有ReAct、Agent集成、时间订单、草稿生成和草稿应用回归：9个测试类，104项全部通过，0跳过。
- 前端全量：46个测试文件，147项全部通过；build、lint、typecheck通过。验证覆盖手动保存才启用、可选intent展示、澄清终态和现有取消/轮询行为。
- `scripts/test-java.sh protocol` 已完整执行；应用模块682项，1失败、0错误、32跳过。唯一失败为既有 `DatabaseConfigurationSecurityTest.devDatabasePasswordRequiresExplicitInjection`，其要求开发数据库密码使用环境变量声明。安全检查确认该配置与HEAD相同且HEAD已经不满足此断言，没有展示实际值，也未修改用户连接配置。其他模块通过。**全量协议门禁因此仍未通过，不能标记全部测试通过。**
- `git diff --check` 通过。已有工作流/846映射未提交修改保留，本次没有调整这些文件。

初次受限环境不能绑定协议测试临时端口，随后在允许本地监听的测试环境完成协议回归。该限制不通过跳过协议测试掩盖。

## 可复现检查

仓库根目录，JDK17：

```bash
mvn -o -pl ai-edi-app -am test -DskipFrontend=true \
  -Dtest=IntentRecognitionServiceTest,IntentExecutionContractTest,EdiAgentIntentIntegrationTest,AgentIntentControllerTest,AgentRuntimeServiceTest,EdiAgentRuntimeIntegrationTest,EdiAgentOrderTimeQueryTest,EdiAgentDraftApplicationTest,EdiAgentDraftGenerationTest \
  -Dsurefire.failIfNoSpecifiedTests=false
```

受限环境需要按 [现有测试说明](../dev-ops/java-test-gates.md) 和 [Agent说明](../agent-runtime.md) 使用本机已安装的Byte Buddy启动代理，或在允许动态附加代理的测试环境运行。不要把开发者的本机代理路径写进项目构建配置。

全量协议：`MAVEN_OFFLINE=true bash scripts/test-java.sh protocol`。需允许本地临时HTTP监听。前端在 `frontend/ai-edi-frontend` 运行 `npm run build`、`npm run lint`、`npm run typecheck`、`npm run test --workspace web`。

## P0/P2后续工作

P0已提供 `ai-edi-app/src/test/resources/agent-intent/p1-gold-cases.jsonl` 的24条人工标注种子，含分组、上下文、目标类别、P1路由和槽位要求；这不是300例冻结集，也不是模型预测结果。mock测试验证程序边界，不用于计算真实模型识别率。后续补齐真实脱敏问题、分组拆分、现有ReAct与新链路的配对评估及实际模型基线，达标后再决定启用范围。

P2下一步建立 `ConversationIntentState` 和提交用例：冻结查询窗口、槽位继承/纠正/清除、待澄清状态与ID、草稿续接、状态过期；先落实消息与状态的短事务/CAS一致性，再开放“下一页”等能力。新增Schema、能力标签或业务工具需单独验证，不能靠调整提示词即宣称支持。
