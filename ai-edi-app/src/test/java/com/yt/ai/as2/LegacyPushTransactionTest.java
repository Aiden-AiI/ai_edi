package com.yt.ai.as2;

import com.yt.ai.cases.task.*;
import com.yt.ai.domain.document.adapter.repository.IDocumentRepository;
import com.yt.ai.domain.document.model.entity.DocumentEntity;
import com.yt.ai.domain.monitor.adapter.repository.IMessageRepository;
import com.yt.ai.domain.partner.adapter.repository.IPartnerRepository;
import com.yt.ai.domain.platform.adapter.port.IDistributionPlatformPort;
import com.yt.ai.domain.task.adapter.repository.ITaskRepository;
import com.yt.ai.domain.task.model.entity.TaskEntity;
import com.yt.ai.types.enums.EdiEnum;
import com.yt.ai.types.enums.ResponseCode;
import com.yt.ai.types.exception.AppException;
import org.junit.jupiter.api.*;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LegacyPushTransactionTest {
    JdbcTemplate jdbc;
    IDocumentRepository documents;
    IMessageRepository messages;
    IDistributionPlatformPort platform;
    PushOrderHandler handler;
    final AtomicBoolean owned=new AtomicBoolean(true);
    final TaskEntity task=TaskEntity.builder().id(1L).owner("current-owner").bizKey("TEST+PO-1")
            .payload("{\"partnerCode\":\"TEST\",\"poNumber\":\"PO-1\",\"messageId\":9,\"stControl\":\"1\"}").build();

    @BeforeEach void setup() throws Exception {
        var ds=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1","sa","");
        jdbc=new JdbcTemplate(ds);jdbc.execute("CREATE TABLE tx_probe(kind VARCHAR(24))");
        var partners=mock(IPartnerRepository.class);
        when(partners.findByCode("TEST")).thenReturn(Optional.of(new Order850RuntimeTest().partner()));
        documents=mock(IDocumentRepository.class);messages=mock(IMessageRepository.class);platform=mock(IDistributionPlatformPort.class);
        var document=DocumentEntity.builder().partnerCode("TEST").poNumber("PO-1").status(EdiEnum.DocumentStatus.RECEIVED).build();
        when(documents.find("TEST","PO-1",EdiEnum.DocType.PO_850)).thenReturn(Optional.of(document));
        when(documents.save(any())).thenAnswer(invocation->{write("document");return 1L;});
        doAnswer(invocation->{write("log");return null;}).when(messages).appendLog(any(),anyString(),anyString(),anyString());
        var tasks=mock(ITaskRepository.class);
        when(tasks.lockOwnedTask(1L,"current-owner")).thenAnswer(invocation->{
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());return owned.get();
        });
        when(platform.createOrder(anyString(),nullable(String.class),anyString(),any())).thenAnswer(invocation->{
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            assertEquals("TEST+PO-1+1",invocation.getArgument(2));
            return new IDistributionPlatformPort.CreateOrderResult("LOCAL-CONFIRMED",false);
        });
        var writer=new PushOrderPersistence(documents,messages,tasks);
        var proxy=new ProxyFactory(writer);proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(new DataSourceTransactionManager(ds),new AnnotationTransactionAttributeSource()));
        handler=new PushOrderHandler(partners,documents,messages,platform,(PushOrderPersistence)proxy.getProxy());
    }
    void write(String kind){assertTrue(TransactionSynchronizationManager.isActualTransactionActive());jdbc.update("INSERT INTO tx_probe VALUES(?)",kind);}
    int rows(){return jdbc.queryForObject("SELECT COUNT(*) FROM tx_probe",Integer.class);}
    @Test void platformRunsOutsideTransactionAndDeliveryRowsCommitTogether() throws Exception {
        handler.handle(task);assertEquals(2,rows());verify(platform,times(1)).createOrder(anyString(),nullable(String.class),anyString(),any());
    }
    @Test void failedAuditWriteRollsBackDocumentWrite() {
        doAnswer(invocation->{write("log");throw new IllegalStateException("injected log failure");})
                .when(messages).appendLog(any(),anyString(),anyString(),anyString());
        var failure=assertThrows(AppException.class,()->handler.handle(task));
        assertEquals(ResponseCode.TASK_ERROR.getCode(),failure.getCode());assertEquals(0,rows());
    }
    @Test void ownerLossDuringPlatformCallCannotWritePushedState() throws Exception {
        doAnswer(invocation->{assertFalse(TransactionSynchronizationManager.isActualTransactionActive());owned.set(false);
            return new IDistributionPlatformPort.CreateOrderResult("LATE-RESULT",false);})
                .when(platform).createOrder(anyString(),nullable(String.class),anyString(),any());
        var failure=assertThrows(AppException.class,()->handler.handle(task));
        assertEquals(ResponseCode.TASK_ERROR.getCode(),failure.getCode());assertEquals(0,rows());verify(documents,never()).save(any());
    }
}
