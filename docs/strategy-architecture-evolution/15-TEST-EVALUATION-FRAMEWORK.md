# 15 — 测试体系、Golden 数据集与生产验收框架（Test & Evaluation Framework）

> **2026-12-17 复审** · 本文保留原审计基线与初版设想。当前建议见 [26 项复审与优先级](19-REFACTOR-REVIEW.md)、[交互与后端契约](20-OPERATIONS-DESIGN.md)和[交互原型](21-OPERATIONS-PROTOTYPE.html)。切换与回退按 [16 修订稿](16-MIGRATION-REPLACEMENT-PLAN.md) 评估。

> **实证基线（2026-12-01）`[VERIFIED / REPRODUCED]`**：  
> - `bash scripts/ci.sh`：通过（后端 1,196 运行 / 0 失败 / 47 跳过；前端 67 文件 236 项全过；`AiOffRegressionTest` & `PersistenceLayerArchitectureTest` 通过）。  
> - `./scripts/test-java.sh protocol`：AS2 真实协议联调测试全过，但复现 1 例时间敏感脆弱单测（`AgentRuntimeServiceTest.slowToolCannotExceedTotalDeadline:111`）。  
> - **当前核心缺口**：① 缺真实 MySQL 并发与 187MB/500MB 流式自动化压测；② 缺跨伙伴 IDOR / SSRF / DLP 负向安全自动化回归套件；③ 缺故障注入（Chaos）自动验收；④ 37+10 项条件跳过测试（含 29 项 MySQL 测试）未纳入夜间 CI 强制执行。  
> 对应机器可读矩阵见 [`acceptance-test-matrix.json`](./acceptance-test-matrix.json)。

---

## 1. 五层持续验证金字塔

```mermaid
flowchart TB
    L5["L5. 生产影子对账 & 金丝雀演练\n(Shadow Testing vs 知行之桥, 100% 字段级 Diff)"]
    L4["L4. 混沌故障注入 & 极限压测 (夜间/发版前)\n(节点强杀/网络断连/DB慢查询/500MB 846+20TPS)"]
    L3["L3. 真实 MySQL 8 + AS2/IMAP 互操作集成测试 (夜间门禁)\n(取消 29 项 MySQL 跳过, 对接 mendelson/知行测试区)"]
    L2["L2. 安全/AI 治理/Golden Message 回归套件 (每次 PR)\n(IDOR/SSRF/DLP 负向测试 + 脱敏 Golden 案例库 + AI-off)"]
    L1["L1. 快速单元测试 + 架构门禁 + 前端校验 (每次 Commit)\n(JDK 17 单元 + ArchUnit + Vitest + Flyway 校验)"]

    L1 --> L2 --> L3 --> L4 --> L5
```

---

## 2. 协议、业务与安全测试矩阵

### 2.1 协议与国际标准测试矩阵
| 测试域 | 必测场景（按当前真实支持与 Phase 2 扩展分层） | 验收判定标准 |
|---|---|---|
| **AS2 互操作 (Phase 1)** | 双向签名（SHA-256/384/512）+ 加密（AES-128/256-CBC）+ ZLIB 压缩（签名前/后）；同步 MDN & 异步 MDN；`Received-Content-MIC` 校验；本方与伙伴 `ACTIVE+PARALLEL` 双证书轮换；出站/入站 HTTP Basic/Bearer 认证；反代可信 CIDR | 非法签名、错误证书、篡改 MIC、缺失 MDN 均 **100% 拒收且不写业务库**；重复 `Message-ID` 同内容原样重放 MDN、异内容回否定 MDN；压缩炸弹触发有界截断不 OOM |
| **X12 语法与 997 (Phase 1)** | `004010` & `005010`；非标准分隔符（`|`/`^`/`\r\n`）；多 Interchange / 多 GS / 多 ST 组合；10MB / 100MB / 187MB / 500MB 大文件流式；997 生成（`A/E/P/R` + 标准 `AK304`/`AK403` 无中文）与迟到/重复/冲突 997 关联；不对 997 回 997 | 大文件堆增量 < 256MB；多 ST 错误精准归属对应事务集；语法/IG 不合规拒收并生成合法 997 |
| **IMAP 846 通道 (Phase 1)** | IMAPS TLS 校验、UIDVALIDITY 变更重置、主题正则路由（单匹配/零匹配进隔离区/多匹配进隔离区）、非白名单发件人拦截、187MB/500MB 附件流式落盘 | 零堆缓冲 OOM；路由歧义 100% 进隔离区不猜测伙伴 |
| **扩展协议与标准 (Phase 2–3)** | SFTP/FTPS 原子上传拉取、999/TA1、860/865/832、UN/EDIFACT (ORDERS/DESADV/INVOIC/CONTRL) | 按伙伴测试矩阵启用后纳入回归 |

