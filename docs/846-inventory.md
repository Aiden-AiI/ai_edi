# 846库存同步与大文件Webhook

## 已实现链路

在「工作流」选择伙伴和「846库存同步」，保存并发布以下链路：

`WEBHOOK → CSV → MAP → X12(ENCODE) → AS2`

一份CSV生成一个完整846事务集，不拆分商品，也不需要发送邮件。CSV节点以UTF-8/RFC4180逐行生成`Items/data` XML；MAP节点生成`X12Business`段模型XML；X12节点复用伙伴的ISA/GS、控制号及997设置；AS2节点复用伙伴的证书和传输设置。

CSV和MAP映射与846工作流一起保存，不写入交易伙伴的公共通信配置。邮件抓取节点不是这条链路的依赖，目前未新增邮件收件执行器。

## 第一次配置

这份846样例的ISA接收方是`12 / 4247021455`，与先前855/856样例中的`ZZ / DICTURN5`不同。先确认它属于哪个合作伙伴，再配置对应伙伴；不能直接覆盖现有订单伙伴的ISA身份。

1. 交易伙伴中配置并核对AS2目标URL、身份、双方证书、签名/加密设置；在X12端口核对ISA/GS身份、分隔符、测试/生产标志及「要求997」。
2. 工作流中选846，保存草稿、校验、发布。发布会建立846绑定；Webhook接收和自动发送默认关闭。
3. MAP端口填写来源列名、品牌固定值和仓库标志映射。CSV节点目前使用UTF-8（支持BOM）、逗号分隔、第一行为表头；支持CSV引号转义。
4. Webhook端口生成并保存令牌，按需填写IP/CIDR白名单、内部系统可访问的服务地址。启用接收。自动发送关闭时，文件仍接收和转换，需在「库存同步」确认发送。
5. 将端口页面生成的实际URL、令牌和调用示例交给内部系统。更换节点ID后必须重新配置新入口。

## 内部系统调用

使用原始二进制文件请求体，不用JSON/Base64或multipart。该端点独立执行文件大小检查，不受现有小文件multipart的8MB配置限制。

```bash
export EDI_WEBHOOK_TOKEN='填写保存后的Webhook令牌'
export EDI_WEBHOOK_URL='http://EDI服务器:8091/api/webhooks/partners/伙伴代码/workflows/846/nodes/WEBHOOK'
file='All-EDI846_20261006_180632.csv'
checksum=$(shasum -a 256 "$file" | awk '{print $1}')
curl --fail-with-body --connect-timeout 10 --max-time 1200 \
  --request POST "$EDI_WEBHOOK_URL" \
  --header "Authorization: Bearer $EDI_WEBHOOK_TOKEN" \
  --header 'Content-Type: text/csv' \
  --header "X-File-Name: $file" \
  --header 'Idempotency-Key: inventory-20261006-180632' \
  --header "X-Content-SHA256: $checksum" \
  --data-binary "@$file"
```

`X-File-Name`必须是无路径的ASCII文件名，以`.csv`结尾，最多80字符。`Idempotency-Key`必填，为8至128字符的字母、数字、下划线或短横线；每个新库存批次使用新值，网络重试使用原值。`X-Content-SHA256`可选但建议填写，服务端始终计算并保存SHA-256。

返回202时，文件已完整落盘、长度/摘要检查通过，任务已持久化；此时尚未确认CSV业务校验、AS2投递或997。相同伙伴、同幂等键、同文件名和内容返回原任务；不同内容或文件名返回409，绝不覆盖已有任务。上传断开、超过上限或摘要错误不创建任务，临时文件删除。

在返回任务ID后查询：

```bash
curl --fail-with-body \
  --header "Authorization: Bearer $EDI_WEBHOOK_TOKEN" \
  "$EDI_WEBHOOK_URL/jobs/返回的任务ID"
```

状态：`RECEIVED`已保存、`PROCESSING`转换中、`READY`待确认发送、`QUEUED`发送排队、`SENDING`发送中、`SENT`MDN验证通过、`ERROR`转换失败、`SEND_FAILED`发送前检查失败、`UNCONFIRMED`投递结果不明。997由`functionalAck`独立展示；`SENT`不代表收到997。

转换失败可修正文件/映射后以**新的批次幂等键**重新提交。`UNCONFIRMED`不会自动重发，也不提供直接重发按钮，应先核对对方收件与回执。

