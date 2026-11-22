package com.yt.ai.types.enums;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

@AllArgsConstructor
@NoArgsConstructor
@Getter
public enum ResponseCode {

    SUCCESS("0000", "成功"),
    UN_ERROR("0001", "未知失败"),
    ILLEGAL_PARAMETER("0002", "非法参数"),
    METHOD_NOT_FOUND("0003", "未找到消息处理方法"),
    ENUM_NOT_FOUND("0004", "未找到枚举"),
    DB_UPDATE_FAIL("0005", "数据库更新失败"),
    DUPLICATE_KEY("0006", "数据重复"),

    PARTNER_NOT_FOUND("1001", "交易伙伴不存在"),
    PARTNER_DISABLED("1002", "交易伙伴未启用"),
    CERTIFICATE_ERROR("1003", "证书或密钥异常"),

    AS2_RECEIVE_ERROR("2001", "AS2 接收失败"),
    AS2_SEND_ERROR("2002", "AS2 发送失败"),
    AS2_MDN_ERROR("2003", "AS2 MDN 异常"),

    X12_PARSE_ERROR("3001", "X12 解析失败"),
    X12_VALIDATION_ERROR("3002", "X12 校验不通过"),
    X12_GENERATE_ERROR("3003", "X12 生成失败"),
    X12_DUPLICATE_INTERCHANGE("3004", "重复的 ISA 控制号"),

    MAPPING_NOT_FOUND("4001", "映射不存在或未发布"),
    MAPPING_ERROR("4002", "映射执行失败"),
    MAPPING_TEST_FAILED("4003", "映射回归用例未通过"),

    PLATFORM_ERROR("5001", "分销平台接口调用失败"),

    STORAGE_ERROR("6001", "文件存储失败"),
    TASK_ERROR("6002", "任务执行失败"),

    AI_ERROR("7001", "AI 服务调用失败"),

    ADMIN_AUTH_FAILED("8001", "账号或密码错误"),
    ADMIN_AUTH_REQUIRED("8002", "未登录或会话已过期"),
    ADMIN_AUTH_UNAVAILABLE("8003", "统一身份认证服务暂不可用"),
    ADMIN_AUTH_NOT_CONFIGURED("8004", "未启用统一身份登录"),
    ADMIN_FORBIDDEN("8005", "无权执行此操作"),
    ;

    private String code;
    private String info;

}
