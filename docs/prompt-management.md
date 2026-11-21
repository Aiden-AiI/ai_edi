# 提示词管理与优化

## 资源和调用

运行时提示词位于 `ai-edi-app/src/main/resources/prompts/`，使用UTF-8 Markdown文件，按业务场景分目录：

- `agent/`：执行系统协议、每轮输入、会话背景、执行合同、长期记忆边界、工具证据说明及补正提示。
- `intent/`：意图识别系统协议、当前请求输入和格式修复。
- `planner/`：兼容旧规划路径的动作协议及输入。
- `mapping/`：XML/850映射系统协议、规则修改、样本推断。
- `activity/`：近期收发分析；用户消息由脱敏证据对象直接序列化，不需要文字模板。
- `incident/`：故障诊断系统协议和摘要输入。
- `connection/`：模型连接测试。

业务Skill仍在 `resources/agent-skills/`，由 `AgentSkillCatalog` 按意图加载；它们受到系统权限与执行合同约束，不能授予权限或注册工具。

`com.yt.ai.prompt.PromptCatalog` 是提示词ID、资源路径和变量白名单的唯一注册入口。业务代码调用 `text()` 或 `render(Map.of(...))`，不保存大段指令字符串。不使用外部文件路径或用户提供的提示词ID选择系统指令。

```java
String prompt = PromptCatalog.INTENT_USER.render(Map.of(
    "request", json.writeValueAsString(request),
    "partner", json.writeValueAsString(selectedPartner)));
```

模板变量使用 `{{camelCase}}`，与注册项逐字对应；新增或删除变量必须同时更新模板、注册项和调用方。渲染会拒绝缺失、多余或null变量。变量按字面单次插入，不进行递归替换或表达式求值，用户输入中的双花括号、反斜杠和美元符号会保留。JSON/XML由调用方序列化；模板渲染本身不提供JSON转义，也不替代模型输出校验或工具授权。

资源通过classpath读取，支持打包JAR；启动时校验全部注册资源是否存在、非空、变量匹配且不超过32KiB。加载后缓存到进程内，修改文件后需要重新构建并重启。Maven对 `prompts/**` 和 `agent-skills/**` 关闭资源过滤，避免构建属性替换提示词内容。

## 本次优化依据与范围

参考 [prompt-optimizer](https://github.com/linshenkx/prompt-optimizer) 的以下内置模板（阅读日期：2026-10-13）：

- [analytical-optimize，模板元数据版本2.1.0](https://github.com/linshenkx/prompt-optimizer/blob/develop/packages/core/src/services/template/default-templates/optimize/analytical-optimize.ts)：分析目标、约束、流程与输出结构，保留变量。
- [output-format-optimize，模板元数据版本1.3.0](https://github.com/linshenkx/prompt-optimizer/blob/develop/packages/core/src/services/template/default-templates/optimize/output-format-optimize.ts)：明确输出协议、类型及示例，保留变量。

本次将上述方法应用到项目实际约束，进行文本审阅和改写；未调用prompt-optimizer服务或真实模型做自动优化、效果评分或A/B实验。它不是应用运行时依赖。

具体修改：

- Agent分清当前目标、历史背景、工具证据与执行合同；按流程选择工具，明确单轮JSON协议和部分完成答复。
- 意图识别分开输出协议、槽位白名单、原文证据和边界示例；明确选择的伙伴不是CURRENT_USER证据，绝对时间不增加后端不支持的字段。
- 旧规划器增加合法JSON示例，替换容易诱发无引号JSON的伪格式；保留缺项由程序处理和草稿权限边界。
- 映射统一允许的transform列表，补齐原文已经说明的数组转换；区分通用XML与850专有结构，明确动态值、模板覆盖和XPath限制。
- 收发分析保留当前HTTP状态优先、历史尝试独立、抽样限制和OMS终态一律待核对。
- 故障诊断区分实际摘要与通用背景，保留X12字段关系、UNCONFIRMED核对要求、禁止编造根因和600字限制。

## 迭代与版本管理

稳定ID为注册项名称；Git提交记录保存内容版本、审阅和回滚历史。`fingerprint()` 返回加载后文本的SHA-256，便于识别具体文本版本。相同ID的内容变化也会改变指纹。目前不新增数据库、在线编辑器或热更新入口。

修改提示词时：

1. 编辑对应Markdown，记录修改目的及期望修复的失败样例。不要在示例中放真实客户报文或凭据。
2. 如需使用prompt-optimizer，将系统提示词与用户模板分别导入对应优化模式，保留全部变量、字段白名单、权限边界和输出协议；用户模板测试时用脱敏或合成变量填充。
3. 对比优化前后的业务约束，重点检查JSON枚举、字段类型、XPath限制、当前请求优先、原文证据和OMS结论限制。不得照搬优化器生成但应用不支持的能力或字段。
4. 运行下面的本地回归。JSON解析、模型调用和工具执行均使用现有校验/授权逻辑，测试不调用真实模型。
5. 用 `src/test/resources/prompts/evaluation-cases.jsonl` 及现有 `agent-intent/p1-gold-cases.jsonl` 做真实模型对照评估：同一模型、参数和合成输入分别测试修改前后版本，检查必选约束与输出合法性；每例重复运行，记录模型配置、提示词指纹和输出。费用、延迟及语义改善需要真实运行后才能判断。
6. 把模板、注册项、回归用例及修改说明一起提交。回滚对应Git版本后重新构建部署。

## 本地验证

使用Java 17；部分环境的Maven会默认选择其他JDK，可显式设置 `JAVA_HOME`。

```sh
mvn -o -pl ai-edi-app -am -DskipFrontend=true \
  -Dtest=PromptCatalogTest,PromptWiringTest,AgentRuntimeServiceTest,AgentEnterpriseRuntimeTest,AgentModelUsageTest,IntentRecognitionServiceTest,IntentExecutionContractTest,EdiAgentIntentIntegrationTest,EdiAgentRuntimeIntegrationTest,EdiAgentDraftApplicationTest,MappingAiControllerTest,GenericXmlMappingEngineTest,AiActivityExecutionTest,AiActivityAutomaticTest,AiModelServiceTest,AiWorkbenchTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

`PromptCatalogTest` 检查所有打包资源均已注册、变量插入不会递归或误转义、错误变量拒绝、关键业务约束和构建前后文本一致。服务回归检查接入提示词后原有协议、预算、工具执行与脱敏流程；这些检查不能代替真实模型的语义效果评估。

如果沙箱环境无法动态附加Mockito代理，可为测试JVM显式传入已安装的Byte Buddy agent（路径和版本以本地Maven依赖为准）：

```sh
-DargLine=-javaagent:/absolute/path/to/byte-buddy-agent.jar
```

本次在Java 17及显式测试代理下执行上述相关回归：164项测试通过，0失败、0错误、0跳过。`PromptWiringTest` 额外验证映射控制器实际使用文件模板，变量中的占位符、美元符号及反斜杠不会被重解释，生成草稿不会应用配置。
