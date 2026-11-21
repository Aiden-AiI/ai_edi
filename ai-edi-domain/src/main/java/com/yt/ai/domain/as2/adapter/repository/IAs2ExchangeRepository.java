package com.yt.ai.domain.as2.adapter.repository;

import java.util.List;
import java.util.Map;

/** Original transport evidence; recording a request does not prove peer delivery. */
public interface IAs2ExchangeRepository {
    record Outbound(String eventId, String partner, String sourceEventId, String messageId, String timestamp, byte[] payload) {}
    record Mdn(String eventId, String partner, String direction, String timestamp, int httpStatus,
               Map<String,List<String>> headers, byte[] body) {}
    record OriginalPayload(String messageId, String hash, byte[] payload, boolean signed, boolean encrypted) {}
    record LegacyReceipt(int status, Map<String,List<String>> headers, byte[] body) {}
    record GeneratedAck(String id, byte[] payload) {}
    OriginalPayload incoming(String eventId) throws Exception;
    LegacyReceipt legacyReceipt(String eventId) throws Exception;
    List<GeneratedAck> generatedAcks(String sourceEventId) throws Exception;
    void saveOutbound(Outbound outbound) throws Exception;
    Outbound outbound(String eventId) throws Exception;
    List<String> replies(String sourceEventId) throws Exception;
    void linkReceivedAck(String outboundEventId, String inboundEventId) throws Exception;
    List<String> receivedAcks(String outboundEventId) throws Exception;
    void saveMdn(Mdn mdn) throws Exception;
    Mdn mdn(String eventId) throws Exception;
}
