# Agent运行时基础完善：实施与验证记录

日期：2026-10-12。对应 [企业Agent设计与问答](enterprise-agent-runtime-design.md)，承接 [意图识别P1](agent-intent-recognition-p1-implementation.md)。改动未提交或部署，意图默认OFF，未改真实模型/伙伴配置、未调用真实模型。仓库既有Workflow/846修改未作为本次Agent实现内容。

2026-10-13 后续已接入多轮状态与结构化结果，详见 [P2 实施记录](agent-runtime-p2-implementation.md)。以下验证数字保留为当轮记录。

随后已实现显式只读续跑与事务认领，最新验证和边界见 [恢复 P3](agent-runtime-p3-recovery-implementation.md)。

## 实际实现

- 意图合同支持内置只读目标之间的静态依赖；执行前检查ready状态，不满足依赖则不调用工具，最多两次选择纠正。计划有目标/工具/依赖/状态/尝试次数。
- 新运行时角色与价格配置。INTENT、EXECUTION_SIMPLE、EXECUTION_COMPLEX、ANSWER，继承同一已配置endpoint/凭据，任务内冻结模型/费率快照。
- AiModelService解析供应商usage，记录元数据并计算可确定的费用。缓存读/写和普通输入分区计价，不重复算reasoning，缺项未知。AI_MODEL_USAGE与消息独立保存。
- 确定性上下文压缩，保留当前条件与最新结果；AGENT_EVIDENCE最多32768字符脱敏归档，消息仅240字符预览。当前任务read_task_evidence或所属会话管理API按位置读取。
- 三个按意图加载的class path业务skill，不改变工具/参数权限。
- 明确confirmed的GLOBAL/伙伴长期指导，含来源、核验时间、TTL与版本，50项/范围，检索6项/6000 UTF-8字节，读取时清理过期项。更新/删除用CAS。
- 内置只读工具特定瞬时故障允许一次100ms后重试；单工具等待min(30秒,剩余总预算)，所有重试仍消耗同一任务预算。草稿/MCP/授权/参数错误不自动重试。
- 服务重启与取消保留已完成进度和证据，将运行目标标中断，不自动重放工具。
- 执行面板兼容可选telemetry，显示实际模型用量、未知费用、价格版本与上下文字节口径；没有新增模型角色/记忆管理表单。

## 新增接口与持久化

前缀/api/admin/ai：GET/PUT /agent/model-policy；GET/PUT /agent/memory；DELETE /agent/memory/{key}（scope、revision）；GET /conversations/{id}/messages/{messageId}/model-usage；GET同任务/evidence/{evidenceId}（offset、limit）。沿用AdminAccessFilter及已有记录表，不新增DDL。证据与用量接口验证消息属于当前会话且是assistant任务。

新增kind：AGENT_MODEL_POLICY、AI_MODEL_USAGE、AGENT_MEMORY、AGENT_EVIDENCE，满足既有kind/id长度。参数化条件删除经领域Repository接口下沉基础设施Mapper。账本/证据全局保留与清理尚未实现。

## 验证

- 前端npm build、lint、typecheck通过；46个测试文件、148项测试全部通过。
- 最终定向Java回归102项通过，0失败/0错误：AgentEnterpriseRuntimeTest、AgentModelUsageTest、AgentMemoryServiceTest、AgentIntentControllerTest、IntentRecognitionServiceTest、IntentExecutionContractTest、EdiAgentIntentIntegrationTest、EdiAgentRuntimeIntegrationTest、AgentRuntimeServiceTest、AiTaskRecoveryServiceTest、AiModelServiceTest、AiLogSanitizerTest。
- 最终完整协议回归：705项app测试，672通过、32跳过，仅1个既有失败：DatabaseConfigurationSecurityTest.devDatabasePasswordRequiresExplicitInjection；0错误，其余模块成功。该检查要求开发数据库密码由环境显式注入，原配置与HEAD一致；未输出/修改凭据，也未禁用检查。
- git diff --check通过。使用JDK17、本地Byte Buddy测试代理、离线Maven依赖、H2、mock模型/假HttpClient和本机模拟协议服务；未连接实际订单伙伴。

验证了实际请求body中的角色模型与output上限、供应商usage解析/缺项和缓存计价、任务配置冻结、依赖顺序、重试次数、压缩/证据回读、会话归属、记忆TTL/版本/范围/容量、重启及取消的进度保留。测试没有测真实模型准确率、延迟、代理收费或Harness性能。

## 仍待实现

RUNNING任务自动resume、心跳续租（P4已实现会话租约与本地写入隔离，P5已实现QUEUED任务outbox派发）、动态fan-out/inputBinding、通用业务验收与重规划、租户资源RBAC、跨节点原子容量/首次创建/设置CAS、账本对账与硬金额限额、长期记忆自动整合与定时全局GC、代码向量/AST/调用图检索和独立编程worker。多轮及分页的当前边界见 P2 记录。
