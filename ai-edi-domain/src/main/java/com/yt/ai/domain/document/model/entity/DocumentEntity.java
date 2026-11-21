package com.yt.ai.domain.document.model.entity;

import com.yt.ai.types.enums.EdiEnum;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DocumentEntity {

    private Long id;
    private String partnerCode;
    private String poNumber;
    private EdiEnum.DocType docType;
    private EdiEnum.Direction direction;
    private Long interchangeId;
    private String platformRef;
    private EdiEnum.DocumentStatus status;
    private int lineCount;
    private BigDecimal totalQty;
    private BigDecimal totalAmount;
    private String contentJson;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
