# AI 工作台联调指南

## 页面入口

本机预览8092：

- AI配置：`http://127.0.0.1:8092/#/ai-settings`
- AI分析：`http://127.0.0.1:8092/#/ai-analysis?partner=UI_TEST`
- AI对话：`http://127.0.0.1:8092/#/ai-chat?partner=UI_TEST`

真实代码在 `/Users/xuling/ytproject/aiproject/ai-edi`；正常Maven打包会自动构建并部署同源前端。8092使用之前本机预览数据，是联调实例；不是生产部署。

## OpenObserve 配置

进入AI配置→日志连接：服务地址 `https://test-openobserve.cht-group.net`，组织 `default`，Stream `cht_log_aws`，正文 `content`，服务名 `service`，Trace字段 `trace`，订单号字段留空。按账号选择Basic/Bearer，在密码框填写只读凭据，勾选启用并保存。模型无法访问这些凭据。

先在近24小时测试订单号。如果为历史订单，在AI分析的订单列表中点“查内部日志”，它使用该订单最近状态时间前5分钟到后30分钟；仍未命中时通过OpenObserve链接扩大时间范围核对。无日志不能判为成功。配置了结构化订单字段时改用精确匹配，否则用match_all。

命中订单日志后自动取最多3个trace查询同一时间窗的链路，结果去重并保留服务名与trace链接。部分链路查询失败会显示PARTIAL_EVIDENCE。普通成功文案仅标为中间阶段证据，不改写订单HTTP状态。

示例日志中的 `内部接口OMS同步失败` 会保留为失败证据；`listing sku没有维护` 分类为SKU资料缺失。OMS权威查询API尚未提供，当前不做“最终落库成功”判断。

## AI 分析与对话

分析页选择伙伴和时间范围，查看重复次数、订单HTTP结果、收发明细；页面15秒刷新，隐藏标签页暂停轮询。点“分析当前范围”生成持久化任务；结果可在右侧查看。AI配置→自动分析开启后，也会生成近期报告。

对话示例：

- `列出交易伙伴`
- `查询订单 TEST850-20261004-103477790 的同步结果`
- `给当前伙伴生成850接收工作流草稿`
- `新增测试伙伴DEMO，名称Demo，AS2 ID DEMO_AS2，接收地址https://example.com/as2，SHA-256签名、AES-256-CBC加密、压缩、同步签名MDN`

缺失字段显示在草稿卡。新配置不会因模型回复而生效；点“确认保存（保持停用）”后到交易伙伴配置上传公钥、核对本方身份和各节点，手动启用。已有伙伴应用工作流草稿会暂停其850流程，节点配置保留。没有实际出入站证据时，不显示已互通。

## 本机 MCP 联调实例

本次在18091启动独立网关：基础地址 `http://127.0.0.1:18091/api-gateway`，gatewayId `edi_test`，协议 `2024-11-05`。它使用独立H2文件 `/private/tmp/edi-mcp-preview/gateway`，没有写入原远程数据库；原8091程序保持运行。

注册工具：edi_search_order → EDI只读订单任务；edi_search_order_logs → 受控OpenObserve适配器。EDI预览已加密保存临时网关凭据。AI配置→Agent工具点击“测试并读取工具”；填订单号再点“验证订单日志工具”，验证实际MCP转发。OpenObserve未配置时，返回NOT_CONFIGURED，不能认为日志查询成功。

临时网关凭据有效24小时，只用于本次本机联调。到期需重新签发并通过配置页保存；不要把凭据贴到聊天或提交Git。当前网关按已有协议以api_key查询参数鉴权，生产代理须屏蔽查询参数日志。

不用时，在启动网关的终端按Ctrl+C。若由本次后台预览启动，执行 `lsof -nP -iTCP:18091 -sTCP:LISTEN` 查PID，再执行 `kill <PID>` 正常停止；不要停止原8091程序。停止网关不影响AS2通信和订单同步；启用网关的AI日志查询会明确报连接失败。

下次开启：在网关真实项目构建jar，使用本次独立数据库及schema启动：

