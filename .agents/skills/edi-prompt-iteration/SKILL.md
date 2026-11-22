---
name: edi-prompt-iteration
description: >-
  Workflow for adding, editing, or optimizing AI prompt templates in
  ai-edi-app/src/main/resources/prompts/, PromptCatalog registrations, and runtime
  agent-skills in ai-edi-app/src/main/resources/agent-skills/. Use whenever touching
  LLM prompts, intent recognition, mapping AI, incident analysis, or agent runtime behavior.
---

# EDI 提示词与 Agent Skill 迭代指南

本 Skill 规范 `ai-edi` 中运行时提示词与业务 Agent Skill 的修改、约束检查与回归验证。完整规范见 [docs/prompt-management.md](../../../docs/prompt-management.md)。

## 1. 资源目录与注册边界

- 运行时提示词：`ai-edi-app/src/main/resources/prompts/`（UTF-8 Markdown，按 `agent/`、`intent/`、`planner/`、`mapping/`、`activity/`、`incident/`、`connection/` 分目录）。
- 唯一注册入口：`com.yt.ai.prompt.PromptCatalog`（维护稳定 ID、classpath 路径、变量白名单与 SHA-256 `fingerprint()`）。
- 业务 Agent Skill：`ai-edi-app/src/main/resources/agent-skills/`，由 `AgentSkillCatalog` 按意图加载。
- Maven 对 `prompts/**` 与 `agent-skills/**` 关闭资源过滤，防止构建属性替换内容。

## 2. 修改提示词的标准流程

1. **禁止硬编码与动态路径**：业务代码只调用 `PromptCatalog.XXX.text()` 或 `render(Map.of(...))`，不接收外部文件路径或用户传入的提示词 ID。
2. **变量白名单同步**：
   - 模板变量格式固定为 `{{camelCase}}`；
   - 新增或删除变量必须同时更新：Markdown 模板、`PromptCatalog` 注册项、Java 调用方；
   - 渲染器会拒绝缺失、多余或 `null` 变量，并做单次字面替换（不递归、不转义 JSON，JSON/XML 由调用方序列化）。
3. **大小与安全红线**：
   - 单个注册模板不得超过 `32KiB`（启动自动校验）；
   - 示例中严禁放入真实客户报文、订单敏感信息、密码、Token 或 API Key；
   - 业务 Skill 不得授予权限、注册工具或覆盖系统执行合同。
4. **保留核心业务约束**：
   - 意图识别：区分当前请求与历史背景，不编造后端不支持的字段；
   - 映射生成：仅使用后端允许的 `transform` 列表与合法 XPath；
   - 故障/收发分析：标注 `UNCONFIRMED` 核对要求、OMS 终态一律待核对、禁止编造根因；
   - 草稿与执行边界：AI 仅生成草稿，配置保存/发布/重发必须经人工确认后由确定性服务执行。

## 3. 必跑本地回归测试

锁定 JDK 17，执行完整提示词与 Agent 回归（不调用真实模型）：

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 17)
mvn -o -pl ai-edi-app -am -DskipFrontend=true \
  -Dtest=PromptCatalogTest,PromptWiringTest,AgentRuntimeServiceTest,AgentEnterpriseRuntimeTest,AgentModelUsageTest,IntentRecognitionServiceTest,IntentExecutionContractTest,EdiAgentIntentIntegrationTest,EdiAgentRuntimeIntegrationTest,EdiAgentDraftApplicationTest,MappingAiControllerTest,GenericXmlMappingEngineTest,AiActivityExecutionTest,AiActivityAutomaticTest,AiModelServiceTest,AiWorkbenchTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

若沙箱环境禁止 Mockito 动态附加代理，追加：
`-DargLine=-javaagent:/absolute/path/to/byte-buddy-agent.jar`

## 4. 真实模型对照评估（可选）

单元测试通过仅验证结构、变量、权限与协议，不代表语义效果提升。涉及关键提示词改写时，使用合成/脱敏样例对照评估：
- `ai-edi-app/src/test/resources/prompts/evaluation-cases.jsonl`
- `ai-edi-app/src/test/resources/agent-intent/p1-gold-cases.jsonl`

记录修改前后的模型配置、提示词 `fingerprint()` 与输出对比，修改后的模板、注册项与回归用例一并提交。
