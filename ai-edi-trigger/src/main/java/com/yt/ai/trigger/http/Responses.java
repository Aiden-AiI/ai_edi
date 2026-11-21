package com.yt.ai.trigger.http;

import com.yt.ai.api.response.Response;
import com.yt.ai.types.enums.ResponseCode;

final class Responses {

    private Responses() {
    }

    static <T> Response<T> ok(T data) {
        return Response.<T>builder()
                .code(ResponseCode.SUCCESS.getCode())
                .info(ResponseCode.SUCCESS.getInfo())
                .data(data)
                .build();
    }
}
