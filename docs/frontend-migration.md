2026-10-13 P12：Agent 历史归档面板新增最近批次只读核验与逐页结果，显示通过、损坏和未核验旧记录，不展示原文。详见 [P12 实施记录](architecture/agent-runtime-p12-archive-integrity-implementation.md)。

2026-10-13 P11：AI 设置页新增 Agent 历史归档面板。展示真实在线/冷表数量和字符数、服务端归档策略、游标预览与最近批次；服务端启用且核对预览后才能提交。详见 [P11 实施记录](architecture/agent-runtime-p11-archive-implementation.md)。

# Historical migration record

Current implementation: [Frontend architecture](frontend/FRONTEND_ARCHITECTURE.md), [Backend API analysis](frontend/BACKEND_API_ANALYSIS.md), [Implementation status](frontend/IMPLEMENTATION_STATUS.md). The demo routes described below are no longer active production pages.

# AI-EDI React 迁移清单

## 2026-10-15 AI 模型配置与管理台视觉整合

AI 配置侧栏将默认模型连接、其他供应商和任务角色合并为「模型与角色」一个入口；旧 `?tab=providers` 链接仍打开这个入口。页面内部提供三个分区定位，保存连接、供应商、角色仍分别调用原有接口，不会把未保存的密钥带入角色配置。角色切换供应商时，模型名随新供应商默认模型更新；切回默认连接时清空覆盖模型，避免继续用旧供应商模型名请求默认接口。

全局管理台统一冷色工作区、操作面板、导航焦点、表格密度与按钮尺寸；AI 配置的供应商卡片和角色表在窄屏显示明确字段标签。执行过程只有供应商报告 token 用量时才显示数字；未报告时显示「用量未报告」。本轮用本地页面检查 390、1440、1920 px 宽度，无横向溢出；未向真实模型发送测试请求，也未保存设置。

## 2026-10-14 AI 对话实时状态

对话请求仍由持久化任务队列接纳并执行，等待时统一显示“思考中”，不再把内部 `QUEUED` 状态直接展示为“已排队”。活动 assistant 消息使用鉴权 GET `/api/admin/ai/conversations/{id}/messages/{messageId}/stream` 接收 SSE 状态事件；服务端先校验会话与消息归属，状态变化时发送完整消息，终态关闭连接，并设置代理不缓冲响应。浏览器连接失败后重连，同时以 5 秒轮询兜底；历史消息沿用原读取接口。外部 MCP 已使用 Streamable HTTP；聊天 SSE 是普通 HTTP 事件流。后续实现已让最终模型答复按 token 推送，模型或工具不支持流式时仍以完整结果更新。

同一会话现在可在上一条运行时继续发送，最多保留 8 条运行或等待消息。后续消息按提交顺序获得会话执行权，每条任务只读取它及之前的会话内容；未取得执行权的持久化任务在重启恢复时继续等待。发送按钮在后台处理期间保持可用，活动消息分别订阅实时状态。达到会话或全局队列上限时由服务端拒绝新请求并保留输入。

## 2026-10-13 Agent 受控计划调整

执行面板接入可选telemetry.replans，显示每轮调整的保留/阻断/可继续目标、两次上限，以及整项仍未完成的说明；时间线识别PLAN_REVISED为已调整，停止原因区分部分完成、阻断、输入与人工核对。旧消息兼容。49文件/172项测试及build/lint/typecheck通过，真实组件配模拟数据检查1440、1920、390px，无横向溢出；详见 [P9实施记录](architecture/agent-runtime-p9-replan-implementation.md)。

## 2026-10-13 Agent 输入绑定停止提示

执行面板和续跑资格增加 INPUT_BINDING_UNAVAILABLE 的业务说明，提示补完整单号；不可解析来源不提供续跑按钮，读取资格不会自动创建任务。新增两项组件测试，全量49文件/170项测试和build/lint/typecheck通过；既有归档选项测试改为等待实际异步出现，单文件ESLint通过。详细范围见 [P8实施记录](architecture/agent-runtime-p8-input-binding-implementation.md)。

## 2026-10-13 Agent 任务事件时间线

对话 assistant 消息增加真实 P6 事件接口的按需时间线。默认折叠不请求，展开按50条游标分页；活动末页每秒刷新，历史页/终态/关闭时停止轮询，终态切换补一次读取。切换任务隔离旧响应，翻页不显示上页内容；空状态不补造历史，错误可见且仅GET重试。复用证明不计新增调用，重试许可不显示成已经重试，未知版本不解释状态。

验证：49文件/168项前端测试、build/lint/typecheck通过。真实组件配模拟数据检查1440、1920和390px视口，无横向溢出，按钮36px；未调用真实模型或生产后端。详细行为与源码学习顺序见 [P7实施记录](architecture/agent-runtime-p7-timeline-implementation.md)。

## 2026-10-13 Agent 显式只读续跑

AI 对话对终态任务读取真实 resume 资格接口，只有符合条件时提供“继续只读任务”或“继续整理答复”。GET 不启动任务，用户点击后才 POST；另一任务执行中禁用操作，网络失败保留错误并刷新消息/资格，不自动重试创建请求。

执行面板兼容新增 Step goalId/observationId 和 telemetry.resume，显示复用证据、来源续跑次数、保留目标数，并说明原意图没有重新识别、预算和用量只计本轮新调用。旧任务与无检查点任务不会伪装成可恢复；按钮36px，沿用既有移动断点。详情见 [恢复 P3](architecture/agent-runtime-p3-recovery-implementation.md)。

