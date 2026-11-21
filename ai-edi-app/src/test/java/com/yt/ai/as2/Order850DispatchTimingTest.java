package com.yt.ai.as2;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class Order850DispatchTimingTest {
    @Test void defaultLeaseAndLegacyTimeoutStayUnchanged() {
        assertEquals(120000, Order850DispatchTiming.leaseMs(120000,
                Order850DispatchTiming.DEFAULT_HTTP_TIMEOUT_MS));
        assertEquals(61000, Order850DispatchTiming.responseWaitMs(60000));
    }

    @Test void maximumTimeoutExtendsDefaultLease() {
        assertEquals(121000, Order850DispatchTiming.responseWaitMs(120000));
        assertEquals(151000, Order850DispatchTiming.leaseMs(120000, 120000));
    }

    @Test void longerConfiguredLeaseIsNeverShortened() {
        assertEquals(180000, Order850DispatchTiming.leaseMs(180000, 120000));
        assertEquals(120000, Order850DispatchTiming.leaseMs(120000, 1000));
    }

    @Test void minimumConfiguredLeaseAlsoCoversLegacyHttpWindow() {
        assertEquals(91000, Order850DispatchTiming.leaseMs(90000, 60000));
    }
}
