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
public class InterchangeDTO {

    private Long id;
    private Long messageId;
    private String partnerCode;
    private String direction;
    private String isaControl;
    private String gsControl;
    private String stControl;
    private String docType;
    private String poNumber;
    private String status;
    private String ackStatus;
    private Long ackInterchangeId;
    private String errorDetail;
    private LocalDateTime createTime;
}
