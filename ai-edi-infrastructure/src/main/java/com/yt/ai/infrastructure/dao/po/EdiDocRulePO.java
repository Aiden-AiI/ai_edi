package com.yt.ai.infrastructure.dao.po;

import lombok.Data;

import java.time.LocalDateTime;

/** edi_doc_rule */
@Data
public class EdiDocRulePO {

    private Long id;
    private String partnerCode;
    private String docType;
    private String ruleKey;
    private String ruleValue;
    private String remark;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
