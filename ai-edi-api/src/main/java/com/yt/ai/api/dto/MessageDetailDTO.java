package com.yt.ai.api.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MessageDetailDTO {

    private MessageDTO message;
    @Builder.Default
    private List<InterchangeDTO> interchanges = new ArrayList<>();
    @Builder.Default
    private List<ProcessLogDTO> logs = new ArrayList<>();
}
