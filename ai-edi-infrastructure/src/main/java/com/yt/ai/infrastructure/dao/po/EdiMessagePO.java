package com.yt.ai.infrastructure.dao.po;

import lombok.Data;

import java.time.LocalDateTime;

/** edi_message */
@Data
public class EdiMessagePO {

    private Long id;
    private String messageNo;
    private String partnerCode;
    private String direction;
    private String as2MessageId;
    private String rawPath;
    private String payloadPath;
    private Long payloadSize;
    private String payloadSha256;
    private String status;
    private String mdnStatus;
    private String mdnMic;
    private String errorCode;
    private String errorMessage;
    private Integer shadow;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
