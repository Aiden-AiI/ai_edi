# 后端 API 分析

事实来源：当前 Controller、AdminQueryService、InboundMessageService、Order850Runtime/Database/Workers、As2Runtime、DTO、EdiEnum、ResponseCode、AdminAccessFilter 与 SQL。旧静态前端已删除；Git 历史存在，只作参考，不恢复。

## 运营查询
- GET /api/admin/messages?partnerCode=&limit=200：MessageDTO[]，默认50、上限200，没有total/page或状态/交易集查询。最近200条内本地搜索、方向/状态过滤及分页，明确范围。
- GET /api/admin/messages/{messageNo}：{message,interchanges,logs}。message包含id/messageNo/partnerCode/direction/as2MessageId/rawPath/payloadPath/payloadSize/payloadSha256/status/mdnStatus/errorCode/errorMessage/shadow/createTime/updateTime。interchanges包含docType/poNumber/isaControl/gsControl/stControl/ackStatus/errorDetail。logs包含step/result/detail/createTime。列表没有交易集、订单号，详情才展示。
- GET /api/admin/order850/metrics：数字Map，jobs.{status}/inbox.{status}为当前数据库状态总量；oldestPendingAgeMs/dispatchActive/finishedAttemptsLastMinute；workerActive/workerQueue/workerQueueRemaining/globalLimit/partnerLimit；as2.receiveCount/as2.receiveRejected/as2.receiveAvgMs/as2.receiveMaxMs为进程累计；heapUsedBytes。最近一分钟完成尝试含失败，不是订单成功数或HTTP QPS。
- GET /api/admin/as2/partners/{code}/events：Event[]，id/partnerCode/direction/messageId/status/timestamp/detail/bytes；没有服务端分页或报文内容。当前加密AS2运行路径与edi_message是不同记录链路，前端独立Tab展示，不能拼接成一个全量列表。

对应页面：概览使用metrics和jobs，监控展示队列与指标，报文追踪提供伙伴AS2事件和数据库报文。

## 分页、状态、存储
850 jobs/sources page从1开始，size受后端校验，响应items/total/page/size/counts，SQL LIMIT/OFFSET和伙伴/状态/时间索引。messages和events为返回集合本地分页。

MessageStatus：RECEIVED/PARSING/PARSED/PENDING_CONFIRM/PUSHED/SENDING/SENT/ACKED/REJECTED/FAILED/HELD。MDN：NONE/PENDING/RECEIVED/SENT/FAILED/TIMEOUT。850任务：READY/PAUSED/DISPATCHING/SYNCED/ERROR/UNCONFIRMED。DocType枚举850/855/856/846/810/997；860/865的展示字典不表示业务能力已实现。

SQL包含edi_message/interchange/process_log，edi_850_job/source/run/inbox/attempt/dispatch_slot；表和Task枚举存在不等于公开API。rawPath/payloadPath是服务器路径，不是下载URL，没有原文读取API就不展示虚假Raw EDI Tab。

## 鉴权、错误
{code,info,data}，0000成功；业务失败可能HTTP200，需同时检查HTTP及code。0001未知、0002参数、100x伙伴证书、200x AS2、300x X12、400x映射、5001内部接口、600x任务存储。7001 AI错误枚举不代表AI API存在。AdminAccessFilter返回HTTP403，校验同源及本机直连/Bearer条件。token仅内存保存，无登录/角色管理Controller。请求不自动重试；写操作超时保留结果不确定提示。

## 缺少后端接口
全量报文分页/组合查询、报文/XML内容下载、历史时间序列/今日指标、MDN分位数、统一任务重试/异常管理、AI模型分析、登录角色权限、855/856/846/发票业务管理、任意映射编辑发布。正式导航仅展示已实现模块。


## 配置、通信与850完整接口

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


AS2 Event.direction实际为IN/OUT；MessageDTO.direction为INBOUND/OUTBOUND，分别配置筛选，已加入回归。

## 2026-10-04：订单链路与伙伴报文新增接口（已获用户授权）

- GET `/api/admin/order850/jobs/{id}/trace?partner={code}`：返回 `job/source/event/rawX12/run/attempts/requests`。伙伴与任务、来源及日志关联在后端校验；请求快照按 attempt ID 关联。原始 X12 是 AS2 验签解密后的接收原文，XML 为解析存档，订单 JSON 为映射存档。实际推送 endpoint/body 在调用前保存，不保存 token。历史快照缺失明确提示；HTTP 响应原文尚未存档。最近 100 次推送/人工核对记录。
- GET `/api/admin/as2/partners/{code}/events-page?direction=&docType=&query=&status=&page=1&size=20`：返回 `items[{event,metadata:{docTypes,orderNumbers}}]/total/page/size`，size 1–100。查询全部已保存伙伴事件，支持接收/发送、交易集、状态、订单号/Message-ID/错误摘要筛选；旧 events API 继续返回最近 100 条。
- 当前 AS2 全量分页基于文件事件扫描排序，历史入站内容第一次查询时识别并缓存元信息，尚非数据库索引分页。历史出站未保存内容时显示未识别。识别 860/865 不表示对应业务已实现。
- 界面入口：订单列表 → 查看详情 → 通信与报文链路；订单同步 → 通信事件与报文记录 → 伙伴 AS2 事件。Message-ID 由发送方生成，列表或订单链路直接查看/复制，无需手工寻找。
- 验证：后端 23 项、前端 20 项测试通过，包含 125 条事件分页、伙伴隔离、实际请求与原文关联、无凭证泄露；前端构建及 lint 通过。

## 内部接口响应存档（2026-10-04）

订单 trace 新增 responses，以 attempt ID 关联 ResponseSnapshot：partnerCode/httpStatus/body/truncated/error/timestamp。实际收到 HTTP 响应时，无论成功、业务失败或 HTTP 500，均在结束推送任务前保存响应；非 JSON 按文本保留，网络超时等未收到响应时 httpStatus/body 为 null 并保存异常类别。正文最多保留前 64KiB，超出标记 truncated。回显的本次请求 token 在响应正文和错误摘要中脱敏；不存请求鉴权头。响应存档位置为 AS2 数据目录/order850/responses/{attemptId}.json。旧记录没有存档无法补回。

界面：订单列表 → 查看详情 → 通信与报文链路 → 推送记录 → 内部接口响应，支持复制正文。订单摘要展示 errCode/errMessage 等关键错误。状态和重试规则不变：HTTP 500、无响应或响应格式不完整仍需人工核对，不能凭页面查看动作自动重发订单。

验证：后端29项测试、前端22项测试通过，覆盖HTTP500完整正文、非JSON/损坏JSON/64KiB截断、token脱敏，以及响应正文界面展示。前端构建与lint通过。未调用实际内部系统接口或重发业务订单。
