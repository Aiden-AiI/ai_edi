# Agent 运行时 P7：对话任务事件时间线

后续 [P8 输入绑定](agent-runtime-p8-input-binding-implementation.md) 已落地唯一订单查询到诊断的闭集结构化结果绑定；下文保留 P7 阶段记录。

日期：2026-10-13。承接 [P6 事务化事件](agent-runtime-p6-events-implementation.md)。P6 已提交并推送到 `codex/agent-runtime-p5-delivery`，提交 `36e34de`；本文记录后续 P7 的前端实现，未部署。

## 页面行为

对话页的每条 assistant 消息新增“任务事件时间线”，包括尚未产生 execution 快照的排队消息。默认折叠，不请求事件；展开后读取真实 P6 接口。现有执行过程、消息正文、停止按钮和显式只读续跑保留原有入口。

时间线按服务端 sequence 排序，每页50条，显示事件类型、时间、前后状态、目标、工具、轮次、尝试计数、结果状态、证据 ID 和续跑来源。尝试次数沿用 P6 的目标/工具累计计数，不根据事件自己推断相同参数重试。retryable 说明运行时允许一次只读重试，不表示重试已经发生；REUSED 明确本步骤没有再调用工具。

任务 QUEUED/RUNNING 时，每秒刷新当前末页。发现 hasMore 后停止当前历史页的轮询，提示翻到末页查看新进展。任务进入终态时刷新一次，随后停止自动刷新；折叠时卸载读取组件，清理轮询。沿用 useRemote 的页面隐藏暂停、请求不重叠和迟到响应隔离。

## 分页和兼容

下一页使用服务端 nextSequence，上一页回到已保存的上页起始游标。翻页期间不把上一页内容显示为新页；会话或任务变更时通过任务 key 重建分页状态。每页显示当前页和序号范围，末页禁用下一页。刷新/重试都是 GET，不调用取消、续跑或业务写接口。

空状态区分执行中尚未保存事件与历史任务可能缺少记录，不能把 execution 快照编造成历史。错误保留可见，提供“重试读取”；已经加载的同页内容可以保留供核对。未知事件类型显示原类型作为元数据，未知版本只提示更新客户端，不解释其状态。

服务请求对 conversation/message ID 使用 encodeURIComponent；沿用管理接口鉴权和内存 token。事件文本以 React 文本节点展示，没有 Markdown/HTML 注入，也不输出请求正文、工具参数或凭据。

## 布局

采用现有 Mira/Base UI Button、Loading/Feedback、主题语义色与聊天区域。时间线使用紧凑列表、状态图标与文字；目标/工具/长来源 ID 可换行。操作按钮高度36px，列表最多480px并内部滚动，防止单条任务占据整页。

用真实 React 组件和仅在本机生效的模拟 fetch 数据，检查 1440×1000、1920×1080、390×844 视口：没有页面横向溢出，三个分页/刷新按钮实测均为36px。模拟页面与本轮临时服务已清理，浏览器视口已恢复。移动检查截图 `/tmp/ai-edi-agent-p7-mobile.png` 是模拟数据验证，不是生产任务记录。

## 验证

新增 agent-timeline.test.tsx 八项，覆盖折叠时不请求与编码路径、服务端游标翻页和加载隔离、证据复用/重试许可、错误与 GET 重试、任务切换时忽略旧响应、活动末页轮询/终态刷新/关闭停止、历史页停止轮询及未知版本兼容。

全量前端 **49个测试文件、168项测试全部通过**，build、lint、typecheck通过；`git diff --check` 通过。日志为 `/tmp/ai-edi-agent-p7-tests.log`、`/tmp/ai-edi-agent-p7-build.log`、`/tmp/ai-edi-agent-p7-lint.log`、`/tmp/ai-edi-agent-p7-typecheck.log`。本轮无后端源码改动，沿用 P6 已通过的182项后端回归，没有重复后端测试。

## 源码学习与后续

从 services/ai.ts 的 AgentTaskEvent/AgentTaskEventPage 和 agentApi.taskEvents 看协议，再看 AgentTaskTimeline 的按需挂载、游标与刷新策略，最后看 AiChatPage 的 assistant 消息接入及八项组件测试。

本期没有事件订阅/SSE、全局事件检索或事件清理，也没有动态计划编辑。任务执行、恢复资格、证据可信性继续由后端决定，时间线只呈现已保存元数据。后续可推进受控输入绑定、任务重规划或历史保留治理。
