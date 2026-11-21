package com.yt.ai.infrastructure.dao.po;

import lombok.Data;

import java.time.LocalDateTime;

/** edi_process_log */
@Data
public class EdiProcessLogPO {

    private Long id;
    private Long messageId;
    private String step;
    private String result;
    private String detail;
    private LocalDateTime createTime;
}
