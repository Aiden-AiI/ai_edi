package com.yt.ai.cases.inbound;

import java.io.InputStream;
import java.util.List;

public interface IInboundMessageService {

    InboundResult ingestX12(String partnerCode, InputStream x12, String as2MessageId);

    record InboundResult(String messageNo, List<String> poNumbers, String ackStatus, List<String> errors) {
    }
}
