# AI-EDI 分阶段优化规划与架构演进路线图（P0 → P1 → P2）

> 本文档基于对 `ai_edi` 当前代码库（截至 Sprint 1–4 与控制面前端重构）的深度调研编写，覆盖从**替代商业 EDI（知行之桥）核心闭环（P0）**、**多实例高可用与平台化（P1）**到**可观测性、体验与 AI 深度提效（P2）**的完整演进蓝图。企业内部 OA/UAA 鉴权对接已有独立方案，按用户安排延后实施，本规划预留解耦边界。

## 1. 现状基线盘点

经过近期迭代，平台已具备以下可运行且经过验证的基础能力：

| 领域 | 当前已落地能力 | 核心实现位置 |
| --- | --- | --- |
| **AS2 协议与安全** | 同步 AS2 收发（<=8MiB）、PKCS12 本方身份、伙伴公钥/IP 白名单/压缩与签密策略、MIC/Original-Message-ID 校验、重复 Message-ID 原回执重放 | `As2Controller.java`、`As2Runtime.java`、`SynchronousAs2Channel.java` |
| **850/855/856/997 业务链路** | 850 AS2 入站→XML/MAP→REST 推送（含并发控制与结果待核对）；855/856 Webhook→MAP→X12→AS2；997 自动生成/解析与超时跟踪 | `Order850Runtime.java`、`Order855Service.java`、`Order856Service.java`、`X12Runtime.java` |
| **846 库存与质量闸门** | 846 Webhook CSV 上传（<=256MiB）、流式 `CSV→XML→MODEL→X12`、流式出站、发送前质量闸门（SKU 骤降/总库存波动/零库存占比阻断与人工放行） | `Inventory846Service.java`、`Inventory846GateService.java` |
| **伙伴指南与 X12 可读化** | 伙伴实施指南（IG）规则管理与校验、`X12DictionaryCatalog` 段/元素字典及可读化 X12 视图 | `PartnerGuideService.java`、`PartnerGuideEvaluator.java`、`ReadableX12View.tsx` |
| **运维治理与 AI 基础设施** | 4 角色 × 4 权限点 RBAC 与审计日志、统一异常中心与安全重放、钉钉告警与证书到期扫描、AI 网关预算/熔断、`DataGovernanceRedactor` 脱敏与 `AI_OFF` 降级 | `RbacInterceptor.java`、`ExceptionHubService.java`、`CertificateExpiryScanner.java`、`AiGatewayService.java` |
| **通用工作流 V1（隔离态）** | 基于 MySQL `gw_v1_*` 表的 DAG 引擎、受控 `HttpConnector`/`As2Connector`、Attempt/Checkpoint 崩溃恢复与人工对账（默认关闭） | `V1WorkflowController.java`、`ReliableWorkflowRunner.java`、`JdbcWorkflowRepository.java` |
| **前端控制台** | React 19 + Vite 控制面 UI（运行概览、订单/确认/发货/库存、工作流、报文、异常、告警、伙伴、AI、治理）随 `ai-edi-app` 一体打包在 8091 端口 | `frontend/ai-edi-frontend/apps/web/src/App.tsx` |

## 2. 优化路线总览（P0 → P1 → P2）

| 优先级 | 编号 | 优化专题 | 核心业务/工程价值 | 主要技术风险 | 前置依赖 | 建议周期 |
| --- | --- | --- | --- | --- | --- | --- |
| **P0** | **P0-1** | **异步 MDN 与大文件流式入站防护** | 解除知行之桥迁移最大协议阻碍；支撑 187MB–500MB 大文件双向传输与异步回执 | 解压炸弹内存防护、回调 SSRF 校验、异步超时状态一致性 | 无 | 2 周 |
| **P0** | **P0-2** | **EDI 810 发票正式生产闭环** | 补全 `850 → 855 → 856 → 810` 完整订单财务链路 | 金额/税费精确重算、与 850/856 三单核对、防止重复开票 | P0-1（若伙伴要求异步 MDN） | 1.5–2 周 |
| **P0** | **P0-3** | **846 邮箱附件（IMAP）自动接入** | 替代知行之桥 `EmailReceive` 人工/定时同步，保留现有 846 质量闸门防线 | 主题多匹配/零匹配误发风险、UID 游标与事务一致性 | 复用 `Inventory846Service` | 1 周 |
| **P0** | **P0-4** | **跨单据全链路自动对账引擎** | 自动发现超时未回 855/856/997、发货/发票量价偏差，形成日清日报 | 历史状态口径统一、海量订单增量扫描性能 | P0-2（810 接入后补齐发票核对） | 1.5 周 |
| **P1** | **P1-1** | **多实例高可用与无状态化（R013）** | 消除 6 处单实例文件锁/内存锁/本地文件绑定，支持多副本零停机发布 | 存量本地 `data/as2` 文件平滑迁移到对象存储、分布式租约抢占 | 无（建议在 P0-1/3 后或同步推进存储抽象） | 2–3 周 |
| **P1** | **P1-2** | **通用工作流 V1 前后端贯通与产品化** | 让新增伙伴/单据（810/860/865）走向配置化而非重复堆代码 | 与现有 850/855/856 专用管道的共存边界、可视化映射交互复杂度 | P1-1（分布锁兼容） | 2 周 |
| **P1** | **P1-3** | **伙伴通信安全与证书运维闭环** | 补齐 AS2 HTTP 认证/mTLS、ECDSA/双证无感轮换、出站 HTTP 响应原文留痕 | 证书双轨切换期间验签兼容性、响应体脱敏存储 | 无 | 1–1.5 周 |
| **P1** | **P1-4** | **独立账号体系与全链路伙伴范围隔离** | 在暂缓 OA 的前提下完善独立注册/审批/持久化会话，修复列表接口越权缺口 | 区分 `LOCAL`/`OA` 命名空间防抢注、空范围 fail-closed | P1-1（持久化会话） | 1.5 周 |
| **P2** | **P2-1** | **统一报文中心与运营 SLA 历史趋势** | 消除 `edi_message` 与 AS2 事件割裂，提供跨伙伴全局检索与真实趋势报表 | 历史事件补齐索引、小时/天聚合任务幂等 | P0-1（含异步 MDN 状态） | 1.5 周 |
| **P2** | **P2-2** | **错误契约规范化与前端边界体验打磨** | 消除无效缓存伙伴导致的「未知失败/加载失败」，降低新伙伴配置门槛 | 保持对外部调用方既有响应信封兼容 | 无 | 0.5–1 周 |
| **P2** | **P2-3** | **AI 能力向受控业务闭环演进** | 落地 850 入单前风控、IG 结合上下文的精准归因、指南差异演进与 SKU 匹配 | 严守脱敏边界与 `AI_OFF` 确定性回退，防止大模型幻觉直接写库 | P0-4、P1-4 | 2–3 周 |

