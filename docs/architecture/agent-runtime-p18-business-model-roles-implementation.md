# P18：业务模型角色扩展

## 行为

`AGENT_MODEL_POLICY` 新增 `ACTIVITY`、`INCIDENT`、`MAPPING` 三个可选 profile；原有 `INTENT`、`EXECUTION_SIMPLE`、`EXECUTION_COMPLEX`、`ANSWER` 保持兼容。每个 profile 只配置模型名、上下文预算、最大输出，沿用基础模型的端点、密钥、采样参数与超时。没有配置相应角色时继续使用基础模型。

活动分析模型请求、异常剧本生成与两种映射草稿请求在同步调用范围内设置角色；调用结束后恢复之前的角色，避免复用线程串到其他业务。异常剧本的预检、去重标识与实际请求使用同一角色模型快照。活动自动分析的指纹也包含所选模型及上下文/输出预算，角色变更可在冷却时间后触发新分析。活动分析、异常剧本仍要求已授权的 Agnes 主机，角色设置不能放宽该边界。

## 配置示例

在管理接口 `GET/PUT /api/admin/ai/agent/model-policy` 先读取当前 revision，再按需保存：

```json
{"revision":0,"profiles":{"ACTIVITY":{"model":"activity-small","contextTokens":32768,"maxOutputTokens":2048},"INCIDENT":{"model":"incident-large","contextTokens":65536,"maxOutputTokens":4096},"MAPPING":{"model":"mapping-large","contextTokens":65536,"maxOutputTokens":4096}},"prices":[]}
```

模型名称仅是配置值；是否由现有供应商实际提供，需要在已授权环境单独验证。当前不支持一个角色独立指定供应商 URL/API Key，也没有供应商间自动降级。计费仍以供应商报告的模型和已配置价格为准，缺项记为未知。

## 验证

使用 mock HttpClient 和本地配置测试角色选择、端点/凭据保持、嵌套调用后角色恢复，以及现有业务测试；未调用真实模型。
