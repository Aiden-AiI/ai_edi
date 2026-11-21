# 855 订单确认：Webhook JSON 直接生成 X12

当前实现：通用MAP端口，默认模板按 2026-10-06 提供的 JSON/X12 样例映射。仅支持 `DocumentType=00`、`ConfirmationStatus=AC`、004010、多行 `OrderItem` 数组。接收业务确认的来源是内部系统 webhook，不根据 850 同步成功自行推断订单是否接受。

## 启动与配置

在项目根目录执行 `bash scripts/dev.sh restart`，构建并启动包含前端的 EDI 服务。前后端及 webhook 共用 **8091**；网关继续使用18091/18093，无需为855启动新的进程。

打开 `http://127.0.0.1:8091/#/flows` → 选择伙伴 → 工作流类型选择 **855 订单确认** → 首次按“保存草稿 → 校验链路 → 发布工作流”绑定链路 → 点击 **Webhook** 节点配置端口。链路为 `Webhook → MAP → X12 → AS2`。只有该伙伴已添加的工作流实际使用Webhook节点时，伙伴配置才显示Webhook端口；后端也拒绝未绑定工作流时保存配置。MAP节点复用850编辑器，上传左右模板、配置JSON到855业务段的连线并保存；X12节点管理共用交换头、控制号、分隔符和997，AS2节点维护发送端口。

1. 核对伙伴 AS2 地址、双方身份、证书和签名/加密配置；X12 ISA版本为00401、GS版本为004010，测试/生产标识按双方约定。
2. 生成并复制 webhook 令牌，填入内部系统安全配置。令牌必须为32–128位字母、数字、下划线或短横线；数据库仅保存SHA-256摘要，保存后不回显。留空保存保留旧令牌，填写新值可轮换。
3. 启用855接收与发送，首次建议保持自动发送关闭；载入样例、校验并预览，核对业务段。预览不创建任务、不发送报文；为生成合法信封会消耗新的控制号。
4. 内部系统提交 webhook；进入侧边栏「订单确认」（`#/confirmations`），查看保存的任务。打开详情核对冻结报文，勾选确认后发送。
5. 需要自动发送时显式开启开关。它仅使新通知进入发送队列；已有READY记录仍需手动确认。停用暂停排队任务，不能撤回已发请求。
6. 对方要求回复997时，在工作流X12节点配置中启用“要求对方回复997”。855发送后PR功能组按原GS控制号、认证伙伴和测试/生产标识关联回执；在订单确认列表及详情直接查看997状态和各次发送回执。

## 如何核对 MDN 和997

打开侧边栏「订单确认」：投递状态显示“MDN已验证”时，系统已校验签名、Original-Message-ID、MIC和processed回执，表示AS2投递得到确认。未取得有效MDN时显示失败或送达待核对，不能直接认为对方未收到。详情保留每次发送尝试及通信记录入口。

需要997时，在该伙伴的X12配置中开启“要求对方回复 997 ACK”并设置等待超时；该设置在每次发送时保存。对方通过接收850所用的同一AS2入口 `/api/as2/receive` 回传997，无需单独的Webhook。系统验签解密后，以伙伴、测试/生产标识、AK1功能组和控制号匹配原855的PR/GS，结合AK2/AK5/AK9校验交易及结果，分别展示等待、超时、接受、拒绝、部分接受或带错误接受。列表、详情和各次发送历史均展示997状态。

MDN已验证不代表收到997；997接受也不代表买方业务流程已完成。发送时未要求997的记录明确显示“发送时未要求997”，已有记录不会因后来开启开关而伪装成已收到回执。

## 内部系统调用

请求：`POST /api/webhooks/partners/{partnerCode}/order855`，`Content-Type: application/json`，`Authorization: Bearer <该伙伴的webhook令牌>`。请求体使用提供的JSON结构，不需要发送XML。示例见 [confirmation.json](samples/order855/confirmation.json)。

