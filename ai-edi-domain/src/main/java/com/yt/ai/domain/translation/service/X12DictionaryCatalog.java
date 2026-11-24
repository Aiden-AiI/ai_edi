package com.yt.ai.domain.translation.service;

import java.util.Map;

/**
 * 确定性 X12 段/元素中文字典目录（零 AI 依赖）。
 * 覆盖信封控制段及 850 / 855 / 856 / 846 / 810 / 997 核心业务段，用于可读化渲染与指南提示。
 */
public final class X12DictionaryCatalog {

    private static final Map<String, String> SEGMENT_NAMES = Map.ofEntries(
            Map.entry("ISA", "交换控制头 (Interchange Header)"),
            Map.entry("GS", "功能组头 (Functional Group Header)"),
            Map.entry("ST", "事务集头 (Transaction Set Header)"),
            Map.entry("SE", "事务集尾 (Transaction Set Trailer)"),
            Map.entry("GE", "功能组尾 (Functional Group Trailer)"),
            Map.entry("IEA", "交换控制尾 (Interchange Trailer)"),
            Map.entry("BEG", "采购订单起始段 (850 Beginning)"),
            Map.entry("BAK", "采购订单确认起始段 (855 Beginning)"),
            Map.entry("BSN", "预先发货通知起始段 (856 Beginning)"),
            Map.entry("BIA", "库存通知起始段 (846 Beginning)"),
            Map.entry("BIG", "发票起始段 (810 Beginning)"),
            Map.entry("CUR", "货币信息段 (Currency)"),
            Map.entry("REF", "参考编号段 (Reference Identification)"),
            Map.entry("DTM", "日期/时间参考段 (Date/Time Reference)"),
            Map.entry("FOB", "交货条件与运费条款段 (FOB)"),
            Map.entry("TD5", "承运人与运输方式段 (Carrier Details)"),
            Map.entry("N1", "参与方名称与标识段 (Party Identification)"),
            Map.entry("N2", "附加名称信息段 (Additional Name)"),
            Map.entry("N3", "街道地址信息段 (Address Information)"),
            Map.entry("N4", "城市/州省/邮编段 (Geographic Location)"),
            Map.entry("PER", "联系人与联系方式段 (Contact)"),
            Map.entry("HL", "层次结构循环段 (Hierarchical Level)"),
            Map.entry("PRF", "关联采购订单段 (PO Reference)"),
            Map.entry("PO1", "采购订单行项目段 (Baseline Item Data)"),
            Map.entry("ACK", "订单行确认状态段 (Line Item Ack)"),
            Map.entry("LIN", "货品明细标识段 (Item Identification)"),
            Map.entry("SN1", "货品发货明细段 (Item Detail Shipment)"),
            Map.entry("QTY", "数量信息段 (Quantity)"),
            Map.entry("CTP", "价格信息段 (Pricing Information)"),
            Map.entry("PID", "货品描述段 (Product Description)"),
            Map.entry("PKG", "包装说明段 (Packaging)"),
            Map.entry("MEA", "度量尺寸重量段 (Measurements)"),
            Map.entry("MAN", "箱唛与追踪编号段 (Marks & Numbers)"),
            Map.entry("IT1", "发票明细行项目段 (Invoice Line)"),
            Map.entry("TDS", "发票总金额段 (Total Monetary Value)"),
            Map.entry("CTT", "事务总计段 (Transaction Totals)"),
            Map.entry("AMT", "金额汇总段 (Monetary Amount)"),
            Map.entry("AK1", "功能组确认头 (Group Ack Header)"),
            Map.entry("AK2", "事务集确认头 (Transaction Ack Header)"),
            Map.entry("AK3", "数据段错误定位 (Data Segment Note)"),
            Map.entry("AK4", "数据元素错误定位 (Data Element Note)"),
            Map.entry("AK5", "事务集确认尾 (Transaction Ack Trailer)"),
            Map.entry("AK9", "功能组确认尾 (Group Ack Trailer)"));

