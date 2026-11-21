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
public class ProcessLogDTO {

    private Long id;
    private Long messageId;
    private String step;
    private String result;
    private String detail;
    private LocalDateTime createTime;
}
