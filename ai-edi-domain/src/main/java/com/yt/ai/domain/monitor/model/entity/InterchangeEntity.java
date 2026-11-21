package com.yt.ai.domain.monitor.model.entity;

import com.yt.ai.types.enums.EdiEnum;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/** 一个 X12 事务集（ISA/GS/ST 展开）。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class InterchangeEntity {

    private Long id;
    private Long messageId;
    private String partnerCode;
    private EdiEnum.Direction direction;
    private String isaControl;
    private String gsControl;
    private String stControl;
    private EdiEnum.DocType docType;
    private String poNumber;
    private EdiEnum.MessageStatus status;
    private EdiEnum.AckStatus ackStatus;
    private Long ackInterchangeId;
    private String errorDetail;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
