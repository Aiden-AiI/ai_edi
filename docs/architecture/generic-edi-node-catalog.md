# 节点与复用清单

- MANUAL / WEBHOOK：admin 受控测试触发，输入 JSON 原样传递；AS2 Receive / Scheduled 尚未接线。
- VALIDATE：JSON validation 明确子集、错误 JSON Pointer，配置 schema pinned 引用。
- MAP：结构化规则，Pointer / constant / default / required / conversion / date / lookup / conditional / array。
- CONDITION：Pointer 与 typed JSON 相等比较，true/false edge handle，默认 false。
- X12_GENERATE：配置测试 transaction schema +既有模型/StAEDI，受控固定测试 envelope。
- EDI_VALIDATE：StAEDI 信封校验 + 测试 schema 有序结构验证；无伙伴 IG 声明。
- X12_PARSE：既有 StAEDI 多事务/重复段/复合元素；loop 结构不伪造。
- CONNECTOR：只引用代码注册的 mock-as2-success / mock-as2-failed / mock-as2-unconfirmed；独立传输证据，不合并 MDN/997/business 状态。

真实 HTTP / AS2、secret resolution、安全重试、受控文件和调度触发待生产持久化端口及租约/owner 验证后接入。旧 AS2 节点不能被新 Mock 节点替换。
