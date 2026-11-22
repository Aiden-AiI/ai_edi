---
name: edi-workflow-doc-integration
description: >-
  Guide for extending, configuring, or troubleshooting EDI document workflows
  (850, 855, 856, 846, 997, generic workflow) and ports (AS2, X12, MAP, Webhook, REST)
  in ai-edi. Use when implementing new document executors, debugging MDN/997 correlation,
  handling large 846 files, or modifying workflow port logs and mapping isolation.
---

# EDI 单据链路与工作流端口扩展指南

本 Skill 梳理 `ai-edi` 中 850 / 855 / 856 / 846 / 997 单据链路、可组装工作流及各端口（AS2 / X12 / MAP / Webhook / REST）的核心不变量与排障路径。

参考文档：
- 工作流与通用 MAP：[docs/workflow-builder.md](../../../docs/workflow-builder.md)
- 846 大文件库存同步：[docs/846-inventory.md](../../../docs/846-inventory.md)
- AS2 / 850 / 855 / 856 / 997 / Webhook 联调：`docs/as2-interop/`

## 1. 现有链路与端口职责

- **850（采购订单，入站）**：`AS2 接收 -> X12 解析 -> MAP 映射 -> REST 推送分销平台`
- **855（订单确认，出站）**：`Webhook (OrderConfirmation JSON) -> MAP 业务段 -> X12 信封 -> AS2 发送`
- **856（ASN 标发，出站）**：`Webhook (ASN JSON) -> MAP 包裹/商品嵌套映射 -> X12 -> AS2`
- **846（库存同步，出站）**：`Webhook 上传 CSV (上限 256MiB) -> 异步 CSV -> MAP -> X12 -> AS2`
- **997（功能确认，双向）**：所有 X12 出站单据共享跟踪（等待/接受/拒绝/部分接受/超时），回传走同一 AS2 接收入口。

## 2. 必须遵守的业务与技术不变量

1. **配置隔离与草稿分离**：
   - 交易伙伴配置保存 AS2、X12、证书等共用参数；
   - MAP 来源/目标模板、映射规则与版本保存在 `edi_workflow_mapping` 表，按 **伙伴 + 工作流** 隔离；
   - 工作流草稿与已发布运行版本分离；发布工作流**不得**自动开启业务接收或自动发送。
2. **大文件流式处理（尤其 846）**：
   - 单份 846 可达 187MB+，必须流式执行 CSV 读取、MAP 转换、X12 生成与 AS2 加密/签名/压缩；
   - 报文原文与原始 MDN MIME 存档到 `data/as2/` 持久化目录，数据库仅记录元数据、状态与索引；
   - 缺失的历史回执或中间报文**不得**重新生成。
3. **MDN 与 997 严格分离**：
   - MDN 仅代表 AS2 传输层送达；997 代表 X12 语法/业务层确认；
   - 绝不把 MDN 状态当作 997 状态，绝不对 997 再回复 997。
4. **幂等与防覆盖**：
   - 850/855/856/846 保持持久化去重、租约/行锁与防重复发送；
   - 已冻结的历史确认/发货报文保持原版本，不随后续 MAP 变更而改写。
5. **Webhook 安全边界**：
   - 鉴权使用 `Authorization: Bearer <Webhook令牌>`，接收成功返回 `202`；
   - 来源 IP 基于 Socket 地址判定，仅信任 `edi.webhook.trusted-proxies` 指定的代理转发头（`server.forward-headers-strategy: none`）。

## 3. 扩展新单据或端口的检查清单

1. **领域与持久层**：先在 `ai-edi-domain` 定义状态模型与仓储接口，在 `ai-edi-infrastructure` 落 Mapper 与 SQL，并同步 `docs/dev-ops/mysql/sql/`。
2. **执行器与工作流校验**：在工作流校验器中明确允许的端口拓扑与方向（例如 X12 方向随工作流保存：850 接收解析，855/856/846 发送生成）。
3. **归档与端口输入/输出日志**：确保新端口写入存档与端口日志索引，支持前端按订单号、关键词、Message-ID 检索及原文下载。
4. **协议回归**：涉及收发、信封、MDN/997 或 Webhook 安全改动，必须运行 `./scripts/test-java.sh protocol`。
