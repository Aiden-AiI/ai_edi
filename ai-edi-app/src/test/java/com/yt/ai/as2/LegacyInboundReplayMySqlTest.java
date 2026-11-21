package com.yt.ai.as2;

import com.yt.ai.cases.inbound.InboundPersistence;
import com.yt.ai.domain.monitor.model.entity.MessageEntity;
import com.yt.ai.domain.translation.service.X12TestMessageGenerator;
import com.yt.ai.infrastructure.adapter.repository.*;
import com.yt.ai.infrastructure.dao.*;
import com.yt.ai.types.enums.EdiEnum;
import com.yt.ai.types.exception.AppException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.SQLException;
import java.util.*;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.*;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Real MySQL + production MyBatis XML, repositories, Spring transaction proxy, parser and storage. */
@EnabledIfEnvironmentVariable(named="SQL002_MYSQL_URL",matches=".+")
class LegacyInboundReplayMySqlTest extends LegacyInboundReplayFixture {
    JdbcTemplate jdbc;
    final String owner="SQL002_"+UUID.randomUUID();
    final List<String> owned=new ArrayList<>();
    static final List<String> TABLES=List.of("edi_message","edi_interchange","edi_process_log","edi_document","edi_task");
    @Override void initializePersistence() throws Exception {
        String url=System.getenv("SQL002_MYSQL_URL");
        assertEquals("jdbc:mysql://127.0.0.1:13307/sql002_test_inbound",url);
        assertEquals("true",System.getenv("SQL002_MYSQL_ISOLATED"));
        assertNotNull(System.getenv("SQL002_MYSQL_PASSWORD"));
        var ds=new DriverManagerDataSource(url,System.getenv("SQL002_MYSQL_USER"),System.getenv("SQL002_MYSQL_PASSWORD"));
        try(var c=ds.getConnection()) {
            assertEquals("MySQL",c.getMetaData().getDatabaseProductName());
            assertTrue(c.getMetaData().getDatabaseProductVersion().matches("8\\.0\\.32(?:[-+].*)?"));
            assertEquals("sql002_test_inbound",c.getCatalog());assertTrue(c.getAutoCommit());
        }
        jdbc=new JdbcTemplate(ds);
        assertEquals("InnoDB",jdbc.queryForObject("SELECT @@default_storage_engine",String.class));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()",Integer.class));
        for(String grant:jdbc.queryForList("SHOW GRANTS FOR CURRENT_USER",String.class))
            assertTrue(grant.startsWith("GRANT USAGE ON *.* TO ")||grant.contains(" ON `sql002_test_inbound`.* TO "),"User must be restricted to SQL002 schema");
        Path root=Path.of("").toAbsolutePath();while(!Files.exists(root.resolve("docs/dev-ops/mysql/sql/ai_edi.sql"))) root=root.getParent();
        String script=Files.readString(root.resolve("docs/dev-ops/mysql/sql/ai_edi.sql"));
        for(String name:TABLES) {
            int start=script.indexOf("CREATE TABLE IF NOT EXISTS `"+name+"` (");assertTrue(start>=0);
            String ddl=script.substring(start,script.indexOf(';',start)).replace("CREATE TABLE IF NOT EXISTS","CREATE TABLE")
                    .replaceAll("COMMENT='[^']*'\\s*$","COMMENT='"+owner+"'");
            jdbc.execute(ddl);owned.add(name);
            assertEquals(owner,jdbc.queryForObject("SELECT table_comment FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name=?",String.class,name));
            assertEquals("InnoDB",jdbc.queryForObject("SELECT engine FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name=?",String.class,name));
        }
        var factory=new SqlSessionFactoryBean();factory.setDataSource(ds);
        var config=new Configuration();config.setMapUnderscoreToCamelCase(true);factory.setConfiguration(config);
        factory.setMapperLocations(Arrays.stream(new String[]{"EdiMessage","EdiInterchange","EdiProcessLog","EdiDocument","EdiTask"})
                .map(n->new ClassPathResource("mybatis/mapper/"+n+"Mapper.xml")).toArray(ClassPathResource[]::new));
        var session=new SqlSessionTemplate(factory.getObject());
        messages=spy(new MessageRepository(session.getMapper(IEdiMessageDao.class),session.getMapper(IEdiInterchangeDao.class),session.getMapper(IEdiProcessLogDao.class)));
        documents=spy(new DocumentRepository(session.getMapper(IEdiDocumentDao.class)));tasks=spy(new TaskRepository(session.getMapper(IEdiTaskDao.class)));
        doAnswer(i->{try{return i.callRealMethod();}catch(DuplicateKeyException e){assertSqlError(e,1062,"23000");collisions.incrementAndGet();throw e;}}).when(messages).save(any());
        var proxy=new ProxyFactory(new InboundPersistence(messages,tasks,documents));proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(new DataSourceTransactionManager(ds),new AnnotationTransactionAttributeSource()));
        persistence=(InboundPersistence)proxy.getProxy();
    }
    @AfterEach void cleanupOwnedTables() {
        for(int i=owned.size()-1;i>=0;i--) {
            String name=owned.get(i);assertEquals(owner,jdbc.queryForObject("SELECT table_comment FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name=?",String.class,name));
            jdbc.execute("DROP TABLE `"+name+"`");
        }
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()",Integer.class));
        System.out.println("SQL002 cleanup verified: ownership="+owner+", tables="+owned+", remaining=0");
    }
    static void assertSqlError(Throwable error,int code,String state) {
        for(Throwable cause=error;cause!=null;cause=cause.getCause()) {
            if(cause instanceof SQLException sql) {
                assertEquals(code,sql.getErrorCode());assertEquals(state,sql.getSQLState());
                System.out.println("SQL002 real JDBC error: vendorCode="+sql.getErrorCode()+", SQLState="+sql.getSQLState());
                return;
            }
        }
        fail("Expected a real JDBC SQLException cause");
    }
    int count(String name){assertTrue(TABLES.contains(name));return jdbc.queryForObject("SELECT COUNT(*) FROM `"+name+"`",Integer.class);}
    void assertSinglePipeline() {assertEquals(2,count("edi_message"));assertEquals(1,count("edi_interchange"));assertEquals(1,count("edi_document"));assertEquals(1,count("edi_task"));assertEquals(4,count("edi_process_log"));}
    @Test void sequentialReplayPreservesBusinessResultAndAudit() throws Exception {
        var first=ingest("same",payload);assertEquals(first,ingest("same",payload));assertSinglePipeline();assertEquals(2,frozenFileCount());
    }
    @Test void concurrentSameBytesBothSucceedAfterActualUniqueConflict() throws Exception {
        synchronizeFirstQueries();var results=compete(()->ingest("same",payload),()->ingest("same",payload));
        assertEquals(results.get(0),results.get(1));assertEquals(1,collisions.get());assertSinglePipeline();assertEquals(4,frozenFileCount());
    }
    @Test void concurrentReplayMdnMustAgreeWithCommittedRows() throws Exception {
        synchronizeFirstQueries();var responses=compete(()->mdn("same",payload),()->mdn("same",payload));
        assertTrue(responses.stream().noneMatch(x->x.contains("processed/error")));assertSinglePipeline();assertEquals(1,collisions.get());
    }
    @Test void sameIdDifferentContentIsConflictWithNegativeMdn() {
        ingest("same",payload);assertThrows(AppException.class,()->ingest("same",changedPayload()));
        assertTrue(mdn("same",changedPayload()).contains("processed/error"));assertSinglePipeline();
    }
    @Test void concurrentDifferentContentHasOnlyOnePositiveMdn() throws Exception {
        synchronizeFirstQueries();var responses=compete(()->mdn("same",payload),()->mdn("same",changedPayload()));
        assertEquals(1,responses.stream().filter(x->x.contains("processed/error")).count());assertSinglePipeline();assertEquals(1,collisions.get());
    }
    @Test void differentIdsWithDistinctControlsAreReceivedNormally() {
        ingest("first",payload);byte[] another=X12TestMessageGenerator.generate(partner,
                X12TestMessageGenerator.Direction.INBOUND).content().getBytes(StandardCharsets.UTF_8);
        ingest("second",another);assertEquals(4,count("edi_message"));assertEquals(2,count("edi_interchange"));assertEquals(2,count("edi_document"));assertEquals(2,count("edi_task"));
    }
    @Test void differentIdSameTransactionUniqueKeyRollsBackWithoutSuccess() throws Exception {
        ingest("first",payload);var failure=assertThrows(DuplicateKeyException.class,()->ingest("second",payload));
        assertSqlError(failure,1062,"23000");assertSinglePipeline();assertEquals(4,frozenFileCount());
    }
    @Test void uniqueMessageNumberCollisionIsNotReplaySuccess() throws Exception {
        ingest("first",payload);String number=messages.findByAs2MessageId("TEST",EdiEnum.Direction.INBOUND,"first").orElseThrow().getMessageNo();
        when(generator.newMessage(anyString(),eq(EdiEnum.Direction.INBOUND),anyBoolean())).thenReturn(MessageEntity.builder().messageNo(number).partnerCode("TEST").direction(EdiEnum.Direction.INBOUND).build());
        assertThrows(DuplicateKeyException.class,()->ingest("second",changedPayload()));assertSinglePipeline();
        var winner=messages.findByAs2MessageId("TEST",EdiEnum.Direction.INBOUND,"first").orElseThrow();
        try(var frozen=files.open(winner.getPayloadPath())){assertArrayEquals(payload,frozen.readAllBytes(),"A message number collision must not overwrite frozen evidence");}
    }
    @Test void ackDatabaseFailureRollsBackEveryRowAndRetainsPreparedFilesThenRetryWorks() throws Exception {
        doAnswer(i->{MessageEntity m=i.getArgument(0);if(m.getDirection()==EdiEnum.Direction.OUTBOUND)throw new DataAccessResourceFailureException("injected ACK database failure");return i.callRealMethod();}).when(messages).save(any());
        assertThrows(DataAccessResourceFailureException.class,()->ingest("same",payload));
        for(String name:TABLES)assertEquals(0,count(name));assertEquals(2,frozenFileCount());
        doCallRealMethod().when(messages).save(any());assertNotNull(ingest("same",payload));assertSinglePipeline();
    }
    @Test void outboxFailureRollsBackAllRowsAndMdnIsNegative() {
        doAnswer(i->{
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            var failure=assertThrows(DataAccessException.class,()->jdbc.execute("SELECT `sql002_missing_column` FROM `edi_task`"));
            assertSqlError(failure,1054,"42S22");throw failure;
        }).when(tasks).enqueue(any(),anyString(),anyString());
        assertTrue(mdn("same",payload).contains("processed/error"));for(String name:TABLES)assertEquals(0,count(name));
    }
    @Test void unknownDuplicateLaterInTransactionIsNotSuccessfulReplay() {
        doThrow(duplicate("uk_document")).when(documents).save(any());
        assertThrows(DuplicateKeyException.class,()->ingest("same",payload));for(String name:TABLES)assertEquals(0,count(name));
    }
    @Test void filePreparationFailureNeverStartsDatabaseCommit() throws Exception {
        doThrow(new IOException("injected storage failure")).when(files).commit(eq("x12/out"),anyString(),any(Path.class));
        assertThrows(AppException.class,()->ingest("same",payload));for(String name:TABLES)assertEquals(0,count(name));assertEquals(1,frozenFileCount());
    }
    @Test void collationEquivalentIdIsNotIdenticalBusinessIdentity() {
        ingest("Case-ID",payload);assertThrows(AppException.class,()->ingest("case-id",payload));assertSinglePipeline();
    }
    @Test void zeroWinnerAfterReportedIdentityConflictCannotReturnSuccess() {
        doThrow(duplicate("uk_as2_message_id")).when(messages).save(any());
        assertThrows(DuplicateKeyException.class,()->ingest("same",payload));for(String name:TABLES)assertEquals(0,count(name));
    }
}
