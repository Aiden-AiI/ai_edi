# P2 优化设计：统一可观测性、体验打磨与 AI 受控业务闭环

> 目标：消除监控数据源割裂与前端边界报错，构建面向运营的 SLA 趋势体系，并将 AI 能力从「静态模板科普」升级为「基于脱敏上下文与实施指南的受控辅助闭环」。

---

## P2-1：统一报文中心与运营 SLA 历史趋势

### 1. 代码现状定位
- `IMPLEMENTATION_STATUS.md` 第 31 行与第 66 行明确指出：数据库 `edi_message` 表与 AS2 文件事件（`edi_as2_event_index`）属于两套割裂的数据源（例如在真实开发库中 `order-sync` 有 7 笔订单，而 `messages` 页数据库报文为 0）；
- [As2Runtime.java](../../../ai-edi-app/src/main/java/com/yt/ai/as2/As2Runtime.java) 仍保留 `allEvents(code)` 全目录扫描逻辑（第 677–691 行），且历史查询缺少跨伙伴全局检索引擎；
- `#/dashboard` 与 `#/monitoring` 当前仅展示即时快照计数与线程池瞬时状态，缺乏历史时序聚合表（因此目前没有长期趋势折线图）。

### 2. 优化设计方案
1. **统一报文检索视图（收敛至 `edi_as2_event_index`）**：
   - 废除旧 `As2Runtime.allEvents` 文件全扫路径，所有入站/出站 AS2 通信、X12 解析、997 回执关联统一写入并索引至 `edi_as2_event_index`（新增组合索引 `(org_id, create_time_ms)`、`(partner_code, doc_type, direction, create_time_ms)`、`po_number` 全文/前缀索引）。
   - 提供跨伙伴全局搜索 API：`GET /api/admin/messages/unified?partner=&direction=&docType=&po=&messageId=&ackStatus=&cursor=&size=`（自动叠加当前主体 `partnerScopes` 过滤）。
   - 前端 `#/messages` 合并为统一列表，展示「通信时间 · 伙伴 · 方向 · 单据类型（850/855/856/846/810/997）· 关联 PO · MDN 状态 · 997 状态」，一行到底，点击展开可直达可读 X12、原始报文字节、MDN/997 往来原文及关联工作流节点日志。
2. **运营 SLA 时序聚合（`edi_metrics_rollup`）**：
   - 新增聚合表 `edi_metrics_rollup(granularity VARCHAR(8), bucket_start BIGINT, partner_code, doc_type, direction, total_count, success_count, failed_count, unconfirmed_count, mdn_p50_ms, mdn_p95_ms, mdn_p99_ms, ack997_p95_ms, push_p95_ms, PRIMARY KEY(granularity, bucket_start, partner_code, doc_type, direction))`。
   - 新增后台每 5 分钟/每小时增量聚合任务（持分布式租约），为 `#/dashboard` 与 `#/monitoring` 供给真实 24 小时 / 7 天 / 30 天吞吐量趋势、MDN/997 耗时分位数及 SLA 达标率曲线。

---

## P2-2：错误契约规范化与前端边界体验打磨

### 1. 代码现状定位（本地运行实测发现的真实问题）
- [ManagementErrorResponses.java](../../../ai-edi-trigger/src/main/java/com/yt/ai/trigger/http/ManagementErrorResponses.java) 第 23–29 行 `legacy(Exception error)` 仅识别了 `AppException`、`MissingServletRequestParameterException`、`IllegalArgumentException`、`IllegalStateException`、`SecurityException`；而各 Service 广泛抛出的 **`NoSuchElementException`**（例如 `PartnerConfigurationService.get()` 找不到伙伴时）被当作未分类异常返回 `0001 未知失败`！
- 当用户切换环境或伙伴被删后，前端 `localStorage` 中缓存的旧 `partnerCode` 会触发多个页面（报文、工作流、订单同步）直接提示「加载失败 / 未知失败」，无法自愈。

### 2. 优化设计方案
1. **统一错误码映射规范化**：
   - 在 `ManagementErrorResponses.legacy(...)` 中区分资源不存在语义：引入轻量领域异常 `ResourceNotFoundException(ResponseCode, detail)` 或使 `PartnerConfigurationService.get()` 抛出 `AppException(ResponseCode.PARTNER_NOT_FOUND)`（业务码 `1001`），对其他 `NoSuchElementException` 返回清晰的 `404` / 明确提示文案，避免吞掉语义报成 `0001 未知失败`。
2. **前端无效伙伴缓存自愈**：
   - 在前端统一 API 层与伙伴上下文 Hook（`usePartnerSelection`）中：一旦识别到业务码 `1001`（交易伙伴不存在），自动清除 `localStorage` 中失效的伙伴编码，重新拉取 `/api/admin/partners` 并平滑选中第一个有效伙伴（若库中尚无伙伴，则展示清晰的「尚未配置交易伙伴，前往创建」引导卡片而非报错）。
