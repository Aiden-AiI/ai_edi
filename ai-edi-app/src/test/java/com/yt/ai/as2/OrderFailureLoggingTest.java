package com.yt.ai.as2;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.yt.ai.domain.translation.service.X12TestMessageGenerator;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import static org.junit.jupiter.api.Assertions.*;

class OrderFailureLoggingTest {
    @TempDir Path directory;
    @Test void uncertainHttpFailureLogsOrderAndAttemptWithSafeCauseAndKeepsState() throws Exception {
        var helper=new Order850RuntimeTest();
        Logger logger=(Logger) LoggerFactory.getLogger(Order850Runtime.class);
        var appender=new ListAppender<ILoggingEvent>(); appender.start(); logger.addAppender(appender);
        try {
            var runtime=helper.runtime(helper.partners(helper.partner()),helper.json,directory.toString(),
                    "long-test-keystore-password",(configuration,body,key)->{
                        throw new IOException("token=DO_NOT_LOG payload=PRIVATE_DATA",
                                new SocketTimeoutException("https://private-endpoint?secret=DO_NOT_LOG"));
                    });
            runtime.configure("TEST",helper.config());
            helper.inbox(new As2FileStore(directory,helper.json),"failure-log",
                    X12TestMessageGenerator.generate(helper.partner(),X12TestMessageGenerator.Direction.INBOUND).content().getBytes(StandardCharsets.UTF_8));
            runtime.poll(); runtime.awaitIdle();
            var job=runtime.jobs("TEST").get(0);
            assertEquals("UNCONFIRMED",runtime.push("TEST",job.id(),true).status());
            var logs=appender.list.stream().map(ILoggingEvent::getFormattedMessage).filter(line->line.contains("stage=order-http")).toList();
            assertEquals(1,logs.size()); String log=logs.get(0);
            assertTrue(log.contains(job.orderId())); assertTrue(log.contains("attempt="));
            assertTrue(log.contains("java.net.SocketTimeoutException")); assertTrue(log.contains("frames="));
            assertFalse(log.contains("DO_NOT_LOG")); assertFalse(log.contains("PRIVATE_DATA")); assertFalse(log.contains("private-endpoint"));
            runtime.poll(); runtime.awaitIdle(); assertEquals(1,helper.database.attempts("TEST",job.id()).size());
        } finally { logger.detachAppender(appender); appender.stop(); helper.close(); }
    }
}