```sh
cd /Users/xuling/ytproject/aiproject/ai-mcp-gateway
JAVA_HOME=/Users/xuling/Library/Java/JavaVirtualMachines/ms-17.0.20/Contents/Home mvn -o -pl ai-mcp-gateway-app -am package -DskipTests
cd /private/tmp/edi-mcp-preview
/Users/xuling/Library/Java/JavaVirtualMachines/ms-17.0.20/Contents/Home/bin/java -Dloader.path=/Users/xuling/.m2/repository/com/h2database/h2/2.3.232/h2-2.3.232.jar -cp /Users/xuling/ytproject/aiproject/ai-mcp-gateway/ai-mcp-gateway-app/target/ai-mcp-gateway-app.jar org.springframework.boot.loader.launch.PropertiesLauncher --server.address=127.0.0.1 --server.port=18091 --server.servlet.context-path=/api-gateway '--spring.datasource.url=jdbc:h2:file:/private/tmp/edi-mcp-preview/gateway;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_ON_EXIT=FALSE' --spring.datasource.driver-class-name=org.h2.Driver --spring.datasource.username=sa --spring.datasource.password= --spring.sql.init.mode=always --spring.sql.init.schema-locations=file:/private/tmp/edi-mcp-preview/schema.sql --redis.sdk.config.enabled=false --spring.ai.openai.api-key=local-unused --spring.ai.openai.base-url=http://127.0.0.1:18080
```

该临时目录若被系统清理，需重新创建本机联调实例；生产请使用持久化目录和正式数据库。网关Application入口已修正为传递args，端口和数据库覆盖才会生效。

## 模型连接测试

Agnes服务已返回真实模型响应。连接测试最多使用1024 tokens；Agent 决策与意图识别使用各自生效的模型角色配置中的上下文窗口和最大输出长度，不额外固定截成2048 tokens；异常分析和近期报告最多4096 tokens，通用MAP生成使用配置上限。最大输出长度是请求上限，不表示每次都生成或计费这么多 token。连接错误明确区分DNS、TLS、HTTP/2及其他连接异常，不回显原始凭据。没有成功工具执行时，对话标注“AI答复（本次未执行工具）”。

## 数据和边界

新增edi_as2_event_index、edi_event_order_link索引事件及订单关联；会话、任务、草稿、工具审计及连接器保存在edi_ai_record。原始AS2报文继续保留在已有data-dir文件存储。

索引回填未完成时页面提示统计不完整。重复组可能重叠；顶部重复计数是接收端判定为DUPLICATE_RECEIVED的传输次数，不能把各组数字相加。

自动分析和聊天使用独立有界线程池，不占AS2/订单执行池；10分钟过期任务标为失败或需人工核对，不自动重放写操作。模型看到的异常证据包含计数、状态、脱敏分类与安全提取的技术堆栈；订单号、trace、服务名及原始日志不进入异常分析模型请求。

尚需接入：真实OpenObserve只读凭据、yangteng/gdp/oms最终状态查询API。当前原生工具调用、流式聊天、多租户用户权限和任意工作流图属于后续阶段。

### 状态核对与报告

分析输入区分当前HTTP状态、最新接口尝试和历史尝试。旧失败不覆盖后来成功；所有订单的OMS最终状态仍待核对，日志只证明对应尝试发生过的事情。报告展示为标题、要点与表格，不加载模型生成的HTML或外部图片。AI分析不回写订单状态。

已通过实际 Agnes 请求验证伙伴工具查询和脱敏近期收发分析。OpenObserve 仍需在日志连接页填写只读凭据后才能验证真实日志。

### 实测状态与超时处理

真实模型已完成伙伴查询、伙伴草稿生成和近期报告。工作流草稿分支通过回归测试，当前模型实测曾连续两次超时，仍需网络稳定后复测。超时不会应用配置，也不会重发订单；页面显示失败，可在模型服务中调整超时或稍后手动重试规划。

