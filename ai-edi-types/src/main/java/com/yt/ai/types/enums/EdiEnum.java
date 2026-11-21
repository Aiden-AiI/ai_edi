package com.yt.ai.types.enums;

import com.yt.ai.types.exception.AppException;
import lombok.AllArgsConstructor;
import lombok.Getter;

/** EDI 各领域共用的枚举。 */
public final class EdiEnum {

    private EdiEnum() {
    }

    /** X12 事务集类型（ST01）。 */
    @Getter
    @AllArgsConstructor
    public enum DocType {
        PO_850("850", "PO", "采购订单"),
        PO_ACK_855("855", "PR", "订单确认"),
        ASN_856("856", "SH", "发货通知"),
        INVENTORY_846("846", "IB", "库存同步"),
        INVOICE_810("810", "IN", "发票"),
        FUNCTIONAL_ACK_997("997", "FA", "功能确认");

        /** ST01 事务集编号 */
        private final String code;
        /** GS01 功能组标识 */
        private final String functionalId;
        private final String info;

        public static DocType ofCode(String code) {
            for (DocType t : values()) {
                if (t.code.equals(code)) {
                    return t;
                }
            }
            throw notFound("单据类型", code);
        }
    }

    /** 报文方向，以我方为视角。 */
    @Getter
    @AllArgsConstructor
    public enum Direction {
        INBOUND("接收"),
        OUTBOUND("发送");

        private final String info;
    }

    /** 伙伴运行模式：SHADOW 只处理报文副本、不对外发送和写分销平台。 */
    @Getter
    @AllArgsConstructor
    public enum PartnerMode {
        SHADOW("影子运行"),
        LIVE("正式运行");

        private final String info;
    }

    @Getter
    @AllArgsConstructor
    public enum PartnerStatus {
        DISABLED(0, "停用"),
        ENABLED(1, "启用");

        private final int code;
        private final String info;
    }

    /** MDN 回执方式。 */
    @Getter
    @AllArgsConstructor
    public enum MdnMode {
        NONE("不要求"),
        SYNC("同步"),
        ASYNC("异步");

        private final String info;
    }

    /** 证书用途。 */
    @Getter
    @AllArgsConstructor
    public enum CertUsage {
        /** 伙伴公钥：加密发给伙伴的报文、验证伙伴签名 */
        PARTNER_PUBLIC("伙伴公钥"),
        /** 本方私钥：签名、解密 */
        SELF_PRIVATE("本方私钥");

        private final String info;
    }

    /** 证书状态：PARALLEL 为换证并行期的新证书，只用于验签。 */
    @Getter
    @AllArgsConstructor
    public enum CertStatus {
        ACTIVE("使用中"),
        PARALLEL("并行期"),
        RETIRED("已停用");

        private final String info;
    }

    /** AS2 报文处理状态。 */
    @Getter
    @AllArgsConstructor
    public enum MessageStatus {
        RECEIVED("已接收"),
        PARSING("解析中"),
        PARSED("已解析"),
        PENDING_CONFIRM("待人工确认"),
        PUSHED("已推送分销平台"),
        SENDING("发送中"),
        SENT("已发送"),
        ACKED("已确认"),
        REJECTED("被拒收"),
        FAILED("失败"),
        HELD("发送前检查未通过");

        private final String info;
    }

    @Getter
    @AllArgsConstructor
    public enum MdnStatus {
        NONE("不要求"),
        PENDING("等待 MDN"),
        RECEIVED("已签收"),
        SENT("已回执"),
        FAILED("MDN 失败"),
        TIMEOUT("MDN 超时");

        private final String info;
    }

    /** 997 AK5 / AK9：A 接受、E 接受但有错误、R 拒收。 */
    @Getter
    @AllArgsConstructor
    public enum AckStatus {
        A("接受"),
        E("接受有误"),
        R("拒收");

        private final String info;
    }

    @Getter
    @AllArgsConstructor
    public enum ControlNumberType {
        ISA("交换控制号"),
        GS("功能组控制号"),
        ST("事务集控制号");

        private final String info;
    }

    @Getter
    @AllArgsConstructor
    public enum TaskType {
        PARSE_INBOUND("解析入站报文"),
        SEND_997("发送 997"),
        PUSH_ORDER("推送订单到分销平台"),
        BUILD_OUTBOUND("生成出站 X12"),
        SEND_AS2("AS2 发送"),
        INVENTORY_SYNC("库存同步"),
        AI_DIAGNOSE("AI 诊断");

        private final String info;
    }

    @Getter
    @AllArgsConstructor
    public enum TaskStatus {
        PENDING("待执行"),
        RUNNING("执行中"),
        SUCCESS("成功"),
        FAILED("失败待重试"),
        DEAD("死亡");

        private final String info;
    }

    @Getter
    @AllArgsConstructor
    public enum MappingVersionStatus {
        DRAFT("草稿"),
        PUBLISHED("已发布"),
        RETIRED("已停用");

        private final String info;
    }

    @Getter
    @AllArgsConstructor
    public enum DocumentStatus {
        RECEIVED("已接收"),
        PENDING_CONFIRM("待人工确认"),
        PUSHED("已推送"),
        ACK_PENDING("等待确认"),
        ACKED("已确认"),
        ACK_REJECTED("确认被拒"),
        SHIPPED("已发货"),
        CLOSED("关闭");

        private final String info;
    }

    private static AppException notFound(String type, Object code) {
        return new AppException(ResponseCode.ENUM_NOT_FOUND.getCode(), type + "不存在: " + code);
    }
}