    private static final Map<String, String> ELEMENT_NAMES = Map.ofEntries(
            Map.entry("ISA01", "授权信息限定符"),
            Map.entry("ISA03", "安全信息限定符"),
            Map.entry("ISA05", "发送方 ID 限定符"),
            Map.entry("ISA06", "发送方交换 ID"),
            Map.entry("ISA07", "接收方 ID 限定符"),
            Map.entry("ISA08", "接收方交换 ID"),
            Map.entry("ISA09", "交换日期 (YYMMDD)"),
            Map.entry("ISA10", "交换时间 (HHMM)"),
            Map.entry("ISA11", "交换控制标准 ID"),
            Map.entry("ISA12", "X12 控制版本号"),
            Map.entry("ISA13", "交换控制号"),
            Map.entry("ISA14", "是否请求 997 回执"),
            Map.entry("ISA15", "测试/生产标志 (T/P)"),
            Map.entry("GS01", "功能标识代码"),
            Map.entry("GS02", "应用发送方代码"),
            Map.entry("GS03", "应用接收方代码"),
            Map.entry("GS04", "功能组日期"),
            Map.entry("GS05", "功能组时间"),
            Map.entry("GS06", "功能组控制号"),
            Map.entry("GS07", "负责机构代码"),
            Map.entry("GS08", "X12 实施版本"),
            Map.entry("ST01", "事务集类型编码"),
            Map.entry("ST02", "事务集控制号"),
            Map.entry("SE01", "事务集包含段总数"),
            Map.entry("SE02", "事务集控制号"),
            Map.entry("GE01", "功能组包含事务数"),
            Map.entry("GE02", "功能组控制号"),
            Map.entry("IEA01", "交换包含功能组数"),
            Map.entry("IEA02", "交换控制号"),
            Map.entry("BEG01", "交易目的代码"),
            Map.entry("BEG02", "订单类型代码"),
            Map.entry("BEG03", "采购订单号 (PO#)"),
            Map.entry("BEG05", "订单日期"),
            Map.entry("BAK01", "交易目的代码"),
            Map.entry("BAK02", "订单确认状态代码"),
            Map.entry("BAK03", "采购订单号 (PO#)"),
            Map.entry("BAK04", "订单日期"),
            Map.entry("BAK09", "确认日期"),
            Map.entry("BSN01", "交易目的代码"),
            Map.entry("BSN02", "发货通知单号 (ASN)"),
            Map.entry("BSN03", "发货通知创建日期"),
            Map.entry("BSN04", "发货通知创建时间"),
            Map.entry("BIA01", "交易目的代码"),
            Map.entry("BIA02", "库存报告类型代码"),
            Map.entry("BIA03", "库存参考编号"),
            Map.entry("BIA04", "库存报告日期"),
            Map.entry("BIA05", "库存报告时间"),
            Map.entry("BIG01", "发票日期"),
            Map.entry("BIG02", "发票编号"),
            Map.entry("BIG03", "采购订单日期"),
            Map.entry("BIG04", "采购订单号"),
            Map.entry("CUR01", "实体识别代码"),
            Map.entry("CUR02", "结算货币代码"),
            Map.entry("REF01", "参考编号限定符"),
            Map.entry("REF02", "参考编号值"),
            Map.entry("REF03", "参考说明"),
            Map.entry("DTM01", "日期/时间限定符"),
            Map.entry("DTM02", "日期值 (CCYYMMDD)"),
            Map.entry("DTM03", "时间值"),
            Map.entry("N101", "参与方实体标识代码"),
            Map.entry("N102", "参与方名称"),
            Map.entry("N103", "识别码限定符"),
            Map.entry("N104", "参与方地点/GLN 编码"),
            Map.entry("N301", "街道地址行 1"),
            Map.entry("N302", "街道地址行 2"),
            Map.entry("N401", "城市名称"),
            Map.entry("N402", "州/省代码"),
            Map.entry("N403", "邮政编码"),
            Map.entry("N404", "国家/地区代码"),
            Map.entry("HL01", "层次结构节点 ID"),
            Map.entry("HL02", "父节点层次 ID"),
            Map.entry("HL03", "层次级别代码"),
            Map.entry("PRF01", "关联采购订单号"),
            Map.entry("PRF04", "采购订单日期"),
            Map.entry("PO101", "订单行号"),
            Map.entry("PO102", "订购数量"),
            Map.entry("PO103", "计量单位"),
            Map.entry("PO104", "单价"),
            Map.entry("PO106", "商品 ID 限定符 1"),
            Map.entry("PO107", "商品编码 1"),
            Map.entry("PO108", "商品 ID 限定符 2"),
            Map.entry("PO109", "商品编码 2"),
            Map.entry("ACK01", "行确认状态代码"),
            Map.entry("ACK02", "确认数量"),
            Map.entry("ACK03", "计量单位"),
            Map.entry("ACK04", "日期限定符"),
            Map.entry("ACK05", "预计交付/发货日期"),
            Map.entry("LIN01", "货品行号"),
            Map.entry("LIN02", "商品 ID 限定符 1"),
            Map.entry("LIN03", "商品编码 1"),
            Map.entry("LIN04", "商品 ID 限定符 2"),
            Map.entry("LIN05", "商品编码 2"),
            Map.entry("SN101", "发货行号"),
            Map.entry("SN102", "实际发货数量"),
            Map.entry("SN103", "计量单位"),
            Map.entry("QTY01", "数量限定符"),
            Map.entry("QTY02", "数量值"),
            Map.entry("QTY03", "计量单位"),
            Map.entry("CTP02", "价格标识代码"),
            Map.entry("CTP03", "单价"),
            Map.entry("PID01", "货品描述类型"),
            Map.entry("PID05", "货品描述文本"),
            Map.entry("MAN01", "箱唛/追踪限定符"),
            Map.entry("MAN02", "SSCC-18 / 运单追踪号"),
            Map.entry("TD502", "承运人 ID 限定符"),
            Map.entry("TD503", "承运人 SCAC 代码"),
            Map.entry("TD504", "运输方式代码"),
            Map.entry("TD505", "承运人名称"),
            Map.entry("CTT01", "行项目总数"),
            Map.entry("CTT02", "总数量合计"),
            Map.entry("AK101", "原功能组标识"),
            Map.entry("AK102", "原功能组控制号"),
            Map.entry("AK201", "原事务集编码"),
            Map.entry("AK202", "原事务集控制号"),
            Map.entry("AK301", "出错段标识"),
            Map.entry("AK302", "出错段序号"),
            Map.entry("AK304", "段错误代码"),
            Map.entry("AK401", "出错元素位置"),
            Map.entry("AK403", "元素错误代码"),
            Map.entry("AK501", "事务集确认结果"),
            Map.entry("AK901", "功能组确认结果"),
            Map.entry("AK902", "包含事务数"),
            Map.entry("AK903", "已接收事务数"),
            Map.entry("AK904", "已接受事务数"));

