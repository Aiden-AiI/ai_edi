package com.yt.ai.domain.ops.service;

import com.yt.ai.domain.ops.model.OpsModels.ErrorCodePlaybook;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * 确定性错误码知识库与标准化归因（覆盖 AS2 / X12 / 997 / MAP / HTTP / 846 共 30+ 场景）。
 *
 * <p>作为 AI 失败诊断的强制兜底：无模型或 AI 关闭时，异常中心仍直接展示精准成因、排查步骤与可重放指引。
 */
public final class ErrorCodePlaybookCatalog {

    private static final Map<String, ErrorCodePlaybook> CATALOG;

    static {
        var m = new LinkedHashMap<String, ErrorCodePlaybook>();
        // AS2 传输与密码学类
        reg(m, "AS2_MIC_MISMATCH", "AS2", "MDN 摘要（MIC）不匹配",
                List.of("传输链路篡改或报文行尾换行符被网关改写", "伙伴回执签名摘要算法与发送时协商不一致"),
                List.of("在报文记录抽屉核对发出的原文与伙伴 MDN 中的 Received-Content-MIC", "确认伙伴签名算法配置（SHA-256/SHA-384/SHA-512）是否变更"),
                false, "送达状态已收到否定摘要回执，须与伙伴核对后再决定是否新建重发，禁止盲目重放");
        reg(m, "AS2_CERT_EXPIRED", "AS2", "AS2 证书已过期或尚未生效",
                List.of("伙伴公钥证书过期", "本方 PKCS12 签名/解密私钥证书过期"),
                List.of("在「告警与证书」查看过期证书主体与指纹", "联系伙伴获取最新有效公钥并在「交易伙伴 -> AS2 与证书」上传（支持 PARALLEL 并行期）"),
                true, "更新并启用有效证书后可手工确认重放发送");
        reg(m, "AS2_DECRYPT_FAIL", "AS2", "AS2 入站报文解密失败",
                List.of("伙伴使用了错误的本方公钥或旧证书加密", "加密算法（AES128_CBC/AES256_CBC）配置不匹配"),
                List.of("核对本方公开身份公钥指纹是否已同步给伙伴", "核对伙伴加密算法设定并请伙伴重新发送"),
                false, "入站密文无法本地重放，须在更新证书后请交易伙伴重新投递");
        reg(m, "AS2_SIGN_VERIFY_FAIL", "AS2", "AS2 入站签名校验失败",
                List.of("伙伴启用了新签名私钥但未在本系统上传新公钥", "伙伴配置了错误的证书序列"),
                List.of("向伙伴索取当前签名用 X.509 公钥证书，上传为 PARALLEL 或 ACTIVE 状态", "核对 AS2 Trace 面板里的签名算法提示"),
                false, "请通知伙伴重传并在系统补充有效公钥");
        reg(m, "AS2_MDN_TIMEOUT", "AS2", "AS2 发送未收到同步 MDN 超时",
                List.of("伙伴 AS2 网关连接或读取超时", "中间防火墙或网络波动中断 HTTP 响应"),
                List.of("首先联系伙伴核对是否已收到对应 Message-ID，防止重复订单/库存", "在伙伴页面核对 readTimeoutMs 并测试网络连通性"),
                false, "MDN 超时属于投递状态不明（UNCONFIRMED），禁止直接重放以免造成伙伴侧重复单据");
        reg(m, "AS2_MDN_REJECTED", "AS2", "伙伴返回否定 MDN 回执",
                List.of("伙伴验签/解密失败或拒绝当前消息头", "伙伴 X12 标识与 AS2 ID 映射不符"),
                List.of("在 AS2 Trace 查看原始 MDN 响应体的 Disposition 与错误描述", "核对伙伴 AS2-To / AS2-From 及双方证书后修正配置"),
                false, "先修正配置或协议问题，再按需要由业务入口重新发送");
        reg(m, "AS2_SEND_CONFIG_ERROR", "AS2", "AS2 发送前置协议或证书检查失败",
                List.of("缺少有效的伙伴公钥或本方私钥身份未初始化", "伙伴状态未启用或目标 URL 无效"),
                List.of("检查本方 AS2 身份与私钥是否已配置", "检查伙伴状态是否为 ENABLED 且伙伴公钥状态为 ACTIVE"),
                true, "补齐证书或配置后可直接重放队列任务");
        reg(m, "AS2_RECEIVE_REJECTED", "AS2", "AS2 入站流控/并发排队拒收（HTTP 503）",
                List.of("同一 Message-ID 并发投递正在处理", "瞬时入站并发超过 receive-concurrency 上限"),
                List.of("交易伙伴按 HTTP 503 Retry-After 通常会自动重试", "可在 EDI 设置检查 receiveConcurrency 上限"),
                false, "伙伴侧将依据 503 Retry-After 自动重投，若确认未到达可请伙伴补发");
        reg(m, "AS2_IP_DENIED", "AS2", "AS2 入站来源 IP 未命中伙伴白名单",
                List.of("伙伴新增了出口 IP 未加白", "反向代理透传真实源 IP 配置缺失"),
                List.of("确认伙伴最新出口 IP CIDR 并在伙伴安全策略补充白名单", "核对代理转发配置（若未启用可信代理则仅校 socket 源 IP）"),
                false, "加白后通知伙伴重新推送该笔报文");
        reg(m, "AS2_ASYNC_MDN_TIMEOUT", "AS2", "AS2 异步 MDN 等待超时（WAITING_MDN -> MDN_TIMEOUT）",
                List.of("伙伴 AS2 网关未在约定时间内回调 POST /api/as2/mdn", "本方公网地址或防火墙阻断了伙伴异步回执请求", "伙伴回调来源 IP 未加入本方伙伴白名单"),
                List.of("检查本方 AS2 公网地址（/api/as2/mdn）外网可达性与伙伴 IP 白名单", "联系交易伙伴按 Message-ID 核实报文是否已在对方落库，切勿盲目重发"),
                false, "异步 MDN 超时属于投递结果不确定（UNCONFIRMED），严禁自动或一键重放，须先与伙伴核实");
        reg(m, "AS2_SSRF_BLOCKED", "AS2", "AS2 入站异步 MDN 回调地址未命中白名单（防 SSRF 拦截）",
                List.of("伙伴请求头 Receipt-Delivery-Option 指向未授权域名或内网地址", "伙伴切换了异步 MDN 接收域名但未在本方伙伴策略登记"),
                List.of("核对伙伴通信策略中的 allowedAsyncMdnUrls 异步回执 URL 白名单", "确认新地址属于交易伙伴合法网关后再补充白名单"),
                false, "安全策略已拒绝该入站请求，更新白名单后由伙伴重新推送");
        reg(m, "AS2_PAYLOAD_TOO_LARGE", "AS2", "AS2 入站报文或解压体积超出安全上限",
                List.of("入站密文超过伙伴 maxInboundBytes 阈值", "ZLIB 解压后体积超过 maxDecompressedBytes（疑似压缩炸弹或超大单据）"),
                List.of("确认是否为合法大体积库存/业务报文；若是则在伙伴策略调大入站字节上限", "若为异常膨胀包请联系伙伴排查生成逻辑"),
                false, "超大入站包已被流式熔断丢弃，调整阈值或拆分文件后请伙伴重传");

        // X12 与 997 类
        reg(m, "X12_ENVELOPE_INVALID", "X12", "X12 交换信封（ISA/GS/GE/IEA）校验失败",
                List.of("ISA/GS 发送方与接收方限定符或 ID 与伙伴档案不一致", "控制号或段计数（SE01/GE01/IEA01）不匹配"),
                List.of("核对伙伴档案的 ISA Qualifier/ID 与 GS ID", "下载 X12 原文检查 IEA/GE/SE 段数及尾部分隔符"),
                false, "报文信封本身不合规，请核对档案配置或联系伙伴重发合规 X12");
        reg(m, "X12_GUIDE_MISSING_SEG", "X12", "违反伙伴实施指南：必填段缺失",
                List.of("报文缺少伙伴指南要求的关键业务段（如 BEG/N1/PO1/CTT）", "内部系统导出数据漏传必填字段"),
                List.of("在伙伴「实施指南」核对报错段号及必填条件", "检查源单据是否缺少关键字段并补充后重试"),
                false, "需补全缺失数据或修改指南规则后再重跑生成");
        reg(m, "X12_GUIDE_CODE_INVALID", "X12", "违反伙伴实施指南：代码值超出允许码表",
                List.of("元素值（如货币/单位/限定符）不在伙伴指南码表范围内"),
                List.of("打开报错提示的元素位置与伙伴指南核对合法枚举值", "在视觉映射或业务系统调整对应字段值"),
                false, "需修正映射规则或源数据代码值后重新生成");
        reg(m, "X12_MIXED_GROUP", "X12", "单交换包含不支持的混合事务集",
                List.of("同一个 ISA 信封内同时夹带 997 与其他业务事务或多种未知事务"),
                List.of("联系交易伙伴按事务类型拆分交换包后再发送"),
                false, "需由发送方拆分交易类型后重发");
        reg(m, "ACK997_REJECTED_AK5_R", "X12", "对方 997 功能确认拒收（AK5=R）",
                List.of("对方 X12 解析器检出语法或指南规则错误并拒绝整笔单据"),
                List.of("在 997 回执详情查看 AK3/AK4 报错段号与元素索引", "对照伙伴实施指南修复报文结构或映射规则"),
                false, "原报文已被对方明确拒收，不可直接重发同一错误包，需修复映射后重新发起业务单据");
        reg(m, "ACK997_ACCEPTED_ERRORS_AK5_E", "X12", "对方 997 提示带错接收（AK5=E）",
                List.of("单据已被接收但存在非致命语法或指南告警"),
                List.of("检查 997 的 AK3/AK4 提示项并与伙伴确认是否需修订"),
                false, "对方已接收单据，核对确认无需重发即可标记 RESOLVED");
        reg(m, "ACK997_TIMEOUT", "X12", "等待伙伴 997 功能回执超时",
                List.of("伙伴尚未生成 997 或回执路由丢包", "997 控制号未与本方发送批次对齐"),
                List.of("在「报文记录」排查近期是否收到未关联的 997", "联系伙伴核对对应 GS06 控制号的处理结果"),
                false, "997 超时不代表业务单据未送达，禁止直接重发业务单据");
        reg(m, "ACK997_PROCESSING_ERROR", "X12", "入站/出站 997 自动回执处理异常",
                List.of("997 构造或入站回执比对过程中发生规则或存储错误", "997 发送前置检查未通过"),
                List.of("检查伙伴 X12 配置中的 autoReply997 及双方 ISA/GS ID", "查看 850/X12 任务状态与服务日志确认是否安全发送"),
                false, "核对回执状态与伙伴 X12 配置后人工确认补发或标记处理");

        // 850 / 855 / 856 映射与内部推送类
        reg(m, "MAP_REQUIRED_FIELD_MISSING", "MAP", "850 映射必填目标字段缺失",
                List.of("源 X12 缺少 mapping 规则引用的段/元素（如数量/单价/商品明细）", "XPath 或可视化映射路径未匹配到目标节点"),
                List.of("在「工作流 -> 映射配置」打开样本预览逐字段比对", "核对 yt_order_detail 的 quantity 与 unit_price 是否存在且有效"),
                false, "修正映射配置或源报文后可在「工作流」重新触发测试/处理");
        reg(m, "MAP_FORMAT_INVALID", "MAP", "映射输出格式或数值类型校验失败",
                List.of("数量、单价非合法数值或数量 <= 0", "供应商/分销商节点类型非合法 JSON 对象"),
                List.of("检查映射产物 JSON 结构及字段类型转换表达式"),
                false, "修正映射类型转换并验证样例输出后再重跑");
        reg(m, "MAP_OUTPUT_NOT_JSON", "MAP", "850 订单 HTTP 推送要求 MAP 输出格式为 JSON",
                List.of("映射配置 outputFormat 误设为 XML"),
                List.of("在伙伴「850 工作流 -> MAP」将输出格式切换为 JSON 并保存"),
                false, "调整输出格式后重新触发映射运行");
        reg(m, "HTTP_4XX_BAD_REQUEST", "HTTP", "内部接口拒绝请求（HTTP 4xx）",
                List.of("OMS/ERP 鉴权令牌过期或无权限（401/403）", "请求体 JSON 缺少目标系统必填业务参数（400/422）"),
                List.of("在 HTTP 节点配置中核对认证方式与密钥", "核对「端口日志」中的实际 HTTP 响应报错信息并修正映射字段"),
                true, "修复内部接口鉴权或参数并验证目标可接收后，可执行安全重放重推 850");
        reg(m, "HTTP_5XX_UPSTREAM", "HTTP", "内部接口服务异常（HTTP 5xx）",
                List.of("下游 OMS/ERP 正在重启、过载或内部报错"),
                List.of("确认下游 OMS 服务恢复健康（HTTP 2xx）", "核对对应订单号是否已在下游部分落库"),
                true, "确认内部服务恢复且未产生脏单后，可通过安全重放再次推送 850");
        reg(m, "HTTP_TIMEOUT_UNCONFIRMED", "HTTP", "调用内部接口超时，结果不确定（UNCONFIRMED）",
                List.of("下游 OMS 响应慢于 readTimeoutMs", "网络链路中断导致请求已发出但未收到响应"),
                List.of("必须先到内部 OMS 按订单号核对是否已经落单！", "必要时在 HTTP 节点适当增大 readTimeoutMs"),
                false, "结果不确定（UNCONFIRMED）严禁盲目重放，请在核对下游系统后再手工处置");
        reg(m, "ORDER_PROCESSING_ERROR", "ORDER", "850 入站任务解析或落库异常",
                List.of("租约过期、工作流存储读取失败或并发状态冲突"),
                List.of("在「订单同步」查看该批源报文执行轨迹与失败步骤"),
                false, "请根据具体阶段步骤排查后恢复");
        reg(m, "OUTBOUND_855_SEND_FAILED", "OUTBOUND", "855 订单确认未发出（发送前置或配置失败）",
                List.of("伙伴 855 工作流或 AS2 配置未启用", "冻结 855 信封与当前伙伴参数不匹配"),
                List.of("核对伙伴启用状态及 855 配置，确认后可重新入队发送"),
                true, "确认未对外发出（SEND_FAILED）时可直接通过安全重放重新入队发送 855");
        reg(m, "OUTBOUND_856_SEND_FAILED", "OUTBOUND", "856 发货通知未发出（发送前置或配置失败）",
                List.of("伙伴 856 工作流或 AS2 配置未启用", "冻结 856 信封与当前伙伴参数不匹配"),
                List.of("核对伙伴启用状态及 856 配置，确认后可重新入队发送"),
                true, "确认未对外发出（SEND_FAILED）时可直接通过安全重放重新入队发送 856");
        reg(m, "OUTBOUND_810_SEND_FAILED", "OUTBOUND", "810 发票未发出（发送前置或配置失败）",
                List.of("伙伴 810 工作流或 AS2 配置未启用", "冻结 810 信封与当前伙伴参数不匹配"),
                List.of("核对伙伴启用状态、AS2 证书及 810 配置，确认后可重新入队发送"),
                true, "确认尚未对外发出（SEND_FAILED / ERROR）时可通过安全重放重新入队发送 810");
        reg(m, "INVOICE810_VALIDATION_ERROR", "810", "810 发票金额或订单/发货三单匹配校验失败",
                List.of("行项目金额汇总 + 税额/附加费与 TDS 总金额不一致", "开票数量超出已发货数量或未关联有效 850 采购订单"),
                List.of("在「发票记录」核对行明细单价、数量、税费与关联 PO / ASN 实发记录", "由 ERP 修正账单金额或数量后重新推送"),
                false, "账单金额或三单核对未通过，需修正源发票数据后重推，不可直接重放错误账单");

        // 846 库存同步与质量闸门类
        reg(m, "GATE846_SKU_DROP", "GATE846", "846 质量闸门拦截：SKU 数量骤降",
                List.of("上游库存 CSV 导出截断或只含部分仓库数据", "若误发全量 846 将导致零售商批量下架商品！"),
                List.of("下载本次 CSV 与上一次成功发送批次比对总 SKU 数", "确认是上游漏数请重新上传完整文件；确认是业务合理下架则在「库存同步」填写原因手工放行"),
                false, "被质量闸门拦截的 846 必须走人工比对审批放行流程，禁止一键直接重放");
        reg(m, "GATE846_QTY_SPIKE", "GATE846", "846 质量闸门拦截：单 SKU 库存异常暴涨",
                List.of("数量列单位换算错误、小数点偏移或测试脏数据"),
                List.of("查看差异明细中触发阈值的 Top SKU 及数量倍率", "核对原始 CSV 数量准确性，确认无误后再人工放行"),
                false, "请核对异常 SKU 数量并在「库存同步」人工放行");
        reg(m, "GATE846_ZERO_RATIO_HIGH", "GATE846", "846 质量闸门拦截：零库存占比异常偏高",
                List.of("库存汇总脚本未关联到库位表导致大批 SKU 数量输出为 0"),
                List.of("检查本次零库存 SKU 占比并联系仓管/ERP 核实"),
                false, "须业务核实并由授权人手工审批放行");
        reg(m, "INVENTORY846_CONVERSION_ERROR", "846", "846 库存文件转换或校验失败",
                List.of("CSV 字段列数/表头不匹配、数量非法或 X12 交换头校验未通过"),
                List.of("核对 846 字段映射 Profile 与 CSV 样例", "检查 X12 ISA/GS 配置及商品行数一致性"),
                false, "转换未产出可投递 X12，请修正映射或 CSV 后重新上传");
        reg(m, "INVENTORY846_SEND_FAILED", "846", "846 库存文件未发出（SEND_FAILED）",
                List.of("发送前伙伴或 846 未启用、信封配置不匹配"),
                List.of("检查伙伴启用状态、846 配置与 AS2 证书有效性"),
                true, "确认尚未投递，核对配置后可执行安全重放重新确认入队发送");
        reg(m, "INVENTORY846_UNCONFIRMED", "846", "846 发送未取得有效 MDN（UNCONFIRMED）",
                List.of("AS2 投递期间超时或未收到成功 MDN 回执"),
                List.of("必须先联系伙伴核对是否已收到该批次 846，严禁自动重发"),
                false, "送达状态不明禁止自动或直接重放，避免触发对方库存覆盖误判");
        reg(m, "IMAP846_QUARANTINED", "846", "846 邮箱附件自动接入进入隔离区",
                List.of("邮件主题未命中任何伙伴正则规则（ZERO_MATCH）或同时命中多个伙伴（MULTI_MATCH）", "发件人不在白名单或附件格式/体积不符合要求"),
                List.of("打开「库存同步 -> 邮箱接入与隔离区」查看隔离邮件主题、发件人与附件", "确认归属交易伙伴后可执行「人工指派伙伴投递」或「丢弃」，并完善主题路由正则"),
                false, "请在隔离区面板明确指派目标伙伴处理，系统绝不自动猜测伙伴");

        // 跨单据全链路对账类（P0-4）
        reg(m, "RECONCILE_855_OVERDUE", "RECONCILE", "全链路对账预警：850 订单超期未回 855 确认",
                List.of("内部 OMS 尚未生成订单确认或 855 Webhook 未推送", "855 任务停留在 READY / ERROR 未发出"),
                List.of("在「订单同步」与「异常中心 -> 全链路对账」定位对应 PO 的 855 状态", "督促业务/OMS 确认订单或处理滞留的 855 任务"),
                false, "属于跨单据 SLA 超期预警，请通过对应 855 流程推进闭环");
        reg(m, "RECONCILE_856_OVERDUE", "RECONCILE", "全链路对账预警：订单超期未发 856 发货通知",
                List.of("仓库已超约定发货时限仍未回传 ASN 856", "856 Webhook 推送失败或待人工发送"),
                List.of("核实仓储物流实际发货状态并补推/发送 856 发货通知"),
                false, "请核实发货进度后由 WMS/ERP 触发或人工确认发送 856");
        reg(m, "RECONCILE_856_QTY_MISMATCH", "RECONCILE", "全链路对账阻断：856 累计发货数量与 850 订购数量不符",
                List.of("同一采购订单下多批 856 累计实发数量超出 850 订购数量（超发）"),
                List.of("打开关联 850 与各批次 856 明细核对 SKU 订购数与实发数", "与客户及仓库确认是否重复回传了 ASN"),
                false, "数量超差需人工核实仓储实发与 ASN 记录");
        reg(m, "RECONCILE_810_AMOUNT_MISMATCH", "RECONCILE", "全链路对账阻断：810 发票金额与 850/856 核算金额偏差超限",
                List.of("810 开票金额超出 850 订单金额或实发核算金额容差（amount_tolerance）"),
                List.of("在「发票记录」核对发票行单价、数量、税费与 850/856 原始数据"),
                false, "财务账单差异须由财务/ERP 核实修正");
        reg(m, "RECONCILE_997_ANOMALY", "RECONCILE", "全链路对账阻断：出站单据 997 超期未回或被拒收（E/R）",
                List.of("出站 855/856/846/810 超过伙伴 997 时限未收到功能确认，或收到 AK5=E/R"),
                List.of("在「报文记录」与 997 跟踪列表查看对应交换控制号与 AK3/AK4 错误详情"),
                false, "请先核对伙伴 997 状态或联系伙伴确认，切勿盲目重发原单据");

        // 通用兜底
        reg(m, "GENERIC_EDI_FAILURE", "GENERAL", "通用 EDI 处理异常",
                List.of("运行时配置缺失、下游服务异常或未归类的业务检验错误"),
                List.of("查看异常摘要、源阶段追踪日志与伙伴配置状态", "必要时联系实施或运维人员核对原始请求与回执报文"),
                false, "请先根据阶段证据人工确认状态后再操作");
        CATALOG = Collections.unmodifiableMap(m);
    }

