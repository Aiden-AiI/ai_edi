package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.infrastructure.dao.*;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.junit.jupiter.api.Assertions.*;

/** Native mysql-client scripts versus the actual application mapper constructors; no full app/network startup. */
@EnabledIfEnvironmentVariable(named="MIG005_MYSQL_URL",matches=".+")
class Mig005SchemaMySqlTest {
    static final String URL="jdbc:mysql://127.0.0.1:13307/mig005_test_schema";
    static final Set<String> MISSING=Set.of("edi_ai_record","edi_as2_event_index","edi_event_order_link",
            "edi_inventory846_config","edi_inventory846_job","edi_inventory846_artifact","edi_inventory846_file_link");
    static final Pattern CREATE=Pattern.compile("(?is)\\bCREATE TABLE IF NOT EXISTS `?(\\w+)`?\\s*\\(.*?;");
    final String owner="MIG005_"+UUID.randomUUID();
    Path root; DataSource source; JdbcTemplate jdbc; Set<String> allowed;
    String failTable;

    @BeforeEach void preflight() throws Exception {
        assertEquals(URL,System.getenv("MIG005_MYSQL_URL"));
        assertEquals("true",System.getenv("MIG005_MYSQL_ISOLATED"));
        assertNotNull(System.getenv("MIG005_MYSQL_USER"));
        assertTrue(System.getenv("MIG005_MYSQL_PASSWORD")!=null&&!System.getenv("MIG005_MYSQL_PASSWORD").isBlank());
        source=new DriverManagerDataSource(URL,System.getenv("MIG005_MYSQL_USER"),System.getenv("MIG005_MYSQL_PASSWORD"));
        jdbc=new JdbcTemplate(source);
        try(var c=source.getConnection()) {
            assertEquals("MySQL",c.getMetaData().getDatabaseProductName());
            assertEquals("8.0.32",c.getMetaData().getDatabaseProductVersion());
            assertEquals("mig005_test_schema",c.getCatalog());
        }
        assertEquals("InnoDB",jdbc.queryForObject("SELECT @@default_storage_engine",String.class));
        assertEmptySchema();
        for(String grant:jdbc.queryForList("SHOW GRANTS FOR CURRENT_USER",String.class))
            assertTrue(grant.startsWith("GRANT USAGE ON *.* TO ")||grant.contains(" ON `mig005_test_schema`.* TO "),"Restricted schema grants required");
        root=Path.of("").toAbsolutePath();while(!Files.exists(root.resolve("docs/dev-ops/mysql/sql/ai_edi.sql")))root=root.getParent();
        allowed=new TreeSet<>();
        for(Path dir:List.of(root.resolve("docs/dev-ops/mysql/sql"),root.resolve("ai-edi-infrastructure/src/main/resources/db")))
            try(var paths=Files.list(dir)) {for(Path path:paths.filter(p->p.toString().endsWith(".sql")).toList()) {
                var matches=CREATE.matcher(Files.readString(path));while(matches.find())allowed.add(matches.group(1));
            }}
        // 守卫值跟随 schema 演进：P2 加入 edi_metrics_rollup/edi_sku_mapping/edi_order850_risk_gate 合计 94 张。
        // 此断言是"漂移报警"，schema 变更时同步更新，防止未知表混入被装饰。
        assertEquals(94,allowed.size());
    }
    void assertEmptySchema() {
        for(var pair:Map.of("tables","table_schema","routines","routine_schema","triggers","trigger_schema","events","event_schema").entrySet())
            assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM information_schema."+pair.getKey()+" WHERE "+pair.getValue()+"=DATABASE()",Integer.class));
    }
    // Ownership decoration is the only transformation of native SQL; original types, columns and constraints stay intact.
    String ownedCreate(String sql,String table) {
        assertTrue(allowed.contains(table));
        if(table.equals(failTable)) { failTable=null;throw new IllegalStateException("MIG005 injected interruption before "+table); }
        return sql.replaceFirst(";\\s*$","").replaceFirst("(?is)\\s+COMMENT\\s*=\\s*'[^']*'\\s*$","")+" COMMENT='"+owner+"'";
    }
    DataSource ownedSource() {
        return new DelegatingDataSource(source) {
            @Override public Connection getConnection() throws SQLException {
                Connection real=super.getConnection();
                return (Connection)Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class[]{Connection.class},(p,m,a)-> {
                    Object value=invoke(real,m,a);
                    if(m.getName().equals("createStatement")) {
                        Statement statement=(Statement)value;
                        return Proxy.newProxyInstance(Statement.class.getClassLoader(),new Class[]{Statement.class},(q,n,b)-> {
                            if(b!=null&&b.length>0&&b[0] instanceof String sql) {
                                var match=CREATE.matcher(sql+";");if(match.find())b[0]=ownedCreate(sql,match.group(1));
                            }
                            return invoke(statement,n,b);
                        });
                    }
                    return value;
                });
            }
        };
    }
    static Object invoke(Object target,Method method,Object[] args) throws Throwable {
        try{return method.invoke(target,args);}catch(InvocationTargetException ex){throw ex.getCause();}
    }
    void app(boolean enabled) {
        DataSource ds=ownedSource();var json=new ObjectMapper();
        new Order850Mapper(ds,json,enabled);new Inventory846Mapper(ds,json,enabled);
        new Order855Mapper(ds,enabled);new Order856Mapper(ds,enabled);
        new WorkflowMapper(ds,json,enabled);new WorkflowMappingMapper(ds,json,enabled);
        new WebhookMapper(ds,json,enabled);new WorkflowPortLogMapper(ds,enabled);
        new GovernanceMapper(ds,enabled);new AiUsageMapper(ds,enabled);new com.yt.ai.infrastructure.dao.AlertMapper(ds,enabled);new com.yt.ai.infrastructure.dao.ExceptionHubMapper(ds,enabled);new Inventory846GateMapper(ds,json,enabled);new DataGovernanceMapper(ds,json,enabled);new com.yt.ai.infrastructure.dao.PartnerGuideMapper(ds,json,enabled);new As2AsyncMdnMapper(ds,json,enabled);new Invoice810Mapper(ds,enabled);new Inventory846ImapMapper(ds,json,enabled);new DocumentReconcileMapper(ds,json,enabled);new P1PlatformMapper(ds,enabled);new MetricsRollupMapper(ds,enabled);new P2AiMapper(ds,json,enabled);
    }
    void nativeScript(String file) throws Exception {
        for(String table:tables())assertEquals(owner,jdbc.queryForObject("SELECT table_comment FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name=?",String.class,table));
        for(String comment:jdbc.queryForList("SELECT routine_comment FROM information_schema.routines WHERE routine_schema=DATABASE()",String.class))assertEquals(owner,comment);
        String input=Files.readString(root.resolve("docs/dev-ops/mysql/sql/"+file));
        var match=CREATE.matcher(input);var decorated=new StringBuffer();
        while(match.find())match.appendReplacement(decorated,Matcher.quoteReplacement(ownedCreate(match.group(),match.group(1))+";"));
        match.appendTail(decorated);
        // Mark the one routine owned by the X12 script, including on failure before its final DROP.
        String sql=decorated.toString().replace("CREATE PROCEDURE edi_initialize_x12_indexes()","CREATE PROCEDURE edi_initialize_x12_indexes() COMMENT '"+owner+"'");
        // mysql 客户端可经 MIG005_MYSQL_CLI 覆盖（默认容器内客户端；
        // 原硬编码本机路径在他人机器上不存在，属可移植性缺陷）。
        // docker exec 不透传宿主环境变量，MYSQL_PWD 须经 --env 显式进入容器。
        var cli=System.getenv().getOrDefault("MIG005_MYSQL_CLI","docker exec -i -e MYSQL_PWD ai-edi-mysql-iso mysql --no-defaults --protocol=TCP --host=127.0.0.1 --port=3306 --user={user} --database=mig005_test_schema --batch");
        var pb=new ProcessBuilder(cli.replace("{user}",System.getenv("MIG005_MYSQL_USER")).split("\\s+")).redirectErrorStream(true);
        pb.environment().put("MYSQL_PWD",System.getenv("MIG005_MYSQL_PASSWORD"));
        Path output=Files.createTempFile("mig005-client-",".log");pb.redirectOutput(output.toFile());
        Process process=pb.start();
        try {
            try(var writer=process.getOutputStream()){writer.write(sql.getBytes(StandardCharsets.UTF_8));}
            assertTrue(process.waitFor(30,TimeUnit.SECONDS),"Native client timeout");
            assertEquals(0,process.exitValue(),()->"Native script failed: "+file+"; inspect client result");
        } finally {
            if(process.isAlive())process.destroyForcibly();
            System.out.println("MIG005 mysql-client script="+file+" output="+Files.readString(output));Files.delete(output);
        }
    }
    List<String> scripts() throws Exception {
        try(var paths=Files.list(root.resolve("docs/dev-ops/mysql/sql"))){return paths.filter(p->p.toString().endsWith(".sql")).map(p->p.getFileName().toString()).sorted().toList();}
    }
    void dockerScripts() throws Exception {for(String name:scripts())nativeScript(name);}
    void assertComplete() {
        Set<String> actual=tables();var missing=new TreeSet<>(allowed);missing.removeAll(actual);
        System.out.println("MIG005 tables="+actual.size()+" missing="+missing);assertEquals(allowed,actual,"All declared tables, including every active table, must exist");
        for(String table:actual)assertEquals("InnoDB",jdbc.queryForObject("SELECT engine FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name=?",String.class,table));
    }
    Set<String> tables(){return new TreeSet<>(jdbc.queryForList("SELECT table_name FROM information_schema.tables WHERE table_schema=DATABASE()",String.class));}
    Map<String,Object> snapshot() {
        var result=new TreeMap<String,Object>();
        result.put("columns",jdbc.queryForList("SELECT table_name,column_name,ordinal_position,column_type,is_nullable,column_default,extra,generation_expression,column_comment FROM information_schema.columns WHERE table_schema=DATABASE() ORDER BY table_name,ordinal_position"));
        result.put("indexes",jdbc.queryForList("SELECT table_name,index_name,non_unique,seq_in_index,column_name,sub_part,collation,index_type FROM information_schema.statistics WHERE table_schema=DATABASE() ORDER BY table_name,index_name,seq_in_index"));
        result.put("tables",jdbc.queryForList("SELECT table_name,engine,table_collation FROM information_schema.tables WHERE table_schema=DATABASE() ORDER BY table_name"));
        return result;
    }
    Map<String,Object> evidence(String label) throws Exception {
        var result=snapshot();var creates=new TreeMap<String,String>();
        for(String table:tables())creates.put(table,jdbc.queryForMap("SHOW CREATE TABLE `"+table+"`").get("Create Table").toString());
        Path directory=Path.of(System.getenv("MIG005_EVIDENCE_DIR"));Files.createDirectories(directory);
        var json=new ObjectMapper().writerWithDefaultPrettyPrinter();
        Files.writeString(directory.resolve(label+"-metadata.json"),json.writeValueAsString(result));
        Files.writeString(directory.resolve(label+"-show-create.json"),json.writeValueAsString(creates));
        return result;
    }
    void seed() {jdbc.update("INSERT INTO edi_message(message_no,partner_code,direction,as2_message_id,payload_path,payload_sha256,status,mdn_status) VALUES('MIG005-SEED','MIG005','INBOUND','MIG005-MESSAGE-ID','frozen/immutable.x12',REPEAT('a',64),'PARSED','NONE')");}
    Map<String,Object> seedRow(){return jdbc.queryForMap("SELECT * FROM edi_message WHERE message_no='MIG005-SEED'");}
    @AfterEach void cleanup() {
        if(jdbc==null)return;
        for(String table:tables()) {
            assertTrue(allowed!=null&&allowed.contains(table));
            assertEquals(owner,jdbc.queryForObject("SELECT table_comment FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name=?",String.class,table),"Refuse to drop another owner's table");
            jdbc.execute("DROP TABLE `"+table+"`");
        }
        for(var routine:jdbc.queryForList("SELECT routine_name,routine_comment FROM information_schema.routines WHERE routine_schema=DATABASE()")) {
            assertEquals("edi_initialize_x12_indexes",routine.get("ROUTINE_NAME"));assertEquals(owner,routine.get("ROUTINE_COMMENT"));jdbc.execute("DROP PROCEDURE edi_initialize_x12_indexes");
        }
        assertEmptySchema();System.out.println("MIG005 ownership cleanup PASS owner="+owner+" schema objects=0");
    }
    @Test void dockerMountedScriptsCreateCompleteSchema() throws Exception {dockerScripts();assertComplete();}
    @Test void disabledApplicationInitializationUsesCompleteManualBaseline() throws Exception {
        dockerScripts();var before=snapshot();app(false);assertEquals(before,snapshot());assertComplete();
        for(String table:allowed)jdbc.queryForList("SELECT * FROM `"+table+"` LIMIT 0");
    }
    @Test void applicationAloneCreatesAddonTablesButNotLegacyBase() {
        // 守卫值跟随 schema 演进（P2 增量加入表后 72→74）；核心基线表必须仍由 SQL 脚本建。
        app(true);assertEquals(74,tables().size());assertTrue(tables().containsAll(MISSING));assertFalse(tables().contains("edi_partner"));
    }
    @Test void manualAndApplicationDefinitionsProduceIdenticalSchema() throws Exception {
        dockerScripts();assertComplete();var docker=evidence("docker-scripts");cleanup();
        // Explicit controlled manual order, independently checked against all mounted SQL files.
        var manualFiles=List.of("ai_edi.sql","order850.sql","order850_concurrency.sql","order850_inflight_idempotency.sql","x12_ack.sql","order855.sql","order856.sql",
                "workflow.sql","workflow-mapping.sql","workflow-webhook.sql","workflow-port-log.sql","activity-evidence.sql","inventory846.sql","governance.sql","ops-foundation.sql",
                "as2-async-mdn.sql","invoice810.sql","inventory846-imap.sql","reconcile.sql","p1-platform.sql","p2-observability.sql","p2-ai.sql");
        assertEquals(new TreeSet<>(scripts()),new TreeSet<>(manualFiles));
        for(String name:manualFiles)nativeScript(name);
        assertComplete();assertEquals(docker,evidence("manual"));cleanup();
        nativeScript("ai_edi.sql");app(true);assertComplete();assertEquals(docker,evidence("application-with-base"));
        System.out.println("MIG005 canonical columns/indexes/engines/collations MATCH Docker scripts versus manual versus application with base");
    }
    @Test void existingManualBaselineUpgradePreservesFrozenMessageAndIdentity() throws Exception {
        for(String name:scripts())if(!Set.of("activity-evidence.sql","inventory846.sql").contains(name))nativeScript(name);
        // 升级场景：本用例刻意跳过 activity-evidence/inventory846 两个脚本。
        // activity-evidence 的 3 张表已并入 order850.sql，故只缺 inventory846 的 4 张：66-4=62。
        assertEquals(allowed.size()-4,tables().size());seed();var before=seedRow();dockerScripts();assertComplete();assertEquals(before,seedRow());
        assertThrows(DuplicateKeyException.class,()->jdbc.update("INSERT INTO edi_message(message_no,partner_code,direction,as2_message_id,status) VALUES('MIG005-SECOND','MIG005','INBOUND','MIG005-MESSAGE-ID','PARSED')"));
    }
    @Test void repeatedBothInitializersAreNoOpForSchemaAndExistingRow() throws Exception {
        dockerScripts();assertComplete();seed();var row=seedRow();var first=snapshot();dockerScripts();app(true);dockerScripts();app(true);
        assertEquals(first,snapshot());assertEquals(row,seedRow());
    }
    @Test void interruptedManualInitializationResumesWithoutDroppingData() throws Exception {
        nativeScript("ai_edi.sql");seed();var row=seedRow();
        assertThrows(DataAccessException.class,()->jdbc.execute("CREATE TABLE mig005_invalid ("));
        assertEquals(20,tables().size());dockerScripts();assertComplete();assertEquals(row,seedRow());
    }
    @Test void interruptedApplicationInitializerResumesItsCommittedDdl() {
        failTable="edi_as2_event_index";assertThrows(IllegalStateException.class,()->app(true));
        // 中断点以 /db/order850.sql 内的表顺序为准：edi_as2_event_index 为第 11 张，中断前已建 10 张。
        assertEquals(10,tables().size());app(true);assertEquals(74,tables().size());assertTrue(tables().containsAll(MISSING));
    }
}