    private static final Map<String, Map<String, String>> VALUE_MEANINGS = Map.ofEntries(
            Map.entry("ISA15", Map.of("T", "测试环境", "P", "生产环境")),
            Map.entry("BEG01", Map.of("00", "原始单据 (Original)", "05", "替换 (Replace)", "07", "副本 (Duplicate)")),
            Map.entry("BEG02", Map.of("SA", "独立订单 (Stand-alone)", "DS", "一件代发 (Dropship)", "NE", "新订单 (New Order)")),
            Map.entry("BAK02", Map.of("AD", "带明细确认", "AC", "已确认并通知变更", "RD", "拒收明细", "RJ", "整单拒收")),
            Map.entry("BSN01", Map.of("00", "原始发货通知", "05", "替换发货通知")),
            Map.entry("BIA01", Map.of("00", "原始库存报告")),
            Map.entry("N101", Map.of("BY", "买方 (Buyer)", "ST", "收货方 (Ship-To)", "BT", "账单方 (Bill-To)", "VN", "供应商 (Vendor)", "SE", "卖方 (Seller)", "SF", "发货仓 (Ship-From)")),
            Map.entry("HL03", Map.of("S", "整票发运 (Shipment)", "O", "订单层 (Order)", "P", "包装/箱层 (Pack)", "T", "托盘层 (Tare)", "I", "货品明细 (Item)")),
            Map.entry("PO103", Map.of("EA", "件 (Each)", "CA", "箱 (Case)", "CS", "箱 (Case)", "PC", "个 (Piece)", "BX", "盒 (Box)")),
            Map.entry("PO106", Map.of("UP", "UPC 条码", "VP", "供应商料号", "BP", "买方 SKU", "SK", "SKU 编码", "EN", "EAN 条码")),
            Map.entry("LIN02", Map.of("UP", "UPC 条码", "VP", "供应商料号", "BP", "买方 SKU", "SK", "SKU 编码", "EN", "EAN 条码")),
            Map.entry("QTY01", Map.of("33", "可售库存 (Quantity Available)", "17", "待收/在途数量 (On Order)", "02", "已分配数量 (Allocated)", "QH", "在手现货 (On Hand)")),
            Map.entry("DTM01", Map.of("002", "要求交付日期", "010", "要求发货日期", "011", "实际发货日期", "037", "最早可发日期", "038", "最迟可发日期", "063", "不晚于此日期", "064", "不早于此日期")),
            Map.entry("ACK01", Map.of("IA", "已接受 (Item Accepted)", "IQ", "数量变更接受", "IR", "已拒收 (Item Rejected)", "IB", "缺货待补 (Backordered)", "IC", "数量及日期变更")),
            Map.entry("AK501", Map.of("A", "已接受 (Accepted)", "E", "带错误接受 (Accepted w/ Errors)", "R", "已拒收 (Rejected)")),
            Map.entry("AK901", Map.of("A", "已接受 (Accepted)", "E", "带错误接受", "P", "部分接受", "R", "已拒收 (Rejected)")));

    private X12DictionaryCatalog() {}

    public static String segmentName(String tag) {
        if (tag == null) {
            return "";
        }
        return SEGMENT_NAMES.getOrDefault(tag.trim(), "业务/扩展段 (" + tag.trim() + ")");
    }

    public static String elementCode(String tag, int position) {
        return tag + String.format("%02d", position);
    }

    public static String elementName(String tag, int position) {
        if (tag == null || position < 1) {
            return "";
        }
        String code = elementCode(tag.trim(), position);
        return ELEMENT_NAMES.getOrDefault(code, code);
    }

    public static String valueMeaning(String tag, int position, String value) {
        if (tag == null || value == null || value.isBlank()) {
            return "";
        }
        String code = elementCode(tag.trim(), position);
        Map<String, String> table = VALUE_MEANINGS.get(code);
        if (table == null) {
            return "";
        }
        return table.getOrDefault(value.trim(), "");
    }
}
