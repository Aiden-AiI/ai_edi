package com.yt.ai.cases.inbound;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.document.adapter.repository.IDocumentRepository;
import com.yt.ai.domain.monitor.adapter.repository.IMessageRepository;
import com.yt.ai.domain.monitor.model.entity.InterchangeEntity;
import com.yt.ai.domain.task.adapter.repository.ITaskRepository;
import com.yt.ai.types.enums.EdiEnum;
import com.yt.ai.types.enums.ResponseCode;
import com.yt.ai.types.exception.AppException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.dao.DuplicateKeyException;
import java.sql.SQLException;
import java.util.*;

/** Commits prepared inbound rows and queue entries; never reads or writes payload files. */
@Slf4j
@Service
public class InboundPersistence {
    private final IMessageRepository messages;
    private final ITaskRepository tasks;
    private final IDocumentRepository documents;
    private final ObjectMapper json = new ObjectMapper();

    public InboundPersistence(IMessageRepository messages, ITaskRepository tasks, IDocumentRepository documents) {
        this.messages = messages;
        this.tasks = tasks;
        this.documents = documents;
    }

    @Transactional(rollbackFor = Exception.class)
    public IInboundMessageService.InboundResult commit(InboundMessageService.PreparedInbound prepared) {
        var inbound = prepared.inbound();
        var partner = prepared.partner();
        Long inboundId;
        try {
            inboundId = messages.save(inbound);
        } catch (DuplicateKeyException failure) {
            // Only the first inbound INSERT and this exact MySQL unique key qualify.
            for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                if (cause instanceof SQLException sql && sql.getErrorCode() == 1062
                        && "23000".equals(sql.getSQLState()) && sql.getMessage() != null
                        && sql.getMessage().matches("(?s).*for key '(?:[^']+\\.)?uk_as2_message_id'.*"))
                    throw new DuplicateInboundIdentity(failure);
            }
            throw failure;
        }
        inbound.setId(inboundId);
        messages.appendLog(inboundId, "STORED", "OK", inbound.getPayloadPath());
        messages.appendLog(inboundId, "PARSED", prepared.validationErrors() ? "REJECTED" : "OK",
                prepared.validationErrors() ? inbound.getErrorMessage() : null);
        List<String> poNumbers = new ArrayList<>();
        List<String> mappingErrors = new ArrayList<>();
        for (var draft : prepared.transactions()) {
            if (draft.poNumber() != null) poNumbers.add(draft.poNumber());
            Long interchangeId = messages.saveInterchange(InterchangeEntity.builder()
                    .messageId(inboundId).partnerCode(partner.getPartnerCode()).direction(EdiEnum.Direction.INBOUND)
                    .isaControl(prepared.interchange().controlNumber()).gsControl(draft.group().controlNumber())
                    .stControl(draft.transaction().controlNumber()).docType(draft.docType()).poNumber(draft.poNumber())
                    .status(prepared.status()).ackStatus(prepared.ackStatus()).createTime(prepared.now()).updateTime(prepared.now()).build());
            if (draft.mappingError() != null) mappingErrors.add(draft.mappingError());
            if (draft.document() != null) {
                var document = draft.document();
                document.setInterchangeId(interchangeId);
                documents.save(document);
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("partnerCode", partner.getPartnerCode());
                payload.put("messageId", inboundId);
                payload.put("messageNo", inbound.getMessageNo());
                payload.put("poNumber", document.getPoNumber());
                payload.put("stControl", draft.transaction().controlNumber());
                payload.put("interchangeId", interchangeId);
                tasks.enqueue(EdiEnum.TaskType.PUSH_ORDER,
                        partner.getPartnerCode() + "+" + document.getPoNumber() + "+" + draft.transaction().controlNumber(), encode(payload));
            }
        }
        String mappedResult = prepared.validationErrors() ? "SKIPPED" : mappingErrors.isEmpty() ? "OK" : "PARTIAL";
        messages.appendLog(inboundId, "MAPPED", mappedResult,
                mappingErrors.isEmpty() ? "poCount=" + poNumbers.size() : String.join("; ", mappingErrors));
        messages.save(prepared.ack());
        log.debug("997 stored partner={} inbound={} ack={} path={}", partner.getPartnerCode(), inbound.getMessageNo(),
                prepared.ackStatus(), prepared.ack().getPayloadPath());
        messages.appendLog(inboundId, "ACK_BUILT", "OK", prepared.ackStatus().name());
        List<String> resultErrors = new ArrayList<>(prepared.validationMessages());
        resultErrors.addAll(mappingErrors);
        return new IInboundMessageService.InboundResult(inbound.getMessageNo(), List.copyOf(poNumbers),
                prepared.ackStatus().name(), List.copyOf(resultErrors));
    }

    /** Propagates out of the transaction proxy before the caller reads the durable winner. */
    static final class DuplicateInboundIdentity extends DuplicateKeyException {
        DuplicateInboundIdentity(DuplicateKeyException cause) { super("Concurrent inbound AS2 identity", cause); }
    }

    private String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException failure) {
            throw new AppException(ResponseCode.MAPPING_ERROR.getCode(), "序列化单据失败", failure);
        }
    }
}