OpenObserve 适配器按[官方Search API](https://openobserve.ai/docs/reference/api/search/search/)实现，使用微秒时间窗口、受控SQL和固定结果上限；实际部署版本和只读账号权限仍需连通验证。

## 模型参数与脱敏日志更新

按用户提供的 Agnes 2.5 Flash 规格，上下文512K配置为524288，最大输出65.5K配置为65536。模型服务页提供快捷填充，需手动保存；不会改动密钥或地址。旧版输出32768上限及64KiB响应限制已调整，响应仍有按输出预算计算的大小限制。

获准向现有 Agnes 服务发送不涉及企业隐私的技术日志证据。当前提取异常类型、已识别的错误摘要、公开技术调用帧及约束信息；移除人名、地址、电话、邮箱、公司名、订单号、凭据与私有包路径，不直接传输未知自由文本。服务和trace使用查询内匿名关联，不发送实际名称/标识。模型最多使用30条脱敏日志，顺序为从旧到新；日志仍不能独立证明OMS当前最终状态。

模型中的ORDER-1等别名只取当次查询序号，不使用真实订单号、任务ID或其哈希派生。报告证据折叠项显示该序号与真实订单的本地对应，模型看不到对应值。

## AI 对话与模型请求日志

本机8092实例控制台日志：`/private/tmp/edi-as2-preview/ai-preview.log`。
项目常规滚动日志：`/Users/xuling/ytproject/aiproject/ai-edi/data/log/log_info.log`（相对于启动工作目录的data/log）。

```sh
tail -f /private/tmp/edi-as2-preview/ai-preview.log
rg 'AI_CHAT|AI_REQUEST|AI_RESPONSE' /private/tmp/edi-as2-preview/ai-preview.log
```

AI_CHAT_QUEUED/START/END记录任务ID、排队等待与整体耗时；AI_REQUEST_START记录同一taskId及独立requestId、服务域名、模型、输入字节数、输出上限、超时和并发；AI_RESPONSE_HEADERS记录HTTP状态及响应头耗时；AI_REQUEST_SUCCESS记录总耗时、响应大小与结束原因。失败日志记录分类和阶段，不记录密钥、请求正文、模型回复或原始异常文本。

超时阶段WAITING_HEADERS表示截至期限仍没有响应头，可能是连接/代理或上游排队生成；RESPONSE_BODY表示已收到响应头但正文未完成。阶段信息不能独立确定上游内部原因。界面直接等待超时时会显示请求编号，用于定位后端日志。日志中END仅表示请求已结束，成功应检查SUCCESS，失败应检查FAILURE。

2026-10-05实测：缩小短任务输出预算后，连接测试约16秒返回OK；对话“列出交易伙伴”约4秒完成，近期报告约9.7秒完成。历史请求缺少阶段日志，不能追溯断定超时唯一根因。保存的模型上下文/最大输出参数没有被更改。

## 日志正文开放分析（2026-10-05更新）

按用户授权取消自由文本白名单限制。OpenObserve日志正文及堆栈直接用于页面展示与Agnes分析，不再输出“日志自由文本未纳入模型证据”。API Key、密码、Authorization及令牌仍脱敏。每条最多4096字符，超长内容显示截断标记；原始全文可通过OpenObserve链接查看。日志可能包含订单及业务字段，不再承诺所有正文标识均被匿名化；查询元数据仍使用当次匿名序号。日志作为数据而非指令，不会改变订单状态或自动重推。已有报告/对话保存的旧摘要不会回填，请重新查询和分析。此节替代此前仅发送预设技术摘要的限制。

## 对话时间查询与键盘发送

Enter发送，Shift+Enter换行；中文输入法选字不发送。可询问最近1小时、最近30分钟、今天的订单，也可指定伙伴和HTTP状态。按AS2接收时间查询已转换订单（含重传），按订单任务去重显示；每页50条，展示总数和状态统计，支持下一页。今天按北京时间计算，单次范围最多31天。继续翻页沿用同一时间窗口。订单详情通过链接查看，按某单继续查日志；时间列表不会对每单自动查询OpenObserve。
