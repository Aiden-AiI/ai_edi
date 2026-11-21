package com.yt.ai.api.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MessageDTO {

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
    private String errorCode;
    private String errorMessage;
    private Boolean shadow;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