本机地址为 `http://127.0.0.1:8091`；其他机器需要可达的部署地址，生产使用HTTPS。伙伴编码由URL指定，不能用请求体SupplierID替代路由伙伴。不同伙伴使用各自令牌；管理访问令牌不能替代webhook令牌。

调用示例（先设置内部系统持有的令牌，不将真实令牌写进源码）：

```bash
curl -i 'http://127.0.0.1:8091/api/webhooks/partners/你的伙伴编码/order855' \
  -H 'Content-Type: application/json' \
  -H "Authorization: Bearer ${ORDER855_WEBHOOK_TOKEN}" \
  --data-binary @docs/as2-interop/samples/order855/confirmation.json
```

成功返回HTTP **202**，内容为：

```json
{
  "code": "0000",
  "info": "855通知已持久化；不代表已发送或买方接受",
  "data": { "id": "任务ID", "orderId": "SO1060528461", "purchaseOrder": "5843944", "status": "READY" }
}
```

401：未启用或令牌错误；400：JSON/业务字段校验失败；409：相同伙伴OrderId已有不同内容；413：正文超过256KiB；415：Content-Type不正确。内部系统可在未收到响应时重试相同通知；不得通过修改OrderId绕过去重重新发同一业务确认。

同一伙伴与OrderId只有一个冻结确认版本。相同JSON字段值、不同字段顺序或格式空白返回原任务；内容不同返回409，不覆盖。测试/生产标识或双方ISA身份改变后，同OrderId也按冲突处理。暂未实现更正版本协议，860/865与其他确认类型需要后续独立映射。

## JSON到X12映射

- `DocumentType / ConfirmationStatus / DistributorOrderId / DistributorOrderDate / OrderId / OrderConfirmDate` → BAK01–BAK06，严格沿用提供样例的位置。
- `SupplierID` → REF*IA；`ShipVia` → TD505。
- 每个OrderItem：`LineNumber / Quantity / UnitOfMeasure / UnitPrice` → PO101–PO104，VP为AcesPartName、BP为DistributorSKU；随后DTM*017为EstShipDate。
- `TotalNumberOfItems` → CTT01，当前定义为商品行数；`TotalAmountOfOrder` → AMT*TT。
- ISA/GS双方身份、分隔符和测试/生产标识使用伙伴配置；ISA/GS/ST控制号使用数据库控制号分配器，日期时间使用生成时刻，SE/GE/IEA计数由X12写入器计算，不硬编码样例控制号。

