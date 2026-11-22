package com.yt.ai.ops;

/** 跨伙伴或跨权限范围访问运维异常单时抛出的 403 异常。 */
public class OpsForbiddenException extends RuntimeException {

    public OpsForbiddenException(String message) {
        super(message);
    }
}
