# ai-edi

自研的 EDI（电子数据交换）平台，通过 AS2 + ANSI X12 与分销商交换业务单据，并引入 AI 降低伙伴对接和异常处理的人力成本。

目标是逐步替代目前在用的商业 EDI 软件（知行之桥），在保持报文收发稳定可靠的前提下，获得自主可控的数据链路和 AI 能力。

> 当前状态：伙伴配置、同步AS2、850订单接收、855 Webhook订单确认、997回执和AI对话已连接真实后端。850与855在工作流模块分别配置，其他业务单据按路线图推进。

## 业务场景

| 单据 | 名称 | 方向 | 说明 |
| --- | --- | --- | --- |
| 850 | Purchase Order | 分销商 → 我方 | 接收采购订单，推送到分销平台系统 |
| 855 | PO Acknowledgment | 我方 → 分销商 | 订单确认（接受、拒绝、改量改价） |
| 856 | Advance Ship Notice | 我方 → 分销商 | 发货通知，含发货/订单/包装/商品层级 |
| 846 | Inventory Inquiry/Advice | 我方 → 分销商 | 库存同步 |
| 810 | Invoice | 我方 → 分销商 | 发票（规划中） |
| 997 | Functional Acknowledgment | 双向 | 功能确认，按伙伴协议生成与跟踪，不对 997 再回 997 |

一条完整的订单链路：分销商经 AS2 发来 850 → 回 MDN 与 997 → 订单通过接口推送到分销平台系统 → 回 855 → 发货后回 856 → 开票后回 810。846 从内部系统发来的邮件附件同步。

本系统不直接对接 ERP（公司内部供应链系统），而是和知行之桥一样，通过 HTTP 接口与分销平台系统交互。

## 关键约束

- **规模**：目前 3 家分销商，每天约 11185 份报文。
- **大文件**：单份 846 库存文件约 187MB。AS2 签名/加密/压缩/MIC、X12 生成与解析、从分销平台取数都必须流式处理，不能整份载入内存；报文文件存磁盘或对象存储，数据库只记元数据。大文件使用异步 MDN。
- **伙伴对接方式**：双方交换公钥证书、接收 URL、AS2 ID。迁移时沿用知行之桥现有的私钥、证书、AS2 ID 和 URL，在我方代理层切换路由，分销商无需改动。

## 设计思路

- **主流程确定性**：AS2 收发、X12 解析与生成、映射、控制号管理都由规则引擎完成，不依赖 AI，保证结果可重复、可追溯。
- **AI 用在接入、校验、诊断、查询和配置环节**：对话与表单共同维护 AS2 配置草稿；AI 通过受控工具校验、搭建测试通道并执行已授权的通信测试。生产配置启用和业务报文重发需要确认，由确定性服务执行。
- **数据最小化**：不把整份报文（尤其是 187MB 的 846）交给大模型，只提交解析后的结构化摘要、差异和错误上下文；涉及价格、客户等敏感字段时先脱敏，或使用私有化部署的模型。

### 对话式 AS2 伙伴接入

用户提供双方 AS2 身份、公钥、接收地址、签名 / 加密算法、压缩、MDN、白名单和认证等信息，系统同步生成可编辑的配置草稿。校验后建立隔离测试通道，生成本方交接资料，验证双向通信及回执，再确认启用。配置变更使旧测试失效，版本与操作全程可追溯。私钥及密码走受控管理，模型只接触引用。AS2 连通和 X12 业务验收分别管理。