配置方法见 [通用MAP模板配置](../workflow-builder.md#通用-map-模板配置)。保存规则版本为 `WORKFLOW_MAP_855_R{revision}`，实际Webhook接收与草稿预览使用同一个领域引擎；规则保存不改变已有任务的冻结X12。

原XML中的 `json:array` 和命名空间是CData/Arc连接器的中间表示，当前链路无需它们，也不依赖RSSBus XMLMap。

校验包括真实日期、确认日期不早于订单日期、预计发货日期不早于确认日期、1–1000行、唯一正整数行号、正数量、非负价格与金额、最多8位小数、汇总行数和明细金额相等、ASCII字段及分隔符注入防护。十进制使用BigDecimal校验，X12保留输入的小数文本。JSON字段可按来源模板调整；重复JSON键及尾随额外JSON均拒绝。输出仍校验当前00/AC业务协议。

**伙伴兼容性边界：** 当前复现提供样例，尤其BAK05/BAK06位置、AC配合PO1/DTM的用法；未宣称符合所有855行业实施指南。现有StAEDI检查用于X12控制信封，伙伴业务段规范仍需对方指南和真实联调验收。[X12官方AC示例](https://x12.org/examples/004010x358/example-02-purchase-order-acknowledgment-minor-changes)属于另一实施指南，不能直接替代本伙伴格式。

## 发送、回执与恢复

状态：READY待人工确认 → QUEUED持久化排队 → SENDING → SENT/ERROR/UNCONFIRMED。SENT表示取得有效成功MDN；业务结果AC、传输MDN和997分别查看，不将SENT称为买方业务接受。

2线程、16个等待位置的有界工作队列，复用850全局/伙伴并发槽位，数据库原子抢占和10分钟租约防止多个实例重复执行。报文在通知保存时冻结，发送使用当前伙伴AS2配置。网络调用不进入数据库事务。

发送失败或未取得有效MDN不自动重试；结果不明确、过期租约均为UNCONFIRMED。核对对方未收到后，填写说明并明确确认重试。每次尝试保留状态、通信记录ID、核对说明与时间，迟到旧执行结果不能覆盖已恢复的任务。已发送成功或发送中的任务禁止重复点击发送。

## 存储与分层

业务记录在当前EDI数据库，表为 `edi_order855_config`、`edi_order855_job`、`edi_order855_attempt`、`edi_order855_workflow`，MAP配置保存到 `edi_workflow_mapping`。保持现有数据库配置与850数据；没有迁移回H2。默认 `edi.order850.schema-init-enabled=true` 时初始化新表；关闭时先执行 [order855.sql](../dev-ops/mysql/sql/order855.sql)。原AS2事件、密钥和证书继续沿用现有存储。

领域：通用OrderMappingEngine/GenericXmlMappingEngine、MappingFormats、Order855MappedValidator、Order855Policy及仓储接口；应用：Order855Service；入口：Order855Controller/Order855WebhookController；持久化：Order855Repository → Order855Mapper。SQL仅在Mapper与SQL资源中，持久化分层架构测试继续生效。

## 公网代理

项目的 `nginx-as2-tunnel.conf` 新增仅POST的855 webhook路径，正文上限256KiB，并转发Authorization；其余管理路径仍返回404。已有代理需检查并reload配置后才能从公网调用：

```bash
nginx -t -c "$PWD/docs/as2-interop/nginx-as2-tunnel.conf"
nginx -c "$PWD/docs/as2-interop/nginx-as2-tunnel.conf" -s reload
```

已有cloudflared隧道可继续使用，内部系统的完整URL为 `https://当前隧道域名/api/webhooks/partners/伙伴编码/order855`。详情见 [公网联调教程](public-tunnel-guide.md)。

## 验证记录（2026-10-06）

后端全量回归通过；新增样例、多行、金额/日期、重复JSON键、去重/冲突、伙伴令牌、并发租约、重启恢复、核对重试和PR功能组997关联测试。另使用临时H2数据库与本机AS2接收器，完成生产标识P的Webhook → 855 → 签名/加密HTTP发送 → 有效签名MDN闭环，重复Webhook没有第二次发送。前端69项测试通过，构建、lint、typecheck通过；代理nginx语法检查通过。

开发服务已打包重启，855配置与分页列表正常加载。现有伙伴仍关闭855接收和自动发送，未提交真实确认通知或向现有伙伴发送855。伙伴身份与样例不同的情况下，信封按实际伙伴配置生成；正式使用前需按双方约定设置正确身份、地址、令牌并完成伙伴联调。

## 工作流与当前订单状态

工作流按伙伴分别绑定850接收与855确认模板，855版本号用于防止并发修改。暂停855会停止新Webhook接收和排队发送，历史记录保留，恢复后继续已有队列；正在发送的请求无法撤回。已有855端口配置升级时保留绑定，不改变原有接收及自动发送开关。

订单列表保留850同步状态，新增“当前订单状态”：待同步、同步中、同步失败、同步结果待核对、待订单确认、已收到确认待回传、回传排队/发送中/失败/送达待核对，以及确认已回传（MDN已验证）。状态按伙伴、采购订单号和测试/生产环境关联855，AC为内部系统提供的业务确认，MDN不代表买方业务接受；尚无发货数据时不推断“已发货”或“已完成”。列表按页批量查状态，并在可见时每10秒刷新。

工作流节点现在支持自行组装、草稿保存和发布校验；855记录统一位于订单模块。设计器操作与拓展边界见 [工作流组装文档](../workflow-builder.md)。

Webhook节点的独立URL、鉴权开关、令牌与IP限制配置见 [内部系统Webhook调用](webhook.md)。
