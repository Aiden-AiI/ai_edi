package com.yt.ai.types.security;

import com.yt.ai.types.enums.PermissionCode;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 声明管理接口所需权限点、伙伴作用域参数名与审计动作标识。 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
public @interface RequirePermission {
    PermissionCode value();

    /** 从路径变量或请求参数读取伙伴编码；留空时自动匹配 partner / code / partnerCode。 */
    String partnerParam() default "";

    /** 审计动作名称；留空时由拦截器根据 HTTP 方法与路径生成。 */
    String auditAction() default "";

    /** 审计资源类型；留空时自动推断。 */
    String resourceType() default "";
}
