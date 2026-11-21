# AI_EDI 前端架构

## 事实与目录
唯一npm monorepo：frontend/ai-edi-frontend；web应用在apps/web，共享UI在packages/ui。Vite + React 19 + TypeScript + Tailwind + shadcn Mira/Base UI。TanStack Table v8、React Flow、ECharts已安装，新增模块未重复安装依赖。

apps/web/src：
- App.tsx：懒加载路由选择，不承载业务详情。
- components/layout/AppShell.tsx：Sidebar/Header/Main，键盘跳转、窄屏导航、真实订单号搜索。
- components/common：Field、Choice、DataTable、AuthPanel、Feedback、Loading、Sheet/确认交互。
- components/edi：统一状态图标/文本/色彩、交易集标签、ProcessingTimeline。
- components/charts/OrderDistribution：真实订单状态分布，ECharts按需注册、懒加载、ResizeObserver与dispose。
- pages/Monitoring：运行概览及监控；pages/Messages：两条真实记录链路及数据库详情；Partners、OrderSync、Workflow：保留已有真实能力。
- services/api.ts：统一JSON响应、HTTP/业务错误、Bearer内存令牌、30秒查询/180秒写请求超时，不自动重试。
- services/edi.ts：既有配置、通信及850接口。services/monitoring.ts：已存在的报文与指标接口。
- types/edi.ts、monitoring.ts：真实DTO/VO模型，无any。
- hooks/useRemote：异步状态、鉴权更新重载及过期结果保护；useRoute：hash路由、partner/query。
- tests：接口和页面行为回归，外部业务调用使用mock fetch。

## 信息架构与路由
- #/dashboard：实际运营快照。所有伙伴订单总量、已同步、失败/待核对、线程队列、JVM堆、订单状态分布、最近10条任务。
- #/messages：AS2通信事件与数据库报文独立Tabs，伙伴、方向、状态、搜索、列显示、当前集合排序分页；Sheet实际结果详情，数据库交易集与日志。
- #/order-sync：订单/接收记录数据库分页、配置、预览、确认后单条/批量推送和待核对恢复。
- #/monitoring：运行指标与统计口径、数据库状态队列。
- #/partners：伙伴档案、证书、规则、本方身份、地址、AS2策略和联调。
- #/flows：固定850真实模板、版本启停和真实执行记录。
- #/orders兼容指向订单同步；其他没有后端的旧原型地址显示模块未开放，不加入正式导航。

旧Demo、Onboarding原型源码仅留作设计参考，App不引用，不打入生产路由；不将模拟AI或库存/发货数据展示成业务数据。系统设置中已有实际功能（身份、地址、协议）继续归于伙伴通信配置。没有登录权限接口就不构建虚假角色管理。

## 数据准确性
Dashboard总量不是今日；AS2计数是本进程启动以来，重启清零。最近一分钟完成尝试含失败，不是HTTP QPS。没有历史时间序列便不画假趋势，没有MDN P95便不从平均/最大值推断。
AS2事件direction为IN/OUT；MessageDTO为INBOUND/OUTBOUND。MessageDTO列表不包含单据类型/订单号，因此详情返回InterchangeDTO后才显示。
messages最多200条、无total，采用限定集合本地分页；AS2事件也是返回集合本地分页。850真正使用后端分页。绝不以本地页码伪造服务端分页。
rawPath/payloadPath仅显示元数据；没有原文内容API就不生成假Raw EDI/XML/AI Tabs。数据库报文为空而AS2事件存在是不同存储链路，不是假数据填充的理由。

## 部署、样式和验证
仍使用既有Maven自动前端构建与JAR静态资源打包。开发命令和API代理见frontend/README.md；不改变后端。
沿用项目专用设计Skill、紧凑tokens、36px控件、状态文字+图标、sticky table、Sheet焦点/Escape和Loading/Empty/Error反馈。hash深链无需额外服务器history重写。
没有引入Redux或路由新依赖；新增模块复用现有组件。下一步需要后端先补齐全量查询/原文读取/历史统计，再扩展对应正式页面。

## 2026-10-04：订单链路与伙伴报文新增接口（已获用户授权）

- GET `/api/admin/order850/jobs/{id}/trace?partner={code}`：返回 `job/source/event/rawX12/run/attempts/requests`。伙伴与任务、来源及日志关联在后端校验；请求快照按 attempt ID 关联。原始 X12 是 AS2 验签解密后的接收原文，XML 为解析存档，订单 JSON 为映射存档。实际推送 endpoint/body 在调用前保存，不保存 token。历史快照缺失明确提示；HTTP 响应原文尚未存档。最近 100 次推送/人工核对记录。
- GET `/api/admin/as2/partners/{code}/events-page?direction=&docType=&query=&status=&page=1&size=20`：返回 `items[{event,metadata:{docTypes,orderNumbers}}]/total/page/size`，size 1–100。查询全部已保存伙伴事件，支持接收/发送、交易集、状态、订单号/Message-ID/错误摘要筛选；旧 events API 继续返回最近 100 条。
- 当前 AS2 全量分页基于文件事件扫描排序，历史入站内容第一次查询时识别并缓存元信息，尚非数据库索引分页。历史出站未保存内容时显示未识别。识别 860/865 不表示对应业务已实现。
- 界面入口：订单列表 → 查看详情 → 通信与报文链路；订单同步 → 通信事件与报文记录 → 伙伴 AS2 事件。Message-ID 由发送方生成，列表或订单链路直接查看/复制，无需手工寻找。
- 验证：后端 23 项、前端 20 项测试通过，包含 125 条事件分页、伙伴隔离、实际请求与原文关联、无凭证泄露；前端构建及 lint 通过。
