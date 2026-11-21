package com.yt.ai.infrastructure.dao.po;

import lombok.Data;

import java.time.LocalDateTime;

/** edi_interchange */
@Data
public class EdiInterchangePO {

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
    private LocalDateTime updateTime;
}
