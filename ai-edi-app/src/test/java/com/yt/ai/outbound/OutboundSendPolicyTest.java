package com.yt.ai.outbound;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

class OutboundSendPolicyTest {
    @ParameterizedTest
    @CsvSource({"MDN_VERIFIED,SENT", "SEND_FAILED,ERROR", "SEND_UNCONFIRMED,UNCONFIRMED", "SENDING,UNCONFIRMED", "OTHER,UNCONFIRMED"})
    void transportClassificationPreservesDetail(String input, String state) {
        var result = OutboundSendPolicy.completed(input, "original-detail");
        assertEquals(state, result.state());
        assertEquals("original-detail", result.detail());
    }
    @Test void missingStatusOrDetailDoesNotBecomeDeliveryProof() {
        assertEquals(new OutboundSendPolicy.Result("UNCONFIRMED", null), OutboundSendPolicy.completed(null, null));
    }
    @Test void preparationFailureIsErrorWithTheOriginalReviewMessage() {
        assertEquals(new OutboundSendPolicy.Result("ERROR", "发送准备失败，请核对伙伴配置"), OutboundSendPolicy.failed(false));
    }
    @Test void failureAfterStartingTransportIsUnconfirmedWithTheOriginalNoReplayMessage() {
        assertEquals(new OutboundSendPolicy.Result("UNCONFIRMED", "发送异常，送达情况待核对；禁止自动重发"), OutboundSendPolicy.failed(true));
    }
    @Test void budgetRemainsSeventyFiveMinutes() {
        assertEquals(4_500_000L, OutboundSendPolicy.LEASE_MS);
    }
}
