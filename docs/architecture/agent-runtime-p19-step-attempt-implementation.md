# P19：独立 Step/Attempt 状态

## 已实现

任务消息和追加事件原本已经同事务提交。现在 `AgentTaskEventJournal` 在写入模型决策或工具尝试事件时，同步投影到 `AGENT_STEP` 与 `AGENT_ATTEMPT` 记录。键使用任务 ID 与步骤序号；同一步骤的 RUNNING→终态覆盖同一状态记录，事件日志仍保留原有顺序。任务消息、事件和状态记录任一写入失败，整笔事务回滚。

状态记录只含任务/会话归属、序号、轮次、工具、目标、尝试次数、状态、结果状态、可重试标记、观察 ID 和时间戳；不含用户请求、模型提示、工具参数或结果正文。`REUSED` 步骤有 Step 状态，但不会伪造一次新工具调用的 Attempt。

只读接口：

`GET /api/admin/ai/conversations/{conversationId}/messages/{taskId}/states?kind=AGENT_STEP&afterSequence=0&limit=50`

`kind` 可为 `AGENT_STEP` 或 `AGENT_ATTEMPT`，limit 为 1–100。接口先验证任务属于该会话，再按步骤序号游标读取；旧任务没有新投影时返回空页，不根据历史事件猜测其执行结果。这些状态供审计和恢复判断，不是执行命令，也不会自动重放已开始的工具。状态记录的归档/最终保留周期仍需和事件、证据生命周期一起治理。

## 验证

H2 集成测试覆盖重复快照不重复写、尝试终态更新、恢复中断、事务回滚、超过 50 条分页、会话归属和内容脱敏。没有真实模型或伙伴调用。
