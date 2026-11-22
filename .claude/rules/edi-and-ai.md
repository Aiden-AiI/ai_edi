---
paths:
  - "ai-edi-app/src/main/java/com/yt/ai/as2/**/*.java"
  - "ai-edi-app/src/main/java/com/yt/ai/order855/**/*.java"
  - "ai-edi-app/src/main/java/com/yt/ai/order856/**/*.java"
  - "ai-edi-app/src/main/java/com/yt/ai/inventory846/**/*.java"
  - "ai-edi-app/src/main/java/com/yt/ai/webhook/**/*.java"
  - "ai-edi-app/src/main/java/com/yt/ai/workflow/**/*.java"
  - "ai-edi-app/src/main/java/com/yt/ai/genericworkflow/**/*.java"
  - "ai-edi-app/src/main/java/com/yt/ai/prompt/**/*.java"
  - "ai-edi-app/src/main/resources/prompts/**/*.md"
  - "ai-edi-app/src/main/resources/agent-skills/**/*.md"
  - "ai-edi-domain/src/main/java/com/yt/ai/domain/ai/**/*.java"
  - "ai-edi-domain/src/main/java/com/yt/ai/domain/as2/**/*.java"
  - "ai-edi-domain/src/main/java/com/yt/ai/domain/x12/**/*.java"
  - "ai-edi-domain/src/main/java/com/yt/ai/domain/mapping/**/*.java"
---

# EDI Protocol, Security & AI Rules

## EDI Core & Streaming

- 主流程（AS2 收发、X12 解析生成、MAP 映射、控制号、997/MDN）必须由确定性规则引擎完成，不依赖 AI。
- 846 库存同步单文件可达 187MB+（默认上传上限 256MiB）：AS2 加密/签名/压缩、CSV/MAP/X12 读写必须流式处理，禁止整份报文读入内存。
- 报文原文持久化到 `data/as2/`（`EDI_AS2_DATA_DIR`）或归档存储，数据库仅保存元数据、索引与关联关系。
- MDN（传输层回执）与 997（X12 功能确认）必须独立记录与展示：不把 MDN 当作 997，且不对 997 再回 997。
- 855/856/846 的 Webhook 接收与自动发送默认关闭；历史已冻结报文保持原版本，不随后续映射修改而被改写。

## Security & Webhook

- 密钥密码（`EDI_AS2_KEYSTORE_PASSWORD`）、管理令牌（`EDI_AS2_ADMIN_TOKEN`）、Webhook 令牌和模型 API Key 不入库、不返回前端、不写入提示词示例或测试样本。
- `server.forward-headers-strategy` 保持 `none`；Webhook 来源 IP 必须先取 Socket 地址，仅对 `edi.webhook.trusted-proxies` 显式信任的代理读取 `X-Forwarded-For`。
- 协议测试只能使用本地端口、临时证书和 H2，严禁向真实分销商发送报文。

## Prompts & Agent Runtime

- 所有运行时提示词集中在 `ai-edi-app/src/main/resources/prompts/`（UTF-8 Markdown），由 `com.yt.ai.prompt.PromptCatalog` 统一注册、启动校验（非空、变量匹配、<=32KiB）与渲染。
- 业务代码调用 `PromptCatalog.XXX.text()` 或 `render(Map.of(...))`，不在 Java 类中硬编码大段提示词，也不接受外部路径或用户传入 ID 动态加载系统提示词。
- 模板变量使用 `{{camelCase}}`，与 `PromptCatalog` 变量白名单逐字一致；新增/删除变量须同时更新模板、注册项与调用方。
- 业务 Skill 位于 `ai-edi-app/src/main/resources/agent-skills/`，由 `AgentSkillCatalog` 按意图加载；Skill 只能补充领域步骤，不得授予权限、绕过执行合同或注册工具。
- AI 数据最小化：仅向模型提交脱敏后的结构化摘要、差异或错误上下文；配置草稿、生产启用和重发操作必须由人工确认后走确定性服务执行。
- 涉及提示词或 Agent 修改时，必须运行 `PromptCatalogTest`、`PromptWiringTest` 及相关 Agent 回归测试。
