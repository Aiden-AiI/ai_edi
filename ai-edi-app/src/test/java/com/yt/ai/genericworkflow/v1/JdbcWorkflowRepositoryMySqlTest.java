package com.yt.ai.genericworkflow.v1;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yt.ai.domain.genericworkflow.CanonicalJson;
import com.yt.ai.infrastructure.dao.genericworkflow.JdbcWorkflowRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static com.yt.ai.domain.genericworkflow.WorkflowModel.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real Repository calls against an explicitly isolated native MySQL 8.0.32 only. */
class JdbcWorkflowRepositoryMySqlTest {
    static final ObjectMapper JSON=new ObjectMapper();
    static DriverManagerDataSource source; static JdbcTemplate sql;
    JdbcWorkflowRepository repo;
    @BeforeAll static void guard() {
        String url=System.getenv("GW_V1_MYSQL_URL");
        if(Boolean.getBoolean("gw.v1.mysql.required"))assertNotNull(url,"Native MySQL required, cannot skip");
        Assumptions.assumeTrue(url!=null,"GW_V1_MYSQL_URL not supplied; not a database acceptance result");
        assertEquals("jdbc:mysql://127.0.0.1:13316/gw_v1_test",url);assertEquals("true",System.getenv("GW_V1_MYSQL_ISOLATED"));
        source=new DriverManagerDataSource(url,System.getenv("GW_V1_MYSQL_USER"),System.getenv("GW_V1_MYSQL_PASSWORD"));sql=new JdbcTemplate(source);
        assertEquals("8.0.32",sql.queryForObject("SELECT VERSION()",String.class));assertEquals("gw_v1_test",sql.queryForObject("SELECT DATABASE()",String.class));
        assertNotNull(System.getenv("GW_V1_MYSQL_SERVER_UUID"));assertEquals(System.getenv("GW_V1_MYSQL_SERVER_UUID"),sql.queryForObject("SELECT @@server_uuid",String.class));
        assertEquals(13316,sql.queryForObject("SELECT @@port",Integer.class));assertEquals("gw_v1@127.0.0.1",sql.queryForObject("SELECT CURRENT_USER()",String.class));
        for(String grant:sql.queryForList("SHOW GRANTS",String.class))assertTrue(grant.contains(" ON `gw_v1_test`.* TO ")||grant.startsWith("GRANT USAGE ON *.* TO "),"Unexpected grant scope");
        System.out.println("V1 native MySQL preflight: version=8.0.32 port=13316 schema=gw_v1_test server_uuid="+sql.queryForObject("SELECT @@server_uuid",String.class));
    }
    @BeforeEach void setup(){clean();repo=new JdbcWorkflowRepository(source,JSON);repo.initialize();}
    @AfterEach void cleanup(){clean();}
    static void clean(){for(String t:List.of("gw_v1_audit","gw_v1_attempt","gw_v1_execution","gw_v1_revision","gw_v1_definition","gw_v1_schema","gw_v1_artifact","gw_v1_counter")){
        var ownership=sql.queryForList("SELECT table_comment FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name=?",String.class,t);
        if(!ownership.isEmpty())assertEquals("GW_V1_ISOLATED_TEST",ownership.get(0),"Refusing to clean unowned table");sql.execute("DROP TABLE IF EXISTS "+t);
    }}
    static Definition definition(){return new Definition("invoice","V1 test","","OUTBOUND","test","810","004010","T",List.of(new Node("trigger","WEBHOOK","trigger",JSON.createObjectNode(),0,0)),List.of());}
    void publish(){assertEquals(1,repo.save("test/invoice",0,definition()));repo.publish("test/invoice",1);}
    ObjectNode ref(){return JSON.createObjectNode().put("artifactId","a".repeat(64)).put("mediaType","application/json").put("size",2);}
    JdbcWorkflowRepository.Execution reserve(){publish();return repo.reserve("test/invoice",1,"same","b".repeat(64),ref());}
    @Test void freshInitializationAndRepeat(){repo.initialize();assertEquals(8,sql.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name LIKE 'gw_v1_%'",Integer.class));assertEquals(4,sql.queryForObject("SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema=DATABASE()",Integer.class));}
    @Test void upgradeLeavesLegacyTablesAndRowsUnchanged() throws Exception {
        String ddl=Files.readString(Path.of("../docs/dev-ops/mysql/sql/ai_edi.sql"));
        var definitions=Pattern.compile("(?s)CREATE TABLE IF NOT EXISTS `([A-Za-z0-9_]+)`.*?;").matcher(ddl);
        var created=new ArrayList<String>();var before=new TreeMap<String,String>();
        try {
            while(definitions.find()) {
                String name=definitions.group(1);assertEquals(0,sql.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name=?",Integer.class,name));
                sql.execute(definitions.group());created.add(name);before.put(name,sql.queryForMap("SHOW CREATE TABLE "+name).get("Create Table").toString());
            }
            assertEquals(20,created.size());sql.update("INSERT INTO edi_task(task_type,biz_key,payload,status) VALUES ('TRANSLATE','V1_UPGRADE_PROBE','old-row','PENDING')");before.put("edi_task",sql.queryForMap("SHOW CREATE TABLE edi_task").get("Create Table").toString());repo.initialize();
            for(var old:before.entrySet())assertEquals(old.getValue(),sql.queryForMap("SHOW CREATE TABLE "+old.getKey()).get("Create Table"));
            assertEquals("old-row",sql.queryForObject("SELECT payload FROM edi_task WHERE biz_key='V1_UPGRADE_PROBE'",String.class));
            publish();assertNotNull(repo.reserve("test/invoice",1,"upgrade","b".repeat(64),ref()));
            System.out.println("V1 additive upgrade preserves all 20 legacy baseline tables and existing task row");
        } finally {Collections.reverse(created);for(String table:created)sql.execute("DROP TABLE "+table);}
    }
    @Test void publishedRevisionCannotUpdateOrDelete(){publish();assertEquals(definition(),repo.revision("test/invoice",1).definition());assertThrows(Exception.class,()->sql.update("UPDATE gw_v1_revision SET digest=?", "c".repeat(64)));assertThrows(Exception.class,()->sql.update("DELETE FROM gw_v1_revision"));repo.publish("test/invoice",1);}
    @Test void schemaRevisionIsImmutable(){var doc=JSON.createObjectNode().put("kind","JSON");doc.set("schema",JSON.createObjectNode().put("type","object"));repo.register("test",1,doc);repo.register("test",1,doc);assertEquals(doc,repo.get("test",1));assertThrows(Exception.class,()->sql.update("DELETE FROM gw_v1_schema"));}
    @Test void executionsSurviveNewRepository(){var e=reserve();var fresh=new JdbcWorkflowRepository(source,JSON);assertEquals(e,fresh.find(e.id()));assertEquals(1,fresh.recoverable().size());}
    @Test void attemptCASAndStableIdentity(){var e=reserve();var a=repo.start(e.id(),"send",true,ref());repo.finish(a,Result.success(JSON.createObjectNode().put("ok",true)),ref());assertThrows(Exception.class,()->repo.finish(a,Result.success(ref()),ref()));assertThrows(Exception.class,()->repo.start(e.id(),"send",true,ref()));assertEquals(Status.SUCCESS,repo.attempts(e.id()).get(0).state());}
    @Test void transactionRollsBackRevisionAndAttempt(){assertThrows(RuntimeException.class,()->repo.transaction(()->{repo.save("test/invoice",0,definition());repo.publish("test/invoice",1);throw new IllegalStateException("rollback");}));assertEquals(0,sql.queryForObject("SELECT COUNT(*) FROM gw_v1_definition",Integer.class));var e=reserve();assertThrows(RuntimeException.class,()->repo.transaction(()->{repo.start(e.id(),"pure",false,ref());throw new IllegalStateException("rollback");}));assertTrue(repo.attempts(e.id()).isEmpty());}
    @Test void idempotencyAndUniqueConflict(){var e=reserve();assertEquals(e,repo.reserve("test/invoice",1,"same","b".repeat(64),ref()));assertThrows(Exception.class,()->repo.reserve("test/invoice",1,"same","c".repeat(64),ref()));assertThrows(Exception.class,()->repo.save("test/invoice",0,definition()));assertEquals(1,sql.queryForObject("SELECT COUNT(*) FROM gw_v1_execution",Integer.class));}
    @Test void concurrentDraftAndExecutionCAS()throws Exception{var e=reserve();var gate=new CountDownLatch(1);var pool=Executors.newFixedThreadPool(2);try{var jobs=new ArrayList<Future<Boolean>>();for(int i=0;i<2;i++)jobs.add(pool.submit(()->{gate.await();try{new JdbcWorkflowRepository(source,JSON).save("test/invoice",1,definition());return true;}catch(IllegalStateException conflict){return false;}}));gate.countDown();int winners=0;for(var f:jobs)if(f.get(5,TimeUnit.SECONDS))winners++;assertEquals(1,winners);assertTrue(repo.transition(e.id(),0,Status.RUNNING,Status.SUCCESS));assertFalse(repo.transition(e.id(),0,Status.RUNNING,Status.FAILED));}finally{pool.shutdownNow();}}
    @Test void crashReloadAndUnknownNeverClaimed(){var e=reserve();var a=repo.start(e.id(),"http",true,ref());var restarted=new JdbcWorkflowRepository(source,JSON);assertEquals(a,restarted.attempts(e.id()).get(0));restarted.interrupted(a,Status.UNCONFIRMED);assertTrue(restarted.transition(e.id(),0,Status.RUNNING,Status.UNCONFIRMED));assertTrue(restarted.recoverable().isEmpty());assertThrows(Exception.class,()->restarted.start(e.id(),"http",true,ref()));}
}
