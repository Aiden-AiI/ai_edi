package com.yt.ai.infrastructure.adapter.repository;

import com.yt.ai.domain.monitor.model.entity.InterchangeEntity;
import com.yt.ai.domain.monitor.model.entity.MessageEntity;
import com.yt.ai.domain.monitor.model.entity.ProcessLogEntity;
import com.yt.ai.infrastructure.InfraTestApplication;
import com.yt.ai.types.enums.EdiEnum;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(classes = InfraTestApplication.class)
@Import(MessageRepository.class)
class MessageRepositoryTest {

    @Autowired
    private MessageRepository messageRepository;

    @Test
    void saveMessageInterchangeAndLogThenFindByMessageNo() {
        MessageEntity message = MessageEntity.builder()
                .messageNo("M-260930-10482")
                .partnerCode("MSG_NWD")
                .direction(EdiEnum.Direction.INBOUND)
                .as2MessageId("<msg-10482@partner>")
                .rawPath("as2/raw/20260930/msg.as2")
                .payloadPath("x12/in/20260930/msg.edi")
                .payloadSize(128L)
                .payloadSha256("dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd")
                .status(EdiEnum.MessageStatus.RECEIVED)
                .mdnStatus(EdiEnum.MdnStatus.PENDING)
                .shadow(false)
                .build();
        Long messageId = messageRepository.save(message);
        assertTrue(messageId > 0);

        InterchangeEntity interchange = InterchangeEntity.builder()
                .messageId(messageId)
                .partnerCode("MSG_NWD")
                .direction(EdiEnum.Direction.INBOUND)
                .isaControl("000000001")
                .gsControl("1")
                .stControl("0001")
                .docType(EdiEnum.DocType.PO_850)
                .poNumber("PO-1001")
                .status(EdiEnum.MessageStatus.PARSED)
                .build();
        Long interchangeId = messageRepository.saveInterchange(interchange);
        assertTrue(interchangeId > 0);

        messageRepository.appendLog(messageId, "AS2_RECEIVED", "OK", "accepted");

        MessageEntity found = messageRepository.findByMessageNo("M-260930-10482").orElseThrow();
        assertEquals(messageId, found.getId());
        assertEquals(EdiEnum.Direction.INBOUND, found.getDirection());
        assertEquals(EdiEnum.MessageStatus.RECEIVED, found.getStatus());
        assertEquals("<msg-10482@partner>", found.getAs2MessageId());

        List<InterchangeEntity> interchanges = messageRepository.listInterchanges(messageId);
        assertEquals(1, interchanges.size());
        assertEquals(EdiEnum.DocType.PO_850, interchanges.get(0).getDocType());
        assertEquals("PO-1001", interchanges.get(0).getPoNumber());

        List<ProcessLogEntity> logs = messageRepository.listLogs(messageId);
        assertEquals(1, logs.size());
        assertEquals("AS2_RECEIVED", logs.get(0).getStep());
        assertEquals("OK", logs.get(0).getResult());
    }

    @Test
    void duplicateAs2MessageIdRejected() {
        MessageEntity first = MessageEntity.builder()
                .messageNo("M-260930-20001")
                .partnerCode("MSG_DUP")
                .direction(EdiEnum.Direction.INBOUND)
                .as2MessageId("<dup@partner>")
                .status(EdiEnum.MessageStatus.RECEIVED)
                .payloadSize(0L)
                .shadow(false)
                .build();
        messageRepository.save(first);

        MessageEntity dup = MessageEntity.builder()
                .messageNo("M-260930-20002")
                .partnerCode("MSG_DUP")
                .direction(EdiEnum.Direction.INBOUND)
                .as2MessageId("<dup@partner>")
                .status(EdiEnum.MessageStatus.RECEIVED)
                .payloadSize(0L)
                .shadow(false)
                .build();
        assertThrows(DataIntegrityViolationException.class, () -> messageRepository.save(dup));
    }
}
