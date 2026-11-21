package com.yt.ai.domain.monitor.service;

import com.yt.ai.domain.monitor.adapter.repository.IMessageRepository;
import com.yt.ai.domain.monitor.model.entity.MessageEntity;
import com.yt.ai.types.enums.EdiEnum;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ThreadLocalRandom;

@Service
public class MessageNoGenerator {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyMMdd");

    private final IMessageRepository messageRepository;

    public MessageNoGenerator(IMessageRepository messageRepository) {
        this.messageRepository = messageRepository;
    }

    /** 生成形如 M-260930-10482 的业务编号，冲突时重试。 */
    public String next() {
        String day = LocalDateTime.now().format(DAY);
        for (int i = 0; i < 8; i++) {
            int seq = ThreadLocalRandom.current().nextInt(10000, 99999);
            String no = "M-" + day + "-" + seq;
            if (messageRepository.findByMessageNo(no).isEmpty()) {
                return no;
            }
        }
        return "M-" + day + "-" + System.currentTimeMillis() % 100000;
    }

    public MessageEntity newMessage(String partnerCode, EdiEnum.Direction direction, boolean shadow) {
        return MessageEntity.builder()
                .messageNo(next())
                .partnerCode(partnerCode)
                .direction(direction)
                .status(EdiEnum.MessageStatus.RECEIVED)
                .mdnStatus(EdiEnum.MdnStatus.NONE)
                .shadow(shadow)
                .build();
    }
}
