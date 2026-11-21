package com.yt.ai.as2;

import com.yt.ai.types.observability.TechnicalFailure;
import java.sql.SQLException;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TechnicalFailureTest {
    @Test void nestedTechnicalCauseAndFramesAreRetainedWithoutFreeText() {
        var root=new SQLException("token=secret database-url private-address", "23000", 1062);
        var failure=new IllegalStateException("customer-name phone credentials", root);
        var evidence=TechnicalFailure.capture(failure);
        assertEquals(2,evidence.causes().size());
        assertEquals(SQLException.class.getName(),evidence.causes().get(1).type());
        assertEquals("23000",evidence.causes().get(1).sqlState());
        assertEquals(1062,evidence.causes().get(1).vendorCode());
        assertFalse(evidence.causes().get(0).frames().isEmpty());
        for(String secret:new String[]{"token=secret","database-url","private-address","customer-name","credentials"})
            assertFalse(evidence.toString().contains(secret));
    }
    @Test void causeAndStackDepthAreBounded() {
        Throwable failure=null;
        for(int i=0;i<20;i++) failure=new RuntimeException("not logged",failure);
        StackTraceElement[] frames=new StackTraceElement[1000];
        Arrays.fill(frames,new StackTraceElement("Class","method","File.java",10));failure.setStackTrace(frames);
        var evidence=TechnicalFailure.capture(failure);
        assertEquals(8,evidence.causes().size());assertEquals(12,evidence.causes().get(0).frames().size());assertTrue(evidence.truncated());
    }
    @Test void cyclicCausesAndUntrustedSqlStateDoNotLeakOrLoop() {
        var cyclic=new RuntimeException("secret") { @Override public synchronized Throwable getCause(){return this;} };
        assertEquals(1,TechnicalFailure.capture(cyclic).causes().size());
        assertTrue(TechnicalFailure.capture(cyclic).truncated());
        assertNull(TechnicalFailure.capture(new SQLException("secret","private-url",1)).causes().get(0).sqlState());
    }
}