## 样例映射

- `aces_part_name` → `LIN05`（VP），`description` → `PID05`。
- `stock_qty` → `QTY*33`数量；`price` → `LIN13`（VC），`Retail Price` → `CTP*RS`价格，遵循所提供伙伴样例的约定。
- Atlanta/California/Illinois/New Jersey是0/1**可用标志**：1生成`REF*WS*仓库代码`，0省略；不当作各仓库库存数量。
- 保留样例约定：`LIN01=1`，UP/BP内容各一个空格，品牌默认A-Premium，BC为空，CC=0；每个商品使用`LS*REF`和`LE*REF`包围仓库REF。
- `BIA*08*00*文件名去掉.csv*接收日期`；日期为接收批次冻结值。`CTT`两项均为商品数；`SE`实时统计实际段数，ISA/GS/ST控制号在接收时分配并冻结。
- X12输出拒绝字段中的实际分隔符和非ASCII控制/文字字符，避免构造出损坏的报文；非法CSV表头、行宽、数值和仓库标志会使任务失败。

## 100MB以上文件

默认原始CSV上传上限**256MiB**，环境变量`EDI_INVENTORY846_MAX_UPLOAD_BYTES`按字节调整，最多512MiB。超过上限返回413。每实例最多2个同时上传、1个后台处理；上传并发满返回429，客户端稍后以同一幂等键重试。

整个接收、CSV→XML、MAP→业务XML、X12输出及AS2签名/加密发送使用文件/流，不把整份库存放入Java字节数组或数据库LONGTEXT。单行上限1MiB字符、最多128列，每阶段输出上限小于2GiB；源文件允许上传不代表任意膨胀比的转换一定成功。大文件端口的内容搜索目前覆盖64KiB预览；可按文件名、批次和执行ID查询全链路记录，尚未建立全部SKU/全文索引。完整数据放在`EDI_AS2_DATA_DIR/inventory846`，数据库保存任务、冻结映射、信封、文件元数据和64KiB预览。原文弹窗使用短期、一次性下载链接流式下载完整文件，摘要和大小属于完整文件。

需给持久化目录和Java临时目录预留空间：上传前检查持久化目录可用空间至少为源文件声明大小的20倍（未声明长度则按上传上限计算）；XML、段模型XML、X12以及AS2加密临时文件均有膨胀。长期运行应监控磁盘并制定已完成文件归档/保留策略，目前不会自动删除业务原文。多实例部署必须共享持久化文件目录；当前配置写入租约仍限制单实例管理/执行，不能据此直接开启多实例消费者。

如果通过Nginx，至少为该文件入口配置并按实际网络调优：

```nginx
location /api/webhooks/ {
    client_max_body_size 256m;
    client_body_timeout 600s;
    proxy_request_buffering off;
    proxy_read_timeout 1200s;
    proxy_send_timeout 1200s;
    proxy_pass http://127.0.0.1:8091;
}
```

客户端、反向代理、网关、合作伙伴AS2接收器都要允许最终报文大小和足够超时。CSV可能100MB而X12更大；本系统支持大文件发送，不代表合作伙伴接收上限已确认。现有本系统AS2入站8MiB限制保留，用于850/997等小入站报文，本次增加的是文件型846**出站**能力。

## 验证与运行

使用README的一键启动脚本，入口端口仍为8091，无新端口。数据库自动初始化开关`EDI_ORDER850_SCHEMA_INIT_ENABLED=true`时会创建846表；禁用自动建表的环境须先由数据库管理者执行`ai-edi-infrastructure/src/main/resources/db/inventory846.sql`。

已验证所提供CSV全部153,134条商品，生成X12共1,109,642个交换层段（含ISA/GS/GE/IEA），ST..SE数量1,109,638；所有业务段与提供X12逐段一致（交换日期和分配的控制号会变化）。

192MiB Java堆下，合成CSV 106,953,986字节、115,000条长描述商品完整转换，输出X12 117,189,173字节，单次本机测试约6.58秒。它是合成大文件的内存验证，不能用于推断生产吞吐或每秒订单容量。另有完整样例比对、文件请求幂等/摘要/长度校验及本地AS2文件签名、加密、MDN校验测试；未向真实伙伴测试发送。
