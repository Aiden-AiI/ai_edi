package com.yt.ai.infrastructure.dao.po;

import lombok.Data;

import java.time.LocalDateTime;

/** edi_control_number */
@Data
public class EdiControlNumberPO {

    private String partnerCode;
    private String direction;
    private String numberType;
    private Long nextValue;
    private LocalDateTime updateTime;
}