3. **伙伴一键接入向导（Onboarding Wizard）**：
   - 在 `#/partners` 提供四步引导式接入面板：**1. 基础档案与 AS2/X12 标识 → 2. 上传伙伴公钥证书（自动解析有效期与指纹） → 3. 连通性就绪度检查（`readiness`）→ 4. 一键生成测试 X12 并发送连通测试（检查 MDN 与 997）**，将新伙伴上线排查耗时从数小时降至分钟级。

---

## P2-3：AI 能力向受控业务闭环演进

> 原则重申：所有 AI 能力均**不直接修改生产数据**，仅作用于「风控预警提示 / 根因辅助归因 / 草稿生成与人工确认（`AgentActionCard`）」；原始报文、价格、邮箱、电话与凭据必须先经过 `DataGovernanceRedactor` 脱敏，并受 `AiGatewayService` 预算与熔断管控。

### 1. 代码现状与瓶颈
- [IncidentAiService.java](../../../ai-edi-app/src/main/java/com/yt/ai/as2/IncidentAiService.java) 第 45–46 行与第 215–218 行当前仅把静态分类描述 `CATALOG`（如「X12 解析或校验失败，需要核对 ISA/GS/ST 封套」）与脱敏后的泛化错误类型喂给模型，模型无法看到具体报错段号（如 `AK3/AK4` 或特定元素位置）与伙伴指南要求，建议较泛化；
- [EdiAgentToolCatalog.java](../../../ai-edi-app/src/main/java/com/yt/ai/as2/EdiAgentToolCatalog.java) 目前仅注册了 10 个工具，缺少对 855/856/846/810 批量检索、异常中心查询、证书到期查询及跨单据对账查询的内置只读工具；
- 850 入单尚无智能风控检查。

### 2. 五项 AI 闭环升级

```mermaid
flowchart LR
    Raw["850 订单 / 997 拒收 / 指南文本"] --> Redact["DataGovernanceRedactor 脱敏"]
    Redact --> Rules["确定性规则引擎 (硬拦截 / 统计基线)"]
    Rules -->|"需解释或疑似风险"| Gateway["AiGatewayService (预算/熔断/脱敏)"]
    Gateway -->|"AI_ON"| Card["生成 AgentActionCard / 诊断结论 / 映射草稿"]
    Rules -->|"AI_OFF / 熔断"| Fallback["纯确定性手册 & 规则拦截结论"]
    Card --> Human["人工确认 / 审批放行 / 发布"]
```

1. **850 入单前智能风控闸门（复刻 846 质量闸门范式）**：
   - **确定性规则层（强制）**：推送内部 REST 接口前，对照伙伴历史 30 天订单均值与规则，拦截「未知 SKU」「单价偏离历史基线 > X%」「单行数量突增 > Y 倍」「收货地址邮编/国家格式明显缺失」。
   - **AI 风险解释层（增强）**：当触发 `WARN` 级疑似异常进入人工待核对队列时，由 `AiGatewayService` 结合脱敏后的差异指标生成中文风险说明与核对建议，运维在「订单同步 / 异常中心」一键「确认放行」或「驳回」。
2. **上下文感知的异常中心根因诊断**：
   - 在触发 `IncidentAiService` 或用户点击异常详情「AI 深度诊断」时，从本地提取**最小化脱敏上下文**：`ErrorCodePlaybook`、997 返回的 `AK3/AK4` 段号与错误码、X12 报错位置脱敏片段（仅保留段结构与占位符）、以及对应伙伴在 `edi_partner_guide` 中的强制段/元素约束。
   - 模型输出精确到「第几段哪个元素违反了伙伴哪条 IG 约束」的修复建议与 `AgentActionCard`（如建议跳转工作流 MAP 或跳转伙伴规则页，点击需二次确认）。
3. **新版实施指南（IG）差异比对与映射辅助**：
   - 支持在伙伴详情页上传新版 X12 样本或指南清单，系统先确定性对比旧版 `PartnerGuideSpec` 与现有 `edi_workflow_mapping` 差异（新增必填段、变更限定符、新增循环）；再调用 AI 自动生成 MAP 规则修改草稿与对应测试输入样本，用户通过现有「测试转换 + 回归用例」验证后人工发布。
4. **SKU / UPC 智能匹配推荐**：
   - 新增 `edi_sku_mapping(partner_code, external_sku, upc, internal_sku, status: SUGGESTED/CONFIRMED, confidence, confirmed_by)`；当 850 入单遇到未维护的伙伴编码/UPC 时，结合历史已映射商品与内部商品名称相似度给出 Top-3 候选，人工确认入库后后续订单全自动确定性命中。
5. **AI 对话 Agent 工具矩阵扩展（`EdiAgentToolCatalog`）**：
   - 只读工具新增：`list_exceptions`（查异常中心待办）、`list_cert_expiry`（查即将过期证书）、`search_confirmations`（查 855）、`search_shipments`（查 856）、`get_inventory_batch`（查 846 批次与闸门）、`get_reconcile_issues`（查跨单据对账差异）。
   - 受控草稿工具增强：`prepare_workflow` 支持 `855 / 856 / 846 / 810` 模板草稿，`prepare_846_gate_decision` 生成放行/拒绝待确认动作卡（必须由有 `EXCEPTION_HANDLE` 权限且覆盖对应 `partnerScopes` 的用户在界面确认执行）。
