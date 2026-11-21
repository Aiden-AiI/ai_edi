package com.yt.ai.infrastructure.adapter.port;

import com.yt.ai.domain.document.model.entity.PurchaseOrder;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LoggingDistributionPlatformPortTest {
    @Test void unconfiguredPlatformNeverInventsDeliveryReference() {
        var port = new LoggingDistributionPlatformPort();
        var order = new PurchaseOrder();
        order.setPoNumber("PO-778120");
        var result = port.createOrder("TEST", "TEST_CHANNEL", "TEST+PO-778120+1", order);
        assertTrue(result.skipped());
        assertNull(result.platformRef(), "No external call means no platform delivery reference");
    }

    @Test void missingOrderStillReturnsExplicitSkipWithoutReference() {
        var result = new LoggingDistributionPlatformPort().createOrder("TEST", "TEST_CHANNEL", "key", null);
        assertTrue(result.skipped());
        assertNull(result.platformRef());
    }
}