    private ErrorCodePlaybookCatalog() {}

    private static void reg(
            Map<String, ErrorCodePlaybook> m,
            String code,
            String category,
            String title,
            List<String> causes,
            List<String> steps,
            boolean replayable,
            String replayHint) {
        m.put(code, new ErrorCodePlaybook(code, category, title, causes, steps, replayable, replayHint));
    }

    public static Map<String, ErrorCodePlaybook> all() {
        return CATALOG;
    }

    public static ErrorCodePlaybook get(String errorCode) {
        if (errorCode == null || errorCode.isBlank()) {
            return CATALOG.get("GENERIC_EDI_FAILURE");
        }
        return CATALOG.getOrDefault(errorCode.trim(), CATALOG.get("GENERIC_EDI_FAILURE"));
    }

    /** 确定性错误归因：根据阶段、状态或原始异常信息映射到标准错误码。 */
    public static String classify(String sourceStage, String statusOrCode, String detail) {
        String code = Objects.toString(statusOrCode, "").trim().toUpperCase(Locale.ROOT);
        if (CATALOG.containsKey(code)) {
            return code;
        }
        String stage = Objects.toString(sourceStage, "").trim().toUpperCase(Locale.ROOT);
        String msg = Objects.toString(detail, "").toLowerCase(Locale.ROOT);

        if ("GATE_846".equals(stage)) {
            if (msg.contains("zero") || msg.contains("零库存")) return "GATE846_ZERO_RATIO_HIGH";
            if (msg.contains("spike") || msg.contains("暴涨")) return "GATE846_QTY_SPIKE";
            return "GATE846_SKU_DROP";
        }
        if ("AS2_TX".equals(stage) || "AS2_RX".equals(stage)) {
            if (msg.contains("mic") || msg.contains("摘要")) return "AS2_MIC_MISMATCH";
            if (msg.contains("expired") || msg.contains("过期")) return "AS2_CERT_EXPIRED";
            if (msg.contains("decrypt") || msg.contains("解密")) return "AS2_DECRYPT_FAIL";
            if (msg.contains("白名单") || msg.matches(".*\\bip\\b.*") || msg.contains("cidr")) return "AS2_IP_DENIED";
            if ("RECEIVE_REJECTED".equals(code) || ("AS2_RX".equals(stage) && msg.contains("503"))) {
                return "AS2_RECEIVE_REJECTED";
            }
            if ("MDN_NEGATIVE".equals(code) || msg.contains("否定mdn") || msg.contains("signature") || msg.contains("验签")) {
                return "AS2_SIGN_VERIFY_FAIL";
            }
            if ("SEND_FAILED".equals(code)) return "AS2_SEND_CONFIG_ERROR";
            if ("UNCONFIRMED".equals(code) || msg.contains("mdn") || msg.contains("超时") || msg.contains("timeout")) {
                return "AS2_MDN_TIMEOUT";
            }
            if (msg.contains("rejected") || msg.contains("否定")) return "AS2_MDN_REJECTED";
            return "AS2_SEND_CONFIG_ERROR";
        }
        if ("RECEIVE_REJECTED".equals(code)) return "AS2_RECEIVE_REJECTED";
        if ("MDN_NEGATIVE".equals(code)) return "AS2_SIGN_VERIFY_FAIL";
        if (msg.contains("证书已过期") || msg.contains("certificateexpired")) return "AS2_CERT_EXPIRED";
        if (msg.contains("白名单")) return "AS2_IP_DENIED";
        if ("IMAP_846".equals(stage)) {
            return "IMAP846_QUARANTINED";
        }
        if ("RECONCILE".equals(stage)) {
            if (code.contains("855")) return "RECONCILE_855_OVERDUE";
            if (code.contains("856_OVERDUE")) return "RECONCILE_856_OVERDUE";
            if (code.contains("856")) return "RECONCILE_856_QTY_MISMATCH";
            if (code.contains("810")) return "RECONCILE_810_AMOUNT_MISMATCH";
            if (code.contains("997")) return "RECONCILE_997_ANOMALY";
        }
        if ("X12_PARSE".equals(stage) || "GUIDE_VALIDATE".equals(stage) || msg.contains("997")) {
            if (msg.contains("ak5=r") || msg.contains("rejected") || msg.contains("拒收")) return "ACK997_REJECTED_AK5_R";
            if (msg.contains("ak5=e") || msg.contains("accepted_with_errors")) return "ACK997_ACCEPTED_ERRORS_AK5_E";
            if (msg.contains("ak1") || msg.contains("997")) return "ACK997_PROCESSING_ERROR";
            if (msg.contains("混合事务")) return "X12_MIXED_GROUP";
            if (msg.contains("必填段") || msg.contains("missing segment")) return "X12_GUIDE_MISSING_SEG";
            if (msg.contains("码表") || msg.contains("code value")) return "X12_GUIDE_CODE_INVALID";
            return "X12_ENVELOPE_INVALID";
        }
        if ("MAP".equals(stage)) {
            if (msg.contains("json") && msg.contains("xml")) return "MAP_OUTPUT_NOT_JSON";
            if (msg.contains("缺少") || msg.contains("missing")) return "MAP_REQUIRED_FIELD_MISSING";
            return "MAP_FORMAT_INVALID";
        }
        if ("REST_PUSH".equals(stage)) {
            if ("UNCONFIRMED".equals(code) || msg.contains("超时") || msg.contains("timeout") || msg.contains("未收到http响应")) {
                return "HTTP_TIMEOUT_UNCONFIRMED";
            }
            if (msg.matches(".*http\\s*4\\d\\d.*") || msg.contains("400") || msg.contains("401") || msg.contains("403") || msg.contains("404") || msg.contains("422")) {
                return "HTTP_4XX_BAD_REQUEST";
            }
            if (msg.matches(".*http\\s*5\\d\\d.*") || msg.contains("500") || msg.contains("502") || msg.contains("503") || msg.contains("504")) {
                return "HTTP_5XX_UPSTREAM";
            }
            return "HTTP_5XX_UPSTREAM";
        }
        if ("INVENTORY_846".equals(stage) || "INVENTORY846".equals(stage) || "846".equals(stage)) {
            if ("SEND_FAILED".equals(code)) return "INVENTORY846_SEND_FAILED";
            if ("UNCONFIRMED".equals(code)) return "INVENTORY846_UNCONFIRMED";
            return "INVENTORY846_CONVERSION_ERROR";
        }
        if ("ORDER_855".equals(stage)) {
            return "SEND_FAILED".equals(code) ? "OUTBOUND_855_SEND_FAILED" : "AS2_MDN_TIMEOUT";
        }
        if ("ORDER_856".equals(stage)) {
            return "SEND_FAILED".equals(code) || "ERROR".equals(code) ? "OUTBOUND_856_SEND_FAILED" : "AS2_MDN_TIMEOUT";
        }
        if ("INVOICE_810".equals(stage) || "810".equals(stage)) {
            if ("SEND_FAILED".equals(code) || "ERROR".equals(code)) return "OUTBOUND_810_SEND_FAILED";
            if ("UNCONFIRMED".equals(code) || "MDN_TIMEOUT".equals(code)) return "AS2_ASYNC_MDN_TIMEOUT";
            return "INVOICE810_VALIDATION_ERROR";
        }
        if ("INBOX".equals(stage) || "PROCESSING_ERROR".equals(code)) {
            return "ORDER_PROCESSING_ERROR";
        }
        return "GENERIC_EDI_FAILURE";
    }
}