对话式接入原型仍为模拟，不调用模型或连接分销商。独立的“交易伙伴”页面已实现真实参数保存、X.509 公钥证书解析和单据规则保存。完整交互见 [UI 设计](docs/design/ui-design.md)，后端契约、权限与状态机见 [技术方案第 14 节](docs/design/tech-design.md#14-对话式-as2-伙伴接入)。

### AI 赋能规划（按优先级）

| 优先级 | 能力 | 做什么 | 形式 |
| --- | --- | --- | --- |
| P0 | 异常诊断 | 997 拒收、TA1、MDN 失败、签名验证失败时，结合报文片段和伙伴规则，用中文说明原因、定位字段、给出修复建议 | 自动生成诊断，人工处理 |
| P0 | 单据链路核对 | 按 PO 串联 850 / 855 / 856 / 810，发现"超时未回 855""856 数量与 850 不符""发票金额与订单不一致"等问题并汇总成日报 | 规则判定 + AI 归因和摘要 |
| P1 | 850 入单校验 | 推送分销平台前检查价格、数量、SKU、单位、收货地址是否异常，对照历史订单给出风险提示 | 规则拦截明确错误，AI 标注疑似异常，人工放行 |
| P1 | 846 发送前检查 | 与上一份库存文件比较 SKU 数量、库存总量、清零 SKU 比例，异常时阻止发送并解释原因 | 统计规则判定，AI 解释差异 |
| P1 | 自然语言查询 | "PO 12345 发 856 了没""上周哪些订单没回 855""某分销商证书哪天过期" | AI 把问题转成对报文和单据库的受限查询，只读 |
| P2 | 商品匹配 | 分销商商品编码 / UPC 与内部 SKU 自动对应，新 SKU 首次出现时给出候选 | AI 推荐，人工确认后入库 |
| P2 | 映射维护辅助 | 分销商发来新版实施指南时，比对差异并生成映射规则修改草稿和测试报文；新伙伴对接时同样适用 | AI 生成草稿，测试通过后人工发布 |

目前只有 3 家分销商，新伙伴对接的频率不高，因此映射辅助放在 P2；每天上万份报文的异常处理和单据核对是更直接的人力节省点，放在 P0。

## 规划的业务领域

| 领域 | 职责 |
| --- | --- |
| partner | 交易伙伴档案：AS2 ID、URL、签名/加密/压缩/MDN 参数、ISA/GS 标识、各分销商的规则差异；证书管理、到期提醒、新旧证书并存 |
| transport | AS2 收发（流式处理大文件）、同步/异步 MDN、重试 |
| translation | X12 解析与生成、ISA/GS/ST 信封、控制号、997 |
| mapping | X12 与内部标准单据模型互转，按伙伴配置规则 |
| document | 850/855/856/846/810 单据状态跟踪，按订单串联上下游单据 |
| monitor | 报文追踪、告警、重发 |

候选开源组件：AS2 使用 [phax as2-lib](https://github.com/phax/as2-lib)，X12 使用 [StAEDI](https://github.com/xlate/staedi)（均为 Apache 2.0）。

## 工程结构

基于 DDD 分层（参考 xfg-frame-archetype 脚手架），与 `ai-mcp-gateway` 保持一致：

```
ai-edi
├── ai-edi-api             对外接口定义、DTO、统一响应 Response
├── ai-edi-app             启动入口、配置类、application-*.yml、MyBatis mapper
├── ai-edi-trigger         触发层：http 接口、job 定时任务、listener 监听
├── ai-edi-case            编排层：串联多个领域完成业务用例（含策略树框架）
├── ai-edi-domain          领域层：各业务领域的模型、服务、仓储/端口接口
├── ai-edi-infrastructure  基础设施层：DAO/PO、仓储与端口实现、外部 HTTP 网关
├── ai-edi-types           公共类型：常量、枚举、异常
├── docs/design            技术方案（tech-design.md）
├── docs/dev-ops           Docker Compose、建库 SQL、部署脚本
└── frontend         控制台前端源码（HTML / CSS / JavaScript，随后端一起部署）
```

前端随后端一起打包，启动后访问 <http://127.0.0.1:8091/#/partners>，无需单独启动前端。伙伴配置页使用同源 API，不能通过 8765 的静态服务器保存配置。工作流和订单同步也使用真实后端，其他页面仍为原型。

前端源码统一维护在 `frontend/`，不要修改 `ai-edi-app/target/classes/static/` 中的构建副本。Maven 构建时自动将 HTML、CSS、JS 和 assets 复制到 Spring Boot 的 `static/` 并打入 JAR。每次修改前端后重新执行 `mvn clean package`，部署生成的 JAR 并重启后端即可更新页面，无需另起前端服务或单独部署 Nginx。生产配置、数据库和 AS2 持久化目录仍需按后端部署要求配置。

模块依赖：`app → trigger / infrastructure`，`trigger → case → domain → types`，`infrastructure → domain`。

## 技术栈

Java 17 · Spring Boot 3.4.3 · MyBatis · MySQL 8 · OkHttp / Retrofit · Guava · Spring AI（已引入 BOM，按需添加 starter）

## 快速开始

当前本机端口固定为：EDI 前端与后端共用 **8091**；MCP 网关后端 **18091**，网关管理页面 **18093**。两个项目可以同时运行。

### 一条命令启动 EDI 前后端

需要 JDK 17、Maven、Node/npm 和 Python 3。在项目根目录执行：

```bash
cd /Users/xuling/ytproject/aiproject/ai-edi
bash scripts/dev.sh
```

脚本会构建包含 React 前端的 JAR、在后台启动 EDI 后端，然后打开 <http://127.0.0.1:8091/#/partners>。前端由 Java 服务直接提供，无需另外启动 Vite 或静态服务器。EDI 后端日志位于 `data/dev/backend.log`。

如果本项目已在终端或 IDEA 正常运行，脚本会复用已有实例，避免重复启动。修改代码后用 `restart` 重新构建并重启：

```bash
bash scripts/dev.sh restart
bash scripts/dev.sh status
bash scripts/dev.sh stop
```

已有最新 JAR 时，可以加 `--no-build` 跳过打包；加 `--no-open` 可以不打开浏览器。`restart` / `stop` 只停止本项目的 EDI 进程；DSH、Our Free Model 插件、MCP 网关及其他项目的进程均由各自项目管理。在 IDEA 里启动的本项目实例同样会被这两条命令停掉。

```bash
bash scripts/dev.sh start --no-build
```

当前 `dev` 配置连接远程 MySQL `193.112.200.12:13306/ai_edi`，不是旧 H2 文件库。原业务数据已迁移；AS2 报文、私钥及文件配置保存在项目 `data/as2/`，原密钥密码从 `.env.local` 加载。请一起保留和备份数据库、`data/as2/` 与 `.env.local`，不要把密钥文件提交 Git。

### 接入 OpenAI 兼容模型

在「AI 配置 → 模型 → 添加模型供应商」新建连接。每个连接有独立的名称、基础地址、API Key、模型目录和默认模型。同一个服务可以添加多次，已配置的连接无需重建。

1. 填写名称和基础地址。远端使用 HTTPS，本机可用 `http://127.0.0.1:端口`。本机指 EDI 后端所在的运行环境，容器内的回环地址通常无法访问宿主机。仅未启用鉴权的本机 HTTP 接口可留空密钥。
2. 默认使用 `/v1/chat/completions` 与 `/v1/models`。基础地址已有 `/v1` 时自动去重，非标准路径在「高级设置」里调整。更换请求地址时重新填写对应密钥。
3. 点击「获取模型与容量」，勾选需要的模型再导入。若服务不提供模型列表，可直接填默认模型 ID 或手动添加。确认上下文和输出预算后保存，展开连接测试默认模型，再按任务绑定模型角色。
4. 本机网关与云端使用同一入口。例如已开启转发的 DSH 可填 `http://127.0.0.1:18899`，Ollama 可填 `http://127.0.0.1:11434`。请按实际服务填写端口和模型 ID。EDI 不负责启动这些服务。

**可选的本机容量补充**。网关只公布模型 ID 时，可在 AS2 数据目录创建 `ai/model-capacities/<供应商ID>.json`。供应商 ID 见保存后的名称下方。文件的 `endpoint` 必须与模型列表完整 URL 相同，`generatedAt` 为毫秒时间戳，`models` 以模型 ID 为键，值含 `context_window` 和 `max_tokens`。仅补齐列表中已有模型的缺失值，快照有效期 15 分钟。

<details>
<summary>旧版 DSH 容量导出配置（可选）</summary>

使用 Our Free Model 的 **渠道网关**时，可将 `scripts/dsh-model-capacities.mjs` 复制到 `~/.dsh/profiles/desktop/`，在同目录的 `cordis.patch.yml` 追加以下条目。将端口改成 EDI 中配置的渠道网关端口，`snapshot` 设为实际 AS2 数据目录下的 `ai/dsh-model-capacities.json` 绝对路径。AS2 数据目录由 `EDI_AS2_DATA_DIR` 指定，默认相对于 EDI 工作目录为 `data/as2`。启动 EDI 后该目录应可由运行 DSH 的同一用户写入。

```yaml
- insert:
    - id: ai-edi-model-capacities
      name: ./dsh-model-capacities.mjs
      config:
        endpoint: http://127.0.0.1:18326/v1/models
        snapshot: /path/to/ai-edi/data/as2/ai/dsh-model-capacities.json
```

DSH 启动、渠道变化和定期刷新时会导出容量。EDI 的「获取模型与容量」优先使用网关返回值，并用同地址、同模型且 15 分钟内生成的快照补齐缺少的字段。此配置位于 DSH 桌面 profile 里，会随 Our Free Model 升级保留。卸载时移除该配置条目和容量文件即可。

</details>

### 启动网关并查看工具

网关是独立项目，在另一个终端执行：

```bash
cd /Users/xuling/ytproject/aiproject/ai-mcp-gateway
bash scripts/dev.sh
```

该命令会同时启动网关后端和静态管理页面，并打开 <http://127.0.0.1:18093/admin.html#dashboard>。默认连接网关远程 MySQL `ai_mcp_gateway_v2`；它与 EDI 的 `ai_edi` 库分开。

管理页「API 设置」应为 `http://127.0.0.1:18091/api-gateway`。在「工具配置」选择 `edi_test` 可查看 `edi_search_order` 和 `edi_search_order_logs`。旧的本机 8091 / 8093 网关地址会在页面加载时自动迁移到 18091；其他自定义地址保留。

网关也支持 `bash scripts/dev.sh restart`、`status` 和 `stop`。更完整的说明见 [网关 README](../ai-mcp-gateway/README.md) 和 [EDI MCP 配置说明](docs/mcp-gateway-setup.md)。

### 使用 IDEA 或手动启动 EDI

IDEA 运行 `ai-edi-app` 的 `com.yt.ai.Application`，JDK 选择 17，Working directory 为本项目根目录。默认 `dev` 环境、端口 8091；运行前先停止由启动脚本运行的 EDI，避免数据目录锁和端口冲突。

手动打包运行：

```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home
mvn package -DskipTests
"$JAVA_HOME/bin/java" -jar ai-edi-app/target/ai-edi-app.jar
```

`JAVA_HOME` 按本机安装路径调整。修改前端后也需重新打包；前端资源会自动进入 JAR。生产数据库通过 `DB_URL`、`DB_USERNAME`、`DB_PASSWORD` 注入，开发数据库可通过 `SPRING_DATASOURCE_*` 覆盖。

### 伙伴配置使用

更新代码后重新构建并重启后端，在 <http://127.0.0.1:8091/#/partners> 创建伙伴，填写双方 AS2 ID、伙伴接收地址、签名和加密算法、压缩、MDN、超时及 X12 信封参数。保存后可以上传伙伴公钥证书（PEM / DER / CER，最大 64KB）并按单据类型录入规则。修改已有伙伴时编码保持不变；停用通过“配置状态”完成。

本阶段使用已有 `edi_partner`、`edi_certificate`、`edi_doc_rule` 三张表，无新增表。证书保存有效期、主体和 SHA-256 指纹，只接受当前有效的单张 X.509 公钥证书。规则按“伙伴 + 单据类型 + 规则键”更新。

已接入本方 AS2 身份创建/PKCS12 导入、公钥下载、通信安全策略与 IP 白名单、小文件同步 AS2 收发、签名 MDN 校验、文件持久化与重复投递回执重放。请先配置 `EDI_AS2_KEYSTORE_PASSWORD`；远程管理和代理部署必须设置 `EDI_AS2_ADMIN_TOKEN`。具体操作见 [AS2 双向互通联调](docs/as2-interop/README.md)。850 已支持信封校验、XML/JSON 转换、持久化任务和内部接口推送，见 [850 联调说明](docs/as2-interop/order850.md)。997、异步 MDN、大文件和其他业务单据尚未接入，通用单据规则仍只保存。

接口入口为 `/api/admin/partners`：GET 列表、GET `/{code}`、POST 创建、PUT `/{code}` 更新；GET / POST `/{code}/certificates` 读取或上传伙伴公钥；GET / PUT `/{code}/rules` 读取或保存规则。

## 路线图

1. **伙伴通信**：完成本方/伙伴配置与同步 AS2 小文件收发，使用知行之桥测试工作区双向验证 MDN；补齐 X12 校验与 997。
2. **850订单同步**：AS2 → X12转XML → 伙伴映射 → 内部 REST，验证多行订单与幂等。
3. **855订单确认**：内部 Webhook JSON → MAP业务段 → X12信封 → AS2。
4. **856标发**：内部 Webhook JSON → 伙伴发货层级映射 → X12 → AS2。
5. **846库存同步**：邮箱附件抓取 → 邮件主题路由 → XML/846 → AS2，另行实现大文件与异步 MDN。
6. **AI与发票**：将已验证配置操作开放给自然语言工具调用，随后接入810。

## Java 测试门禁

应用测试默认开启。核心链路改动执行 `./scripts/test-java.sh protocol`；功能回归用 `functional`，负载验证用 `load`。环境需要 JDK 17 和 Maven；离线可设置 `MAVEN_OFFLINE=true`。完整说明见 [Java 测试门禁](docs/dev-ops/java-test-gates.md)。

### AI 对话 Agent

AI 对话支持可配置的 ReAct 循环与执行过程展示，可连接网页搜索/阅读等外部 MCP 工具。打开 **AI 配置 → Agent 工具** 设置循环、工具和总耗时预算，并添加 MCP 服务；默认循环8次、工具8次、总耗时180秒。外部工具先读取清单，再选择并启用；配置草稿仍需人工确认保存。[完整使用与开发说明](docs/agent-runtime.md)。

持久化代码遵循应用编排 → 领域 Repository 接口/状态规则 → 基础设施 Repository → Mapper 的依赖方向。数据库 SQL 统一由 Mapper 管理，详细规范见 [持久化分层说明](docs/persistence-layering.md)。

### 855 订单确认 Webhook

内部系统提交 `OrderConfirmation` JSON后，EDI直接生成855 X12，无需先转换XML。执行 `bash scripts/dev.sh restart` 后，进入「工作流 → 选择伙伴 → 855订单确认 → 编辑工作流 → 校验链路 → 发布工作流 → 点击Webhook节点」，设置伙伴专用Webhook令牌、接收开关及手动/自动发送方式。Webhook与前后端共用8091：`POST /api/webhooks/partners/{partnerCode}/order855`。默认关闭接收及自动发送；当前按提供的004010/00/AC样例实现，支持多行、持久化去重、MDN及997关联、异常核对。配置、请求示例、数据库初始化和公网代理说明见 [855操作文档](docs/as2-interop/order855.md)。

工作流模块同时支持850（AS2接收→X12→映射→HTTP）与855（Webhook→MAP业务映射→X12信封→AS2发送）。端口配置来自该伙伴实际绑定的工作流；未使用Webhook的伙伴不会显示其配置入口，也不能直接通过API保存。订单列表新增当前订单状态，按真实850/855记录显示同步、待确认和确认回传进度。

### 自行组装工作流

进入「工作流 → 选择伙伴 → 编辑工作流」，从端口库添加Webhook、REST、X12、AS2、MAP节点，拖动位置、连线和配置节点名称。支持「保存草稿 → 校验链路 → 发布工作流」，草稿与运行版本分离，布局重启后保留。新建810发票、846库存等流程可先组装保存；需完成对应单据执行器后才能发布。目前可运行850与855的受支持链路，发布不会自动打开业务发送。

订单确认移到侧边栏「订单确认」（`#/confirmations`），工作流页面仅管理流程和端口。操作、接口、数据表及拓展方式见 [工作流组装文档](docs/workflow-builder.md)。

### 通用 MAP 端口

配置归属：交易伙伴配置保存AS2、X12等共用设置；MAP来源模板、目标模板、映射规则及版本保存在当前EDI数据库的 `edi_workflow_mapping` 表，按伙伴与工作流（850/855）隔离。启动时自动迁移旧850本地映射，保留版本和原文件；数据库已有配置优先。请在对应工作流点击MAP编辑，伙伴配置不再提供MAP入口。

850与855共用左右模板和字段连线编辑器，配置按伙伴、工作流隔离。点击工作流MAP节点，替换来源/目标模板，配置字段、固定值、条件和明细循环，测试后保存。850未配置来源时显示内置示例；左侧可上传实际850 X12/XML，右侧上传内部系统订单JSON/XML，保存后恢复模板与连线。855默认左侧OrderConfirmation JSON、右侧855 X12业务段；MAP规则用于真实Webhook接收，下一步共用X12端口组装交换头与信封。历史确认的冻结报文保持原版本。详细操作及API见 [工作流与MAP配置教程](docs/workflow-builder.md#通用-map-模板配置)。

### 856 ASN 标发

支持内部ASN JSON → MAP包裹/商品嵌套映射 → X12生成 → AS2发送。选择856工作流、编辑校验并发布，点击MAP和Webhook配置；X12方向随工作流保存，850接收解析，855/856发送生成。接收及自动发送默认关闭。业务导航新增独立「发货记录」（`#/shipments`），默认展示所有伙伴的856 ASN，包括未关联850订单的记录；订单列表保留累计发货状态和前往发货记录的入口。支持包裹/商品/物流明细、按订单筛选各次ASN和订购/已发/剩余数量核对；850列表显示未发货、部分或全部发货，异常明确待核对。规则按伙伴+856独立入库，ASN幂等及MDN核对沿用可靠发送机制。操作与限制见 [856操作文档](docs/as2-interop/order856.md)。

### 内部系统调用 Webhook

发布855或856工作流后点击Webhook节点，配置鉴权开关、生成令牌、IP/CIDR白名单和EDI访问地址。页面生成节点独立URL、POST请求头、curl和JSON示例。开启鉴权时携带 `Authorization: Bearer <Webhook令牌>`；IP限制可同时启用。接收成功返回202，实际回传在订单记录查看。详细说明与代理设置见 [Webhook对接文档](docs/as2-interop/webhook.md)。

997回执在855确认、856发货及AS2通信记录中独立展示，所有X12出站类型共享跟踪，显示等待/接受/拒绝/部分接受/超时，不把MDN作为997。回传仍使用同一个AS2接收入口，详见 [997配置与排障](docs/as2-interop/x12-ack.md)。

### 查看真实 MDN /997原文

进入订单详情的「链路日志」，或订单确认、856发货记录、AS2通信事件详情，查看「MDN与997收发日志」。可分别查看我们返回的MDN、对方返回的MDN、回复及收到的997，核对方向、时间、关联Message-ID和处理结果，并复制原文或下载原始字节。新发送的X12输入和原始MDN MIME会持久化存档；历史缺失的回执不会重新生成。详见[997回执说明](docs/as2-interop/x12-ack.md#在链路日志查看原文)。

### 查看工作流端口输入输出

打开侧边栏「运营 → 工作流」，选择交易伙伴及850/855/856工作流，点击AS2、X12、MAP、REST或Webhook节点，在「输入 / 输出」查看记录。支持订单号、报文内容关键词、通信标识搜索及分页；查看原文使用独立弹窗，自动格式化JSON/XML/X12，可切换原始文本、复制原文及下载原始文件。AS2弹窗可查看收发链路，关联MDN/997支持按订单号查找。首次打开会后台索引已有存档，缺失的历史中间报文不会重新生成。详见[工作流端口输入输出](docs/workflow-builder.md#工作流端口的输入与输出)。侧边栏855业务列表名称为「订单确认」。

## 846库存同步

支持内部系统直接通过Webhook上传CSV，执行`Webhook → CSV → MAP → X12 → AS2`，每个批次生成一个完整846，不再依赖邮件。默认上传上限256MiB，异步处理并在「库存同步」查看完整文件、MDN与997。

配置步骤、大文件调用示例、代理限制和映射约定见[846库存同步指南](docs/846-inventory.md)。启动仍使用本文的一键启动脚本和8091端口。

## 提示词管理

AI系统提示词和输入模板集中在 `ai-edi-app/src/main/resources/prompts/`，由 `PromptCatalog` 加载和校验。修改、版本管理及prompt-optimizer迭代流程参见 [提示词管理与优化](docs/prompt-management.md)。
