package com.yt.ai.domain.monitor.model.entity;

import com.yt.ai.types.enums.EdiEnum;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/** AS2 报文元数据。原文在文件存储，这里只记路径和 SHA-256。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MessageEntity {

    private Long id;
    private String messageNo;
    private String partnerCode;
    private EdiEnum.Direction direction;
    private String as2MessageId;
    private String rawPath;
    private String payloadPath;
    private long payloadSize;
    private String payloadSha256;
    private EdiEnum.MessageStatus status;
    private EdiEnum.MdnStatus mdnStatus;
    private String mdnMic;
    private String errorCode;
    private String errorMessage;
    private boolean shadow;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
