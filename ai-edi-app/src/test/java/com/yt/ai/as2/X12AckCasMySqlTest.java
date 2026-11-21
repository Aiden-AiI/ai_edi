package com.yt.ai.as2;

import com.yt.ai.infrastructure.dao.X12ProtocolMapper;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.dao.DataAccessException;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/** Opt-in CAS integration tests. Never falls back to H2 or accepts a remote/shared schema. */
@EnabledIfEnvironmentVariable(named = "SQL003_MYSQL_URL", matches = ".+")
class X12AckCasMySqlTest {
    JdbcTemplate jdbc;
    X12ProtocolMapper mapper;
    boolean created;
    DriverManagerDataSource source;
    final String ownership = "SQL003_" + UUID.randomUUID();

    @BeforeEach void isolatedMySql8() throws Exception {
        String url = System.getenv("SQL003_MYSQL_URL");
        assertTrue(url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]{1,5}/sql003_test_[a-z0-9_]+"),
                "Use a dedicated empty loopback schema sql003_test_*; URL options/remote hosts are rejected");
        assertEquals("true", System.getenv("SQL003_MYSQL_ISOLATED"), "Explicit isolated test environment opt-in required");
        source = new DriverManagerDataSource(url, System.getenv("SQL003_MYSQL_USER"), System.getenv("SQL003_MYSQL_PASSWORD"));
        try (var connection = source.getConnection()) {
            assertEquals("MySQL", connection.getMetaData().getDatabaseProductName());
            assertEquals(8, connection.getMetaData().getDatabaseMajorVersion());
            assertTrue(connection.getMetaData().getDatabaseProductVersion().matches("8\\.0\\.32(?:[-+].*)?"),
                    "SQL-003 acceptance requires MySQL 8.0.32");
            assertTrue(connection.getAutoCommit(), "Production Mapper uses independent autocommit connections");
        }
        jdbc = new JdbcTemplate(source);
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()", Integer.class),
                "Refusing to modify a nonempty schema");
        try (var resource = getClass().getResourceAsStream("/db/order850.sql")) {
            assertNotNull(resource);
            String ddl = Arrays.stream(new String(resource.readAllBytes(), StandardCharsets.UTF_8).split(";"))
                    .map(String::trim).filter(sql -> sql.startsWith("CREATE TABLE IF NOT EXISTS edi_x12_ack_expected ("))
                    .findFirst().orElseThrow();
            // Fail if another actor created this table after the empty-schema check.
            // Never claim ownership of an existing table through IF NOT EXISTS.
            jdbc.execute(ddl.replaceFirst("CREATE TABLE IF NOT EXISTS", "CREATE TABLE")
                    + " ENGINE=InnoDB COMMENT='" + ownership + "'");
            created = true;
        }
        assertEquals("InnoDB", jdbc.queryForObject("SELECT engine FROM information_schema.tables "
                + "WHERE table_schema=DATABASE() AND table_name='edi_x12_ack_expected'", String.class));
        mapper = new X12ProtocolMapper(source);
        mapper.registerExpected("expected", "TEST", "event", "PO", "1", "T", "pending", 0, 1,
                "[{\"type\":\"850\",\"control\":\"1\"}]", true);
    }

    @AfterEach void removeOnlyOwnedTestTable() {
        if (created) {
            assertEquals(ownership, jdbc.queryForObject("SELECT table_comment FROM information_schema.tables "
                    + "WHERE table_schema=DATABASE() AND table_name='edi_x12_ack_expected'", String.class),
                    "Refusing to drop a table without this test's ownership marker");
            jdbc.execute("DROP TABLE edi_x12_ack_expected");
        }
    }

    String status() { return jdbc.queryForObject("SELECT status FROM edi_x12_ack_expected WHERE id='expected'", String.class); }
    String detail() { return jdbc.queryForObject("SELECT detail FROM edi_x12_ack_expected WHERE id='expected'", String.class); }

    @Test void firstLegalAckAndReplayHaveOneThenZeroAffectedRows() {
        assertEquals(1, mapper.acknowledge("expected", "ACK_RECEIVED", "AK9=A; source=first", 2));
        assertEquals(0, mapper.acknowledge("expected", "ACK_RECEIVED", "AK9=A; source=replay", 3));
        var committed = mapper.forEvents(List.of("event")).get(0);
        assertEquals("ACK_RECEIVED", committed.status());
        assertEquals("AK9=A; source=first", committed.detail());
    }

    @Test void sequentialContradictoryAckCannotOverwriteConfirmation() {
        assertEquals(1, mapper.acknowledge("expected", "ACK_RECEIVED", "AK9=A", 2));
        assertEquals(0, mapper.acknowledge("expected", "ACK_REJECTED", "AK9=R", 3));
        assertEquals("ACK_RECEIVED", status());
        assertEquals("AK9=A", detail());
    }

    @Test void contradictoryConnectionsReadPendingButOnlyOneCasWins() throws Exception {
        var barrier = new CyclicBarrier(2);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var accept = executor.submit(() -> competingAck("ACK_RECEIVED", "AK9=A", barrier));
            var reject = executor.submit(() -> competingAck("ACK_REJECTED", "AK9=R", barrier));
            List<Integer> affected = List.of(accept.get(15, TimeUnit.SECONDS), reject.get(15, TimeUnit.SECONDS));
            assertEquals(1, affected.stream().filter(n -> n == 1).count());
            assertEquals(1, affected.stream().filter(n -> n == 0).count());
            assertTrue(Set.of("ACK_RECEIVED", "ACK_REJECTED").contains(status()));
        } finally {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    int competingAck(String result, String evidence, CyclicBarrier barrier) throws Exception {
        assertEquals("WAITING_997", mapper.forEvents(List.of("event")).get(0).status());
        barrier.await(5, TimeUnit.SECONDS);
        int affected = mapper.acknowledge("expected", result, evidence, 2);
        var committed = mapper.forEvents(List.of("event")).get(0);
        assertTrue(Set.of("ACK_RECEIVED", "ACK_REJECTED").contains(committed.status()));
        if (affected == 1) assertEquals(result, committed.status());
        else assertNotEquals(result, committed.status());
        return affected;
    }

    @Test void timedOutRowAcceptsLateConfirmation() {
        jdbc.update("UPDATE edi_x12_ack_expected SET status='ACK_TIMEOUT' WHERE id='expected'");
        assertEquals(1, mapper.acknowledge("expected", "ACK_RECEIVED", "AK9=A", 2));
        assertEquals("ACK_RECEIVED", status());
    }

    @Test void missingRowHasZeroAffectedRowsAndNoCommittedReceipt() {
        jdbc.update("DELETE FROM edi_x12_ack_expected WHERE id='expected'");
        assertEquals(0, mapper.acknowledge("expected", "ACK_RECEIVED", "AK9=A", 2));
        assertTrue(mapper.forEvents(List.of("event")).isEmpty());
    }

    @Test void heldInnoDbLockWaitsThenCommitPreventsContradictoryCas() throws Exception {
        verifyHeldLockResolution(true);
    }

    @Test void heldInnoDbLockWaitsThenRollbackAllowsCompetingCas() throws Exception {
        verifyHeldLockResolution(false);
    }

    void verifyHeldLockResolution(boolean commit) throws Exception {
        try (var holder = source.getConnection(); var contender = source.getConnection()) {
            holder.setAutoCommit(false);
            contender.setAutoCommit(false);
            var holderJdbc = new JdbcTemplate(new SingleConnectionDataSource(holder, true));
            var contenderJdbc = new JdbcTemplate(new SingleConnectionDataSource(contender, true));
            var holderMapper = new X12ProtocolMapper(new SingleConnectionDataSource(holder, true));
            var contenderMapper = new X12ProtocolMapper(new SingleConnectionDataSource(contender, true));
            long holderId = holderJdbc.queryForObject("SELECT CONNECTION_ID()", Long.class);
            long contenderId = contenderJdbc.queryForObject("SELECT CONNECTION_ID()", Long.class);
            assertNotEquals(holderId, contenderId, "Lock competition requires distinct physical connections");
            contenderJdbc.execute("SET SESSION innodb_lock_wait_timeout=1");
            assertEquals(1, holderMapper.acknowledge("expected", "ACK_RECEIVED", "AK9=A; source=holder", 2));
            assertEquals("WAITING_997", status(), "Uncommitted result must not be visible on another connection");
            long started = System.nanoTime();
            DataAccessException timeout = assertThrows(DataAccessException.class,
                    () -> contenderMapper.acknowledge("expected", "ACK_REJECTED", "AK9=R; source=contender", 3));
            SQLException cause = assertInstanceOf(SQLException.class, timeout.getMostSpecificCause());
            assertEquals(1205, cause.getErrorCode(), "Expect real InnoDB lock wait timeout, not another database error");
            // Connector/J maps server error 1205 to SQL_STATE_ROLLBACK_SERIALIZATION_FAILURE.
            assertEquals("40001", cause.getSQLState());
            long waitMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            // A lock timeout rolls back the statement; explicitly end the transaction before retry.
            contender.rollback();
            if (commit) holder.commit(); else holder.rollback();
            int affected = contenderMapper.acknowledge("expected", "ACK_REJECTED", "AK9=R; source=contender", 3);
            assertEquals(commit ? 0 : 1, affected);
            contender.commit();
            assertEquals(commit ? "ACK_RECEIVED" : "ACK_REJECTED", status());
            assertEquals(commit ? "AK9=A; source=holder" : "AK9=R; source=contender", detail());
            System.out.printf("SQL003 LOCK VERIFIED: holderConnection=%d contenderConnection=%d timeoutCode=1205 sqlState=40001 waitMillis=%d holderResolution=%s retryAffected=%d persistedStatus=%s%n",
                    holderId, contenderId, waitMillis, commit ? "COMMIT" : "ROLLBACK", affected, status());
        }
    }
}