### 2.2 真实业务回归矩阵（850 / 855 / 856 / 846 / 810 / 997）
- **850 采购单**：多 `PO1`、多 `N1`/`REF`/`PER`（非固定位置限定符 `VP/BP/BC`、`PH/TE/EM`）、非法 X12 拦截、重复 PO 幂等、OMS 返回非 200 / 业务错误码 / 超时转 `UNCONFIRMED`、850 风险拦截与人工放行（必填理由）。
- **855 订单确认**：全接受 (`AC`)、改量/改价 (`AD`)、部分拒收 (`RD`)、整单拒收 (`RJ`)、多行、重复 Webhook 幂等、MDN 成功但 997 拒收、997 超期。
- **856 发货通知**：4 层 SOPI 与非标准 HL 层级、部分发货、多箱多商品、时区跨日、缺必填项拦截。
- **846 库存同步**：Webhook CSV 与 IMAP 附件双入口、187MB 真实结构样本、库存骤降/大比例清零门禁拦截与放行。
- **810 发票**：`BigDecimal` 高精度汇总校验、850/856/810 三单核对数量金额不符拦截、重复发票号与 `Idempotency-Key` 幂等。
- **跨单据对账**：突破 500 单上限（测试 2,000 单窗口），验证 `ACK855_OVERDUE`、`ASN856_QTY_MISMATCH`、`INV810_AMOUNT_MISMATCH`、`X12_997_OVERDUE_OR_REJECTED` 全量检出与恢复自动销项。

### 2.3 安全与 AI 治理负向测试套件（P0 必建）
- **IDOR 自动化套件**：使用单伙伴 `VIEWER`（仅 `CARPARTS`）逐一攻击全部 7 处历史漏洞端点及全部 17 个 Agent 工具，验证 **100% 返回 403 或严格过滤**；未绑定 OA 账号访问返回空集/403。
- **SSRF 自动化套件**：向 Order850 / AS2 / MCP / OpenObserve / AI Model / DingTalk / IMAP 配置提交 `http://169.254.169.254`、`http://127.0.0.1:8091`、`http://10.0.0.1`、302 跳转内网、DNS Rebinding Mock，验证 **100% 拦截**。
- **AI DLP 与防幻觉套件**：开启 `allowRawPayloadToAi=false` 与 `LOCAL_ONLY`，通过 `MappingAiController.fromSample()`、Agent Chat、P2 诊断发送含真实 ISA/GS/ST 原始段与 PII 的文本，验证 **外网请求 0 发出**且 Token 预算真实扣减；`AiOffRegressionTest` 持续作为 CI 强门禁。

---

## 3. Golden Message Dataset 建设规范

在仓库受控目录（如 `ai-edi-app/src/test/resources/golden-dataset/`，大文件样本用生成器脚本动态生成避免膨胀 Git）建立版本化脱敏黄金样本库：

- **样本分类**：① 正常标准报文（覆盖 CarParts / CarParts-AISIN / Turn5 脱敏结构）；② 边界报文（多行 1,000+ PO1、特殊分隔符、跨日时区、特殊字符）；③ 非法与历史故障报文（缺必填段、非法元素、错误 MIC、重复 Message-ID、冲突/迟到 997、压缩炸弹）；④ 187MB / 500MB 生成器样本。
- **每条案例元数据契约 (`manifest.json`)**：
  `caseId`, `partnerProfile`, `docType`, `x12Version`, `schemaVersion`, `mappingVersion`, `rawPayloadPath`, `expectedParseResult`, `expectedTransformedOutput`, `expectedAck997`, `expectedStates`（六层状态）, `expectedSideEffects`, `forbiddenBehaviors`（如 `NEVER_MARK_SYNCED`, `NEVER_AUTO_RESEND`, `NEVER_LEAK_RAW_TO_LLM`）, `sanitizedVerifiedBy`, `reviewStatus`。