验证：48个文件/160项前端测试，以及build、lint、typecheck全部通过；使用模拟API，没有调用真实模型、推送业务数据或修改生产设置。

## 2026-10-13 Agent 多轮任务与结构化结果

AI 对话接入真实 `/ai/conversations/{id}/task-state`：展示待补信息、当前查询页与下一页入口；按钮仅填入文本，不直接调用工具或保存草稿，执行中及状态过期时隐藏。草稿卡片随新任务状态刷新，已被新版本替代的草稿不再提供保存入口。

执行面板兼容可选 step.outcome，区分空结果、部分证据、执行失败/超时、操作结果未知与下游业务结果未知。设置说明更新多轮待补、查询筛选、伙伴草稿补充与15/30分钟TTL，并保留外部MCP意图路由和动态展开的限制。实施说明见 [Agent P2](architecture/agent-runtime-p2-implementation.md)。

验证：47个前端测试文件/154项测试，以及build、lint、typecheck全部通过。新增区域自动换行，续接控件36px，沿用1440/1920与移动断点；未调用真实模型或改动生产配置。

## 实际目录与入口

目标monorepo：`frontend/ai-edi-frontend`，根package为ai-edi-frontend，npm workspace为apps/*和packages/*。应用package为web，Vite入口apps/web/index.html与src/main.tsx；共享Mira/Base UI组件位于packages/ui。仓库根目录曾存在额外的普通React初始化项目，现已清除；本monorepo是唯一前端项目。

已先验证初始npm run build与npm run dev；新增依赖只安装在web：@tanstack/react-table、@xyflow/react、echarts。shadcn组件进入现有packages/ui；已有button保留未覆盖。

## 旧页面与功能清单（迁移前）

- #/partners：数据库伙伴列表、创建/编辑档案、协议及X12信封参数、ACTIVE/PARALLEL公钥上传与展示、单据规则新增/更新；内嵌AS2身份、地址、策略、测试发送、MDN及收发记录。
- #/order-sync：伙伴绑定、订单号/状态筛选、服务端页码与页大小、状态数量、单条与同伙伴批量推送（1至50张及确认勾选）、订单JSON详情、待核对任务人工审计；接收记录分页、按ID加载步骤日志；上传850和生成入站850预览；接口与默认值配置、token留空保留。
- #/flows：伙伴绑定固定850流程、revision乐观校验启停、最近100条真实执行日志、跳转伙伴/映射/接口配置。
- #/onboarding：本地对话关键词提取、草稿与来源、缺失校验、示例证书、资料下载、模拟测试success/MIC/timeout、版本失效、启用确认；没有模型或真实通信。
- #/dashboard：演示指标、小时趋势、异常发现、筛选报文列表、伙伴概况。
- #/messages：演示伙伴/单据/状态/PO与控制号筛选，报文抽屉概要、原文分段、MDN/997、日志、诊断和模拟操作。
- #/orders：演示伙伴与问题筛选，850/855/856/810链路、订单详情与异常建议。
- #/inventory：演示846流水线、统计对比、检查依据、模拟重跑/发送/触发、历史批次。
- #/settings：演示本方、平台、通知、模型和权限配置。
- #/ai：演示问题与内置回答、依据、发现跳转及商品匹配确认。
- Shell：hash路由及partner参数、全局搜索跳转报文、移动导航、toast、支持Escape关闭与焦点恢复的详情抽屉。

## 真实API清单

全部响应保持现有{code,info,data}包装，成功code=0000；Authorization为内存中的Bearer令牌。JSON发送Content-Type，FormData由浏览器生成boundary；token不写localStorage。

- GET /api/admin/partners -> Partner[]
- POST /api/admin/partners，PUT /api/admin/partners/{code}：原伙伴字段、布尔压缩/MDN签名、数字超时 -> Partner
- GET/POST /api/admin/partners/{code}/certificates：上传file和status的FormData -> 证书（subjectDn、fingerprintSha256、notBefore、notAfter、status）
- GET/PUT /api/admin/partners/{code}/rules：docType、ruleKey、ruleValue、remark -> 单据规则
- GET/POST /api/admin/as2/self：创建as2Id/publicBaseUrl、可选file/importPassword的FormData -> 本方身份视图
- PUT /api/admin/as2/self/address：publicBaseUrl -> 本方身份视图
- GET /api/admin/as2/self/certificate：公钥Blob
- GET/PUT /api/admin/as2/partners/{code}/policy：certificateFingerprint、compressBeforeSigning、sendSigned、sendEncrypted、requireSigned、requireEncrypted、allowedCidrs[]
- GET /api/admin/as2/partners/{code}/readiness -> ready/message；GET .../events -> 收发事件[]
- POST /api/admin/as2/partners/{code}/test-message?direction=INBOUND或OUTBOUND -> content、filename、控制号、双方ID等；不自动发送
- POST /api/admin/as2/partners/{code}/send-test：file、confirmed的FormData -> MDN验证结果
- GET /api/admin/order850/jobs：partner、status、query、page、size -> items/total/page/size/counts
- GET /api/admin/order850/sources：partner、page、size -> 分页记录，列表不含XML正文
- GET /api/admin/order850/runs/{id}?partner={code} -> 实际执行日志
- POST /api/admin/order850/jobs/{id}/reconcile?partner={code}：delivered、confirmed、evidence
- GET/PUT /api/admin/as2/partners/{code}/order850/config：原配置字段、detailArray=false、token留空保留
- POST /api/admin/as2/partners/{code}/order850/preview：file的FormData -> orders[].json与xml；不建任务不推送
- POST /api/admin/as2/partners/{code}/order850/jobs/{id}/push：confirmed
- POST /api/admin/as2/partners/{code}/order850/jobs/push-batch：ids[]、confirmed
- GET/PUT /api/admin/as2/partners/{code}/order850/workflow：enabled、revision -> 工作流
- GET /api/admin/as2/partners/{code}/order850/runs -> 最近100条步骤日志

## React结构设计

apps/web/src下以components/layout、components/common、components/edi、pages、services、hooks、types组织；共享基础UI沿用packages/ui。hash路由保持原地址，真实API集中到services。React状态控制表单、异步状态、分页、确认与详情，不保留window业务单例或innerHTML拼接。工作流使用React Flow展示固定真实模板，不能拖拽改变后端；ECharts仅用于原有演示趋势且标明演示。

## 保留的交互与视觉约束

保留分阶段开发/原型说明、SHADOW与LIVE语义、T/P区分、MDN与997/业务成功的边界、公钥与私钥区别、服务器来源IP白名单规则。控件统一高度和间距、表格高密度、状态图标加文本、固定操作列、原文monospace、响应式和键盘焦点。不自动提交测试通信或订单。

## 完成情况与对应关系

10个hash路由已迁移，原地址及partner查询参数保持不变。

- 伙伴配置与AS2：pages/Partners/PartnersPage.tsx、As2Panel.tsx；实际数据库档案、公钥、规则、身份、策略、生成/发送测试、MDN与事件。证书上传会刷新AS2策略可选公钥。
- 850订单同步：pages/OrderSync/OrderSyncPage.tsx；真实列表、后台分页、过滤、单条/批量确认、人工核对、预览和接口配置。
- 固定工作流：pages/Workflow/WorkflowPage.tsx；React Flow可查看和键盘选择节点，不能改连线，启停仍传revision，日志仍来自真实API。
- 概览、报文、订单链路、库存、设置和AI：pages/Demo/DemoPages.tsx，原演示数据转为data/demo.ts；保留原型动作、诊断、消息Tabs、分段原文、997/MDN、日志与商品匹配。新增列表分页与显示列。
- 对话接入：pages/Onboarding/OnboardingPage.tsx；保留本地关键词、条件校验、证书模拟、版本失效、测试准备、成功/MIC/超时场景、确认Dialog、交接JSON下载。
- Shell：App.tsx提供导航、页标题、移动菜单、搜索与toast；Sheet由Base UI管理焦点、Escape和背景交互。

实际结构：

```text
frontend/ai-edi-frontend/
  apps/web/
    index.html
    public/favicon.svg
    src/
      App.tsx / main.tsx / styles.css
      components/common/   控件、TanStack表格
      components/edi/      状态、交易集、执行日志
      components/charts/   ECharts按需注册和加载
      pages/Partners/ OrderSync/ Workflow/ Onboarding/ Demo/
      services/api.ts edi.ts
      hooks/useRemote.ts useRoute.ts
      types/edi.ts
      data/demo.ts
    tests/                 只使用mock fetch，禁止真实业务推送
    vite.config.ts / vitest.config.ts
  packages/ui/             保留已有button与Mira/Base UI基础组件
  package.json / package-lock.json / turbo.json
```

新增运行依赖位于web：TanStack Table v8.21.3（固定兼容版本）、React Flow v12、ECharts v6。测试使用Vitest、Testing Library、jsdom。基础UI为现有Base UI/Mira；card/badge/input/select/tabs/dialog/dropdown-menu/tooltip/sheet/separator/table/textarea/checkbox/alert/skeleton已安装。未引入Redux。

旧window模块和CSS已清除，当前组件不会借助innerHTML嵌入旧页面。2026-10-03按用户要求删除frontend/index.html、css、js，以及仓库根目录的重复Vite初始化项目ai-edi-frontend（含其node_modules）。另移除React项目初始化生成的独立.git（仅initial commit、无远端），避免主仓库将前端识别为嵌套仓库；该Git历史备份至/private/tmp/ai-edi-frontend-nested-git-20261003.tar.gz。清理前的源码临时备份位于/private/tmp/ai-edi-frontend-cleanup-20261003.tar.gz，不含node_modules。

## 部署

仅更改Maven静态资源和构建配置，未修改任何Java、接口或业务引擎。exec-maven-plugin在generate-resources执行npm ci及React build，再将apps/web/dist的index.html、favicon.svg与assets打包到static。

仓库根目录执行mvn clean package；部署同一个JAR即可更新前后端，无需单独复制。开发npm run dev --workspace web，API默认代理8091，可用EDI_API_TARGET指定。开发代理保留Host让Origin检查继续有效；没有放开CORS或弱化后端鉴权。

## 验证与边界

- 初始与迁移后的开发启动、TypeScript应用/共享UI检查、应用/共享UI lint、生产构建通过。
- 4个测试文件、11项mock回归全部通过，覆盖URL编码、单条/批量推送及确认、超时核对、数据库分页、multipart、内存token清理、错误展示、revision、伙伴布尔/数字/算法字段和接入草稿证据失效。
- 本地后端JAR已验证实际订单、接收记录、执行日志、绑定伙伴与生成入站850转换预览；预览后没有创建订单或调用OMS。
- 浏览器对1440/1920和窄屏检查导航、分页、表格、Sheet/Tabs、React Flow与ECharts。2026-10-03最终生产版本检查：1440、1920、390px的页面宽度均无横向溢出；移动导航打开、关闭及Escape正常；工作流MAP节点选择正常；浏览器控制台无error/warn。
- 真实AS2测试发送和OMS推送没有重新执行；网络联调仍由用户按原操作确认。本次写操作回归使用mock fetch。
- 生产依赖npm audit --omit=dev为0漏洞。开发依赖shadcn CLI的braces传递链报告7项high；未自动执行force降级或破坏性升级，建议后续更新CLI依赖链。
- ECharts单独按需加载的chunk约507KB（gzip约171KB），构建有体积提示；不阻塞构建，伙伴与850页面不加载图表。

## 尚未提供的业务能力（沿用原系统边界）

不存在未迁移的活动路由。AI 对话已接入真实会话、订单查询和配置草稿接口；855/856/846、997生成回发、任意工作流编辑与XMLMap XPath尚无对应真实能力。本次迁移没有伪造这些后端功能。

建议后续将演示监控指标接入真实统计接口，再按原业务计划开发855、856、846；保留变更范围独立，避免与等价迁移混在一起。


- 2026-10-03：交易伙伴档案改为全宽列表，支持名称/编码/AS2 ID搜索、状态筛选、本地分页、排序和列显隐；点击名称或查看配置展开原有配置，保留新建与AS2通信功能。lint、typecheck、build和Maven打包通过，浏览器验证筛选空状态、配置展开收起及1440/1920/390布局。

- 2026-10-03：伙伴查看/新建改为Base UI弹窗，伙伴弹窗分为档案协议、AS2通信页签；本方AS2配置独立弹窗，主页面仅保留列表。保留原有接口、确认勾选、保存与通信操作；已验证关闭/Escape、页签、新建空表单、1440/1920/390布局，lint/typecheck/build/Maven打包通过。

- 2026-10-03：将通信事件与报文记录入口移入订单同步页签；订单详情按sourceId及伙伴/入站方向关联AS2事件与实际流程日志，并保留存档JSON。18项前端测试及lint/typecheck/build/Maven通过，浏览器核实真实订单全链路摘要。原始X12、XML、实际HTTP请求响应缺少读取接口；自动审批因此前禁止修改后端/API而拒绝新增查询及请求快照，待用户授权。没有后端修改。


## 2026-10-06 AI 对话界面

- 改为 ChatGPT 风格的会话侧栏、居中阅读区、用户消息气泡和底部输入区；支持会话搜索、手机折叠历史、跟随新消息及回到最新消息。
- 用户消息和助手回复统一渲染 Markdown：标题、加粗、列表、引用、表格、任务列表、链接、行内代码和可复制代码块。原始 HTML 不执行，外部图片以链接展示。
- 输入支持 Markdown 编写、预览和加粗/列表/代码块快捷插入；保留 Enter 发送、Shift+Enter 换行和中文输入法确认保护。发送失败保留输入，提交时保留 Markdown 原文。
- 沿用真实接口及草稿确认保存流程，没有新增自动应用配置。业务写操作回归使用 mock。
- 前端 build/lint/typecheck、Markdown/会话测试及 Maven 打包通过；实际 8091 页面验证 1440、1920 和 390px 布局、Markdown 预览、真实历史对话。

## 2026-10-06 Agent 执行过程与外部工具

AI 对话增加可展开的真实执行记录：轮次、调用次数、耗时、决策摘要、工具参数、结果和停止原因，执行中可停止。AI配置的 Agent 工具页增加循环/工具/总时间预算与多个外部MCP服务管理；工具由实际服务发现，人工选择授权后才开放。旧消息无execution字段时仍正常显示。前端使用mock回归，业务草稿保存仍需确认。具体启动和配置见 [Agent使用与开发说明](agent-runtime.md)。

Agent 完成状态：消息自动轮询只在 QUEUED/RUNNING 期间运行，COMPLETED/CANCELLED/ERROR 等终态停止定时请求，最终耗时固定。能力介绍展示当前开放功能，不查询业务数据；当前请求与会话历史分开传入规划器。

## 855 Webhook订单确认（2026-10-06）

「伙伴配置 → X12端口配置」新增真实855配置与分页任务列表：伙伴令牌、接收/自动发送开关、JSON→X12预览、冻结报文及发送尝试、明确确认发送和UNCONFIRMED核对说明。当前仅为提供的004010/00/AC映射，不再依赖演示855记录。预览不创建任务，202不表示已发送；MDN与997分别展示，默认不开启自动业务发送。见 `docs/as2-interop/order855.md`。

## 850/855 工作流与订单状态（2026-10-06）

工作流模块增加模板选择和真实855绑定、暂停/恢复、Webhook→MAP→X12→AS2节点配置及执行记录。Webhook配置从X12面板移至工作流节点，伙伴配置取所有已绑定工作流的端口集合；855节点弹窗只显示该工作流的端口。未绑定工作流不能配置Webhook，后端同步校验。订单列表新增当前订单状态及855跳转，保留850同步状态；确认按伙伴、采购订单号及环境批量关联，界面定时刷新。

## 可组装工作流与订单确认导航（2026-10-06）

工作流页面升级为真实设计器：端口库、节点拖动/增删/重命名、连线及键盘和表单替代操作、模板载入、持久化草稿、服务端版本校验与发布。设计数据不含凭据，未发布草稿端口不开放配置。现有850/855执行器仅接受各自可运行的有序链路；810/846等可保存但明确阻止无执行器发布，不能宣称已支持发票或库存业务。

855确认列表、冻结报文、发送尝试和手动确认移至侧边栏独立“订单确认”页面；工作流页面链接对应业务记录。旧版固定流程和工作流执行记录展示说明由本节替代，850日志可从订单追踪详情查看。详见 `docs/workflow-builder.md`。

## 通用MAP端口（2026-10-06）

850/855复用MappingPanel和VisualMappingEditor，855只读专用面板由通用模板编辑器替代。支持JSON来源、X12业务段目标样例、模板更换、字段连线/点击连线、固定默认值、转换、IF/ELSE条件、一个主循环、草稿预览与版本保存。855规则保存在EDI数据库，Webhook执行读取保存规则；输出校验当前004010/00/AC协议。MAP预览不建任务、不发送；原订单确认记录保持冻结报文。X12端口保留共用信封/997配置。855AI生成规则尚未开放，810/846执行器仍待实现。

## 2026-10-06 配置归属调整

交易伙伴配置只保留伙伴档案、AS2通信、X12交换头和997等共用设置。MAP、Webhook、REST从对应工作流节点打开独立弹窗；MAP通过通用工作流API保存。850和855的模板、规则、版本均存入 `edi_workflow_mapping`，按伙伴+工作流隔离。旧850本地规则启动时迁入数据库，保留原文件与版本，数据库已有值优先。

### 850 MAP 空来源修复

没有来源模板时显示内置850示例和原规则，并明确提示上传实际伙伴模板。850来源上传改走通用工作流API，完整X12上传不再依赖REST默认配置。验证上传左右模板、连接字段、预览、保存及重新加载恢复。

## 856 ASN 与双向X12

工作流目录新增856与Webhook/MAP/X12/AS2运行链路。X12方向在工作流节点编辑并保存，错误方向阻止发布。MAP支持PACKAGE/ITEM嵌套循环、独立字段连线、模板上传和预览；侧边栏新增独立856发货记录，订单列表展示关联ASN状态。伙伴通信设置仍共用，856配置单独保存。支持当前提供的004010 SOPI规范，其他规范需扩展验证。

## 856 分批发货列表与订单履约进度

856记录按ASN分页展示包裹、商品、物流及独立AS2状态，可按订单号/回传状态筛选；详情包含本次明细及订单订购、累计已发、剩余和超发数量。850订单行显示发货进度并链接至该订单的全部ASN。数量按唯一ASN冻结LIN/SN1汇总，原始850 PO1为订购基准，伙伴及T/P隔离，超发/不匹配/无850明确待核对。SQL批量关联在Mapper层，汇总规则在领域层，控制器仅组装响应；不向真实伙伴发送测试报文。

## 工作流Webhook节点对接配置

855/856已发布Webhook节点使用通用配置面板，显示节点独立URL、POST/JSON调用方式、curl及请求体示例；支持鉴权开关、令牌生成/复制/轮换、来源IP/CIDR白名单、内部系统可访问地址。令牌只在页面内存中保留，保存后清空，不写本地存储。旧URL与新URL执行相同后端访问校验，代理来源必须显式受信任。配置存工作流节点表，当前单据执行器每条链路支持一个Webhook入口。

## 独立发货记录（2026-10-06）

新增业务导航 `#/shipments`，默认全部交易伙伴；可按伙伴、采购订单号、AS2回传状态分页查询所有已持久化856 ASN。GET `/api/admin/shipments` 由Mapper独立查询发货表，不依赖850订单存在或当前工作流启用。未找到同伙伴同T/P环境850订单的记录标注“未关联订单”，保留商品、包裹、物流及JSON/X12/发送尝试，无法计算订单完成度。详情和核对后发送仍按记录所属伙伴调用原接口并保留确认及启停校验。订单同步页保留累计发货状态和跳转入口，不再重复展示856记录标签。

## 通用997跟踪（2026-10-06）

855/856列表、详情及发送历史新增独立997功能回执；AS2通信列表/详情和伙伴AS2面板同样支持所有出站X12类型。使用共享FunctionalAck组件及批量只读接口，展示等待、超时、接受、拒绝、部分接受、带错误接受、发送时未要求和无历史跟踪，未完成状态5秒轮询。保留MDN与业务状态，移除让用户只能自行按通信ID查找997的静态文案。93项前端测试、build/lint/typecheck通过；模拟端验证错误回执不会被视为接受。

## 独立订单确认与订单导航（2026-10-07）

侧边栏新增「订单确认」`#/confirmations`，默认全部伙伴，支持伙伴、采购订单号和投递状态分页筛选。列表和详情分别展示MDN与997；历史查询不依赖当前工作流启用或850订单存在。详情、发送尝试和确认发送按记录所属伙伴访问，保留业务确认及发送启停校验。独立接口GET `/api/admin/confirmations`经应用服务、领域仓储和Mapper查询，不在服务或控制器编写SQL。

订单同步移除855确认和856发货两个重复标签，保留订单当前状态、累计发货状态和按订单跳转入口。工作流中的查看记录入口同样指向独立业务页面。旧 `#/order-sync?view=confirmations/shipments` 链接兼容跳转，保留伙伴与采购订单号参数。

## MDN /997原文链路日志（2026-10-07）

订单详情「链路日志」新增通用AS2收发日志；855确认、856发货详情和AS2通信详情复用同一组件。按本系统方向展示收发X12、返回给对方的MDN、对方返回的MDN、自动回复及收到的997，附时间、Message-ID、通信ID、HTTP及校验状态。支持原文按需加载、复制和下载原始字节，显示SHA-256和协议头。855/856可切换发送尝试查询各次实际通信。

新出站输入及收到的MDN MIME在AS2持久化目录exchanges存档；入站返回MDN及重复返回分别存档。997回复通过源通信ID关联，收到的997按已有伙伴/GS/T-P匹配保存关联，即使随后AK2/AK5/AK9校验失败也保留实际收件证据，不推断接受。SQL只在Mapper查询。历史855/856冻结报文及997生成存档，仅在与实际发送事件的SHA-256一致时展示为对应出站原文；无法建立关联则明确标记仅生成。旧MDN缺失原文、清理及时间未保存均明确提示，绝不重建回执。

只读接口：GET `/api/admin/as2/partners/{code}/events/{id}/trace`、`.../trace/raw?entry=...`；原文请求须属于当前伙伴和链路，接口拒绝跨链路或路径遍历。102项前端测试通过，另有实际HTTP签名MDN、错误MDN仍捕获原文、重复收件/回执、997关联及伙伴隔离测试。

### 2026-10-07 工作流端口输入输出

- 侧边栏及页面「855确认记录」统一更名为「订单确认」，保持`#/confirmations`路由和原筛选参数。
- 各工作流节点弹窗新增「配置 / 输入 / 输出」，覆盖AS2、X12、MAP、REST、Webhook；AS2/X12共享配置关系保持不变。
- 端口列表按伙伴、工作流、节点及输入输出方向隔离，支持分页、搜索、自动刷新和原文按需加载、复制、下载。AS2原文详情关联真实MDN/997链路。
- 真实执行保存来源与中间结果；预览不落业务日志。旧存档异步索引，缺失原文、无响应、截断及历史节点关联缺失均明确提示。

### 2026-10-07 原文弹窗与端口检索

- 工作流移至「运营」导航组。各节点输入/输出及MDN/997链路原文统一独立弹窗，支持JSON/XML/X12格式化、原始文本切换、原文复制及原始字节下载，加载失败可重试；关闭恢复原列表。
- 各节点可搜索订单号、通信标识或存档正文关键词，按伙伴/工作流/节点/方向隔离。997/MDN利用真实执行关联匹配订单，历史索引使用原有业务任务与通信链路。关键词查询完成后停止自动轮询，手动刷新可更新。
- 回归覆盖格式化（大整数、XML混合内容、无效报文）、下载字节一致性、嵌套弹窗关闭、正文与关联订单检索、通配符转义及跨伙伴/工作流隔离；SQL保留在Mapper层。

### 846库存同步（2026-10-08）

- 业务导航新增库存同步：服务器分页、伙伴/文件名/批次键筛选、异步状态、商品数、MDN与997独立展示。
- 工作流新增846模板和CSV通用端口；846 MAP字段/仓库标志配置保存在846工作流，X12/AS2仍共享伙伴配置。
- Webhook显示CSV文件调用方式、实际上限、鉴权/IP设置；原文弹窗对文件存档只显示64KiB预览，短期链接下载完整文件。

- 库存同步「详情与原文件」改为独立详情弹窗，内部滚动；原文件继续使用嵌套原文弹窗，关闭原文返回详情，关闭详情返回列表。保留发送确认及真实MDN/997链路。


## 通用工作流隔离测试增量（2026-10-10）

在 managed worktree 增加 generic-* 设计器入口，旧工作流页面/API/执行适配器保持原样。XYFlow 支持节点库拖入或按钮添加、拖动、连线、键盘可操作的属性/连线编辑；节点初始尺寸明确，避免 ResizeObserver 首次未测量时隐藏。

真实 API：后端静态校验、CAS 保存、固定 revision 发布、运行、节点状态、输入/输出 artifact、历史 execution、固定版本 Schema 注册与读取。所有 Mapping/执行逻辑在后端。JSON 配置编辑保留失败输入；tokens 继续由已有 api.ts 内存管理。

限定 T/004010、仅 Mock 连接器、文件测试 store、默认 feature flag 关闭；HTTP/生产 AS2、secret resolution、完整 JSON Schema/Composite IG 与 SQL 生产恢复未验收。不能将 Mock 的 SUCCESS 解释为伙伴送达。


## 810草稿MAP配置修复（2026-10-10）

普通810设计页面支持先保存包含一个MAP节点的草稿，再打开MAP配置、上传来源JSON/XML和目标JSON/XML或X12业务段模板、编辑字段/条件/循环规则、预览与保存。多个MAP或未保存的画布不开放此入口，避免工作流级规则绑定歧义。后端要求同伙伴已保存810草稿，并继续拒绝正式发布；未启用generic-workflow、未创建发送任务。既有850/855/856/846路径保持原有配置条件。

前端115项通过，build/lint/typecheck通过；后端隔离H2仓储验证CAS、伙伴隔离及规则重新读取，MockMvc验证映射GET/preview/PUT真实控制器。实际开发实例只读检查用户现有810草稿的MAP GET返回200，服务首页及按需加载工作流资源与新构建一致。详见 docs/architecture/810-draft-mapping-fix-20261010.md。

## EDI 设置

新增真实路由 `/#/edi-settings`（配置 → EDI 设置），集中管理文件目录、AS2接收并发和850订单处理参数。展示当前生效值与下次启动值，目录检查返回实际文件系统容量；环境变量/启动参数覆盖的字段不可编辑。存储变更须确认历史数据与身份迁移。保存重启后生效，不自动迁移、重启、挂载或发出业务请求。部署与优先级见 [EDI 设置说明](dev-ops/edi-settings.md)。前端回归使用mock fetch；后端使用临时目录验证原子保存、版本冲突与启动绑定。

EDI 设置页面进一步简化：主体保留配置字段和按钮，字段范围、当前生效值与部署说明集中在“配置说明”弹窗；加载/保存/检查结果和错误均使用统一对话框。变更存储目录时点击保存才弹出迁移确认，取消不提交，确认后沿用后端迁移确认参数。输入校验同样通过弹窗反馈。

菜单加载优化：鼠标进入、键盘聚焦或触摸按下菜单时提前加载该页面的代码，预加载与React lazy共用Promise，失败可重试。只预加载代码，不提前调用业务接口。同一管理会话中完全相同的默认GET请求仅合并在途请求，完成后不缓存结果；切换令牌或发起写操作会清除合并索引，自带signal或自定义请求参数不合并。

## AS2与端口规模分页（2026-10-12）

通信事件AS2列表、工作流端口输入/输出改为后端游标分页和日期范围（每次最多31天），显示本页条数、上一页/下一页，不再请求精确总数。改变伙伴、节点、方向、日期、搜索或条数回第一页；旧结果不为新条件提供游标。搜索改为订单号/Message-ID/执行标识字面前缀，新页面不执行正文关键词搜索。其他业务列表保持原行为。

普通端口新原文仅返回最多64KiB预览，完整原文使用单次短期下载链接；详情说明预览，复制/格式化针对预览。旧内联原文仍按原方式下载。回归覆盖前后翻页、末页禁用、筛选重置及懒加载；部署与迁移限制见 [规模改造](dev-ops/archive-scale.md)。


## 846 MAP可视化配置修复（2026-10-12）

846 MAP增加与通用映射页面一致的双栏来源/目标字段展示和实际映射连线，复用MappingDrag及映射CSS。来源可读取CSV节点生成的Items/data小样本XML（256KiB，保留flatfile:column原列名），未上传时明确展示当前配置字段模型、无样本值。拖拽或依次点击来源与目标改变真实InventoryProfile；固定品牌、仓库=1条件以及执行器生成字段明确区分。目标段模型由既有846执行器固定，不开放未经实现的任意目标结构。样本只用于本次编辑，不作为模板持久化。

保留原库存配置API、revision、业务开关和发送确认。仓库JSON有效修改同步可视化，无效输入保留且阻止连线编辑，保存冲突保留当前输入。CSV端口仍为CSV→XML说明。前端135项通过，build/lint/typecheck通过，1440/1920/390视口现场只读检查；已重新打包重启且新工作流资源与构建逐字节匹配。未替用户保存映射或执行发送。证据详见docs/architecture/846-visual-mapping-fix-20261012.md。


## 冷热归档设置与历史查询（2026-10-12）

EDI设置增加独立数据归档区域：默认关闭、热保留90天、每类批次100条、间隔60秒；策略SQL版本CAS保存后立即生效，不依赖应用重启。运行状态为最近批次信息，不扫描全表计数。手动一批须确认，保存/错误/清理预览统一弹窗，错误保留编辑输入。

AS2及端口输入/输出新增当前记录/历史归档选择，切换重置游标。历史初次查询由服务确定最近历史日期窗口并回显，用户修改任意日期同时提交完整范围。历史原文与链路继续按需加载。清理只有有限候选和引用保护说明，没有删除操作。技术范围与验收见 [归档方案](architecture/edi-archive-phase2-20261012.md)。


## 2026-10-12 Agent 意图识别首期

Agent工具页新增OFF/ENFORCE意图识别模式和1–10秒识别预算，默认关闭，编辑后仅点击保存才修改设置。执行面板读取真实消息可选intent，显示业务目标、模型识别请求次数、需要补充信息/能力未开放/证据不足等停止原因；识别步骤不混入ReAct轮次。

旧消息无intent字段正常显示；澄清及不支持能力仍为COMPLETED，沿用终态停止轮询；停止执行和草稿确认保持原有入口。首期单轮能力限制直接展示在设置表单，不伪装分页续接或MCP语义路由已开放。前端验证使用mock，不修改实际生产Agent开关，详情见 [P1实施记录](architecture/agent-intent-recognition-p1-implementation.md)。


## Agent执行统计补充（2026-10-12）

AgentExecutionPanel及services/ai.ts新增可选telemetry，兼容旧消息。展示目标依赖/真实状态/尝试次数、请求与返回模型、供应商实际input/output/cache/reasoning tokens、带币种和价格版本的费用估算；缺项保持未知，不把字节估算当tokens或未知费用当0。上下文区明确保守UTF-8预算及压缩口径。Agent设置说明更新只读依赖边界；模型角色/长期记忆的专用管理UI尚未实现。验证：build、lint、typecheck与全部148项前端测试通过。详细后端边界见 [企业Agent说明](architecture/enterprise-agent-runtime-design.md)。


## 网页搜索入口（2026-10-14）

Tavily 与其他外部 MCP 服务统一在「AI 配置 → MCP 工具」配置；Agent 运行页只保留循环、意图和历史归档设置。「使用 Tavily 预设」填入固定端点 `https://mcp.tavily.com/mcp/` 和 Bearer，保存密钥后读取工具、选择 search/extract、启用并再次保存。固定端点的 search/extract 由服务端限定为只读；其他 MCP 服务仍需 `edi.mcp.authorizations` 部署授权。AI 对话输入框的「网页搜索」开启后对后续消息保持开启，直到手动关闭；每条消息及排队任务仍保存发送时的选择。未就绪时发送失败并提示到 MCP 工具页配置。外部搜索参数仍受伙伴和本方地址泄露拦截及次数预算限制。

2026-10-15 联调：Tavily 的 MCP 初始化返回 `text/event-stream`；旧客户端在读到匹配事件后先取消 HTTP 订阅，JDK HttpClient 因此以 `IOException` 结束请求，界面显示“连接失败”。现改为先完成响应再取消，并增加真实 HttpClient/本地 SSE 流回归。已在本机实例读到 `tavily_search`、`tavily_extract`，只开放这两项；crawl、map、research 保持关闭。

## DSH Our Free Model 接入（2026-10-15）

模型配置按「供应商 → 模型目录 → 默认及任务阶段」组织。每个供应商可登记多个模型 ID、显示名、上下文和最大输出；默认模型与意图识别、简单执行、复杂执行、直接答复等阶段可分别选用。对话输入区也可选择已配置模型，该选择随消息和队列任务保存；不选时沿用默认及阶段路由。旧版单连接入口已移除；存在已配置供应商时，运行时从供应商目录选择模型，未设显式默认绑定则使用目录中的第一个供应商。供应商配置只保存网关与密钥，登录仍由 DSH 处理。

供应商卡片支持从兼容 OpenAI 的模型列表接口自动获取模型：默认请求 `/v1/models`，也可为私有网关单独配置路径。已保存且端点未变化的供应商复用服务端加密密钥；新增或正在更换端点的供应商使用页面内尚未落盘的密钥，响应不会回传密钥。发现结果先进入可勾选候选区，再由用户导入模型目录，已有模型的容量设置会保留。若供应商没有返回上下文或最大输出元数据，页面明确标为“容量待确认”，导入时使用保守默认值，避免把猜测显示成供应商声明。

本项目的 WorkBuddy 国际版免费模型固定使用渠道转发 ID `workbuddy-ai/deepseek-v4.1-flash` 和 `18326` 网关；本机 DSH 插件模型定义为上下文 `1000000`、最大输出 `128000`。旧格式供应商缺少模型目录时自动补入这一容量，不会将同名的其他渠道模型当作免费渠道。是否免费以 WorkBuddy 实时模型目录的费率为准；当前用户截图显示该模型为 `Free now · x0.00`，这个状态可能随上游变化。配置容量表示该模型可接受的请求上限，Agent 各阶段仍可能按任务预算设置更小的本次输出上限。

「AI 配置 → 模型连接与角色 → 其他供应商」增加 DSH 插件预设。该插件是 DeepSeek Harness 的扩展，不能作为本项目 Java 服务的插件直接加载；本项目通过插件自带的 OpenAI 兼容本地转发接入。免费模型在 DSH 的 Our Free Model 页面开启「本地转发」并复制转发 API Key，再在本项目点击「接入 DSH 插件」，填写该 Key 和 DSH 模型清单中的模型 ID，保存、测试后可在「模型角色」中指定给业务阶段。此预设地址为 `http://127.0.0.1:18899/v1/chat/completions`，只适用于 DSH 和本项目后端运行在同一台机器；其他部署方式须填写后端可达的网关地址。登录凭据由 DSH 保管，本项目只加密保存转发 Key。免费/账号渠道的可用性和配额由各上游决定，预设模型 `kilo-auto/free` 需以实际清单和连通测试为准。

WorkBuddy 国际版是另一条渠道：2026-10-15 本机 `/v1/models` 确认 `workbuddy-ai/deepseek-v4.1-flash`，最小 Chat Completions 请求成功。页面增加「接入 WorkBuddy 模型」预设，目标为 DSH 渠道转发 `http://127.0.0.1:18326/v1/chat/completions`，填写的是 DSH「网关设置」里的渠道转发独立 Key；这与 `18899` 免费模型转发的开关和 Key 不是同一项。用户账号只在 DSH 登录，角色绑定可覆盖默认模型名。

同日修复：模型 URL 校验原先一律要求 HTTPS，导致本机 DSH 渠道转发保存失败。现在仅对数值回环地址 `127.0.0.1`、`[::1]` 开放 HTTP；远程地址及 `localhost` 仍须 HTTPS，账号、查询参数和片段继续拒绝。

## 设置页子导航与连通测试卡片（2026-10-14）

AI 配置与 EDI 设置不再在一个页面里用 Tabs 堆叠：进入页面后左侧导航在当前菜单下展开子项，路由为 `#/ai-settings?tab=model|providers|agent|mcp|logs|analysis`、`#/edi-settings?tab=runtime|archive`，未知或缺省 tab 回到第一项。子项定义集中在 `components/layout/navigation.ts`。AI 对话新增 `AS2_TEST` 计划卡片：确认后才真实发送测试报文，成功或失败（FAILED）都可跳转通信记录核对。