## 3. 演进依赖与推进顺序

```mermaid
flowchart LR
    P01["P0-1 异步 MDN 与流式入站"] --> P02["P0-2 810 发票生产闭环"]
    P01 --> P03["P0-3 846 IMAP 邮箱接入"]
    P02 --> P04["P0-4 跨单据自动对账引擎"]
    P03 --> P04
    P01 --> P11["P1-1 多实例无状态化 R013"]
    P11 --> P12["P1-2 通用工作流 V1 产品化"]
    P11 --> P14["P1-4 独立账号与全链路数据隔离"]
    P13["P1-3 通信安全与证书轮换闭环"] --> P12
    P04 --> P21["P2-1 统一报文中心与 SLA 趋势"]
    P22["P2-2 错误契约与前端体验打磨"] --> P21
    P04 --> P23["P2-3 AI 受控业务闭环"]
    P14 --> P23
```

**推荐落地节奏**：
1. **第一波（替代知行之桥核心闭环）**：并行推进 **P0-1（异步 MDN + 流式入站）** 与 **P2-2（轻量错误码与缓存容错顺手修掉）**，随后推进 **P0-2（810）** + **P0-3（846 IMAP）**，最后以 **P0-4（全链路自动对账）** 收口业务闭环。
2. **第二波（生产高可用与平台化）**：先完成 **P1-1（多实例锁/会话/存储抽象）** 与 **P1-3（证书无感轮换与通信安全）**，再落地 **P1-4（独立账号 + 全量 `partnerScopes` 隔离）** 与 **P1-2（通用工作流 V1 接管配置扩展）**。
3. **第三波（运营提效与智能风控）**：推进 **P2-1（统一报文中心与 SLA 趋势）** 与 **P2-3（850 智能风控、上下文异常诊断与 IG 差异辅助）**。

## 4. 架构与工程质量红线

所有阶段的设计与编码必须严格遵守以下既有工程约束：

1. **DDD 模块依赖方向**：保持 `ai-edi-app → trigger / infrastructure`，`trigger → case → domain → types`，`infrastructure → domain`，领域层与纯策略不依赖 Spring Web / JDBC 实现细节。
2. **双份 DDL 基线与只读启动门禁**：新增表或字段必须同时更新 `ai-edi-infrastructure/src/main/resources/db/*.sql` 与 `docs/dev-ops/mysql/sql/*.sql`，保持 MySQL 8 与 H2（`MODE=MySQL`）双兼容，同步登记至 [SchemaGuard.java](../../../ai-edi-infrastructure/src/main/java/com/yt/ai/infrastructure/dao/SchemaGuard.java) 并通过 `python3 scripts/check-schema-baseline.py`。
3. **零自动重发 `UNCONFIRMED` 铁律**：任何涉及外部 HTTP 推送或 AS2 发送在 commit 后失去确定响应的场景，只能落盘为 `UNCONFIRMED` 并交由人工/对账流程核实，严禁调度器或重试策略自动重发导致重复建单或重复发报文。
4. **AI 能力可退化与最小化脱敏**：所有新接入的 AI 能力必须经过 `AiGatewayService`（限流/预算/熔断）与 `DataGovernanceRedactor`（PII/价格/凭据脱敏），且在 `AI_OFF` 或网关熔断状态下主流程 100% 确定性可用。
5. **零硬编码凭据与回归门禁**：任何新配置文件与代码须通过 `python3 scripts/check-database-secrets.py` 与 `bash scripts/ci.sh`。
6. **OA/UAA 未来兼容预留**：本地认证与 RBAC 表均通过 `auth_source` 字段隔离命名空间，未来重新开启企业 OA/UAA 鉴权时可无缝并存而无需迁移推翻。

## 5. 分阶段详细设计文档

- [P0 优化设计：替代知行之桥核心闭环](./p0-core-edi-closure.md)
- [P1 优化设计：多实例高可用、通用工作流产品化与安全隔离](./p1-ha-and-platform.md)
- [P2 优化设计：统一可观测性、体验打磨与 AI 受控业务闭环](./p2-observability-ux-ai.md)