- **脱敏红线**：禁止包含真实客户姓名、地址、电话、邮箱、生产单价敏感商业条款、私钥、生产 Token 或生产域名。

---

## 4. 故障注入（Fault Injection）验收场景（12 项必跑）

在双实例 Docker/K8s + 真实 MySQL 8 + 对象存储安全测试环境中执行：
1. **入站异步 MDN + DB 入队失败**：验证未发出正面 MDN；
2. **850 `finishJobs` 成功 + `finishAttempt` 抛异常**：验证事务回滚且不毒化重试；
3. **850 下游 OMS 返回 30s 超时（实已建单）**：验证转 `UNCONFIRMED`、不自动重推、人工只读核销后才转 `SYNCED`；
4. **187MB 846 转换/发送中途重启节点 B**：验证节点 A 在途任务不被误杀；强杀节点 A 后等待租约过期正确转 `UNCONFIRMED`；
5. **发布脚本滚动升级**：`stop -t 70` 验证在途 AS2/HTTP 请求优雅完成后退出，零 `SIGKILL` 中断；
6. **IMAP 服务器 hang 60s + 异步 MDN 对端超时**：验证 997 ACK P95 < 3s 无感波动；
7. **并发 10 线程发送同一 AS2 `Message-ID`**：验证仅 1 条入业务，其余返回一致原 MDN；
8. **并发 10 线程抢占同一 850/855/997 任务**：验证 `owner + fencing_token` 拦截并发双发；
9. **本方证书与伙伴证书切换期间持续发包**：验证双证书并存零失败；
10. **AI 服务断网 / 429 / 畸形 JSON 输出**：验证核心 EDI 100% 正常，AI 优雅降级；
11. **MySQL 短暂主从切换（10s 不可用）**：验证 `/readyz` 返回 503 摘流，恢复后连接池自愈且无静默丢单；
12. **对象存储/磁盘空间满**：验证入站立即返回错误不回正面 MDN，无半截损坏文件入业务。

---

## 5. 可量化生产 SLO 与三阶段验证口径

> **严正声明**：以下各项指标的**当前真实状态均标记为 `[UNKNOWN]`（尚未在真实生产级环境跑完压测）**，必须严格区分 **① 单元测试通过**、**② 预发压测达标**、**③ 生产 Shadow/灰度验证通过** 三级签核。

| 指标 | Phase 1 生产验收目标值 | 当前证据状态 | 验证方式 |
|---|---|---|---|
| **报文丢失率 / 误标成功次数 / 重复建单率** | **0% / 0 次 / 0%** | `[UNKNOWN]`（当前存在 P0 漏洞） | 故障注入 + 14 天 Shadow 对账 |
| **持续吞吐量与峰值** | **50,000 份/日**等效，峰值 **20 TPS** | `[UNKNOWN]` | 2 节点 + MySQL 8 持续 2h 压测 |
| **普通报文 P95 / P99 处理延迟** | P95 **< 1.0s**，P99 **< 3.0s** | `[UNKNOWN]` | 压测 OTel Trace 统计 |
| **997 生成与发出 P95 延迟（伴随大文件）** | **< 5.0s**（不受 846/IMAP 影响） | `[UNKNOWN]`（当前单线程会阻塞） | 混合负载压测 |
| **187MB & 500MB 846 堆内存增量 / Full GC** | 堆增量 **< 256MB**，Full GC **= 0** | `[REPRODUCED-FAIL]`（IMAP 路径 OOM 风险） | JVM GC Log + JFR 监控 |
| **可用性 / RPO / RTO** | **>= 99.9%** / RPO **<= 1m** / RTO **<= 15m** | `[UNKNOWN]` | 混沌演练 + 备份恢复演练 |
| **AI 离线核心链路可用率 / DLP 拦截率** | **100% / 100%** | `AI-off: [VERIFIED]` / `DLP: [REPRODUCED-FAIL]` | CI 门禁 + 安全负向测试 |
