# 通用 EDI 工作流设计

基线：b1a373de9b64b4fcfae8fe25f17a5613bc856a43。独立 managed worktree；原工作区 clean，未覆盖或合并 SQL 专项。

## 源码调查与能力矩阵

- WorkflowDesignController / WorkflowDesignService / WorkflowRepository：已有草稿 CAS、发布与伙伴校验；没有不可变历史 revision registry。WorkflowExecutionAdapter 按 documentType 注册且 activate 绑定专用 Service。
- WorkflowGraphPolicy.executionOrder：仅单入口单出口链，明确拒绝分支和合并。现有能力是定义管理与专用执行适配（B/C），不是通用 DAG（D）。WorkflowAdapters 注册 850/855/856/846 固定端口链。
- WorkflowEditor.tsx：真实 XYFlow、节点添加/拖动/连接、删除、属性、保存、校验、发布；MAP 配置走专用工作流 API，无任意 DAG 测试或节点运行状态。
- StaediTranslationService：流式 StAEDI 解析/写出，ISA/GS/ST/SE/GE/IEA、重复段、复合元素、多事务模型可复用；现有 parse 没有业务 loop schema 关联，不能称完整通用 loop 验证。
- ITranslationService.wrapOutbound 使用 EdiEnum.DocType 限定交易集。新增通用生成直接组装既有 X12Interchange / Group / Transaction 并调用 writeTo，不扩展 enum、不新增 Invoice810Service。
- As2Runtime / SynchronousAs2Channel / As2FileStore 已有受控发送、证书、MIC/MDN 和文件证据。现有 Order855/856 Job/Attempt、Inventory846 和 OutboundSendPolicy 有 owner/CAS/租约，不应旁路或复制。当前通用引擎仅 Mock，不把普通 HTTP 当 AS2。
- 原 MySQL 工作流表管理设计，专用 Job 表不适合塞入任意节点运行。首轮独立测试文件 store，不建立另一套生产 poller；MySQL 通用表仅迁移设计草案，未经原生 MySQL 8 验证不启用。
- 原始文件引用与端口日志已有实现。新增测试 store 保存 artifact 引用，节点证据只存引用，限制请求与制品大小。
- docs/code-review/final-dev-review.md：整体冻结 BLOCKED，R013 暂缓、R015/R022 SQL、R016–R018 合同、R021整合仍有缺口。R019 旧消费者默认关闭（prod 显式 shadow=true 例外）、R020 无状态 OutboundSendPolicy 与 75 分钟预算必须保持。此任务不改变旧 issue 状态。

## 模型与边界

Workflow Definition 包含 code/name/description/direction/partner/transactionSet/x12Version/usageIndicator/nodes/edges。Draft CAS revision；保存也要求通过后端静态校验（暂不保存不完整 DAG）；校验状态 VALIDATED；发布冻结 snapshot，运行引用确切 revision。DISABLED 禁止新运行，历史仍可读。独立 enabled 标志在编辑草稿后仍保留停用状态，发布才显式恢复启用。
Node registry 唯一 type -> handler；配置逐 handler 严格校验，未知类型或字段拒绝。上下文为 executionId、nodeId、workflow snapshot、trigger、声明的前驱输出；JSON 在边界复制，禁止全局数据交换。输入/输出以 artifact 引用持久化。

拓扑序串行执行 DAG：一个 trigger 根、无环、节点/边数量限制。Condition 输出明确选中端口 true/false。所有前驱 settled 后，至少一个激活成功边才运行；全部未激活则 SKIPPED 并传播。单前驱直接传值，多前驱合并为节点 ID -> output 对象，避免隐式覆盖。非 SUCCESS 终止整次执行并 SKIPPED 下游，RETRYABLE/WAITING_EXTERNAL/UNCONFIRMED 均不自动重发。

```mermaid
sequenceDiagram
 participant API as Admin API
 participant S as Revision Store
 participant E as DAG Engine
 participant N as Node Registry
 API->>S: CAS save + static validate
 API->>S: publish immutable revision
 API->>S: reserve workflow/revision/idempotencyKey
 S-->>API: existing execution or new RUNNING
 API->>E: fixed published snapshot + trigger reference
 loop topology
 E->>S: persist node RUNNING + input reference
 E->>N: execute declared handler
 N-->>E: result/status/branch/output
 E->>S: persist node result + output reference
 end
 E->>S: terminal execution
```

## 安全与可靠性

独立 edi.generic-workflow.enabled 默认 false；所有端点在 /api/admin 下受现有 AdminAccessFilter 保护。Webhook 测试端点也是 admin，不增加匿名公网入口。仅 T、OUTBOUND、004010 测试 envelope；connector registry 仅 mock-as2 的成功/失败/不确定测试实例。配置不接受 URL/明文 secret，未实现生产 HTTP/AS2 handler，避免 SSRF 与重复发送。

文件 store 启动持有进程级文件锁，原子 rename；单实例、串行执行。运行预留先于节点执行；重复 key 返回同一实例，payload 不同冲突。重启读取 RUNNING 转为 UNCONFIRMED，保留证据、禁止自动恢复发送。不提供自动重试/恢复或对账写接口。不宣称 distributed CAS、fsync durable commit、75m 网络 deadline 或生产就绪。

## Schema/Mapping

Schema registry 用明确 id + revision 不可变文件，工作流节点引用 pinned schema。Schema 分三层：X12 测试结构、伙伴 IG（本轮未提供）、内部 Mapping。JSON validation 是 fail-closed 子集（object/array/string/number/integer/boolean/null, required/properties/items/min/max/enum/length），未知 keyword 拒绝，不称完整 JSON Schema 实现。
EDI 测试结构表达有序 segment/loop、occurs、元素 required/type/length/enum，支持 repeated loop；composite 通用 schema 和任意 qualifier 选择后续迭代。Mapping 为 JSON Pointer、常量、默认值、required、decimal/integer/string、精确 decimal scale、日期重排、lookup 和条件赋值、数组递归，无脚本或反射。

## 验证范围

先失败测试证明 DAG/cycle/branch/error/version/幂等保护，再配置 810 多行+税费，既有 StAEDI 写出与解析交叉检查，Mock 三种发送结果。运行全模块 Java 回归及前端 build/lint/typecheck/tests。SQL 原生验证、生产租约恢复、真实伙伴 IG、真实 AS2/MIC 联调未完成前，只验收隔离测试平台。

810 参考：[X12 Basic Invoice](https://x12.org/examples/004010x348/example-01-basic-invoice)、[SAP 004010 implementation guide](https://help.sap.com/doc/sap-business-network-x12-in810-4010-inbound/cloud/en-US/SAP%20Business%20Network%20X12%20IN810%204010%20Inbound.pdf)。样例数据自建，无伙伴合同声明。
