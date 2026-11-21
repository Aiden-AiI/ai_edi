package com.yt.ai.infrastructure.dao.po;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** edi_document */
@Data
public class EdiDocumentPO {

    private Long id;
    private String partnerCode;
    private String poNumber;
    private String docType;
    private String direction;
    private Long interchangeId;
    private String platformRef;
    private String status;
    private Integer lineCount;
    private BigDecimal totalQty;
    private BigDecimal totalAmount;
    private String contentJson;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
