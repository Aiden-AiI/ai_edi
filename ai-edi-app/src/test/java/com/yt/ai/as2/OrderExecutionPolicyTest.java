package com.yt.ai.as2;

import com.yt.ai.types.enums.OrderJobState;
import com.yt.ai.types.enums.OrderResolution;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OrderExecutionPolicyTest {
    @Test void dispatchAndReviewSetsRemainDistinctAndUnknownHistoryIsNotDispatchable() {
        for(var state:OrderJobState.values()){
            assertEquals(state==OrderJobState.READY||state==OrderJobState.PAUSED||state==OrderJobState.ERROR,OrderJobState.dispatchable(state.name()));
            assertEquals(state==OrderJobState.UNCONFIRMED||state==OrderJobState.DISPATCHING,OrderJobState.reviewable(state.name()));
        }
        assertFalse(OrderJobState.dispatchable("UNKNOWN"));assertFalse(OrderJobState.dispatchable(null));
        assertEquals(OrderJobState.SYNCED,OrderJobState.delivery(true,true));
        assertEquals(OrderJobState.UNCONFIRMED,OrderJobState.delivery(false,true));
        assertEquals(OrderJobState.ERROR,OrderJobState.delivery(false,false));
    }
    @Test void humanOutcomesKeepStoredAndAuditValues() {
        assertEquals("SYNCED",OrderResolution.fromConfirmedDelivery(true).state());
        assertEquals("RECONCILED_DELIVERED",OrderResolution.DELIVERED.auditState());
        assertEquals("ERROR",OrderResolution.fromConfirmedDelivery(false).state());
        assertEquals("RECONCILED_NOT_DELIVERED",OrderResolution.NOT_DELIVERED.auditState());
    }
}
