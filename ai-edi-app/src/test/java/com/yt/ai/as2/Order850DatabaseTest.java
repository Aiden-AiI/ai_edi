package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class Order850DatabaseTest {
    final ObjectMapper json=new ObjectMapper();
    final DriverManagerDataSource ds=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
    final Order850Database db=PersistenceTestSupport.orderDatabase(ds,json);
    Order850Runtime.Job job(String id,String partner){return new Order850Runtime.Job(id,"source",partner,"ORDER-"+id,"T","hash",json.createObjectNode(),"READY","ready",Instant.now().toString());}
    @Test void onlyOneOfSixteenInstancesClaimsAndDuplicateJobCannotBeInserted()throws Exception {
        var j=job("j","P");assertTrue(db.insertJob(j));assertFalse(db.insertJob(j));var pool=Executors.newFixedThreadPool(16);var start=new CountDownLatch(1);var wins=new AtomicInteger();
        try{List<Future<?>> tasks=new ArrayList<>();for(int i=0;i<16;i++)tasks.add(pool.submit(()->{try{start.await();db.transaction(()->{db.claimJobs(List.of(j),UUID.randomUUID().toString(),120000);return null;});wins.incrementAndGet();}catch(Exception ignored){}}));start.countDown();for(var task:tasks)task.get();assertEquals(1,wins.get());assertEquals("DISPATCHING",db.job(j.id()).status());}finally{pool.shutdownNow();}
    }
    @Test void batchClaimRollsBackEveryJobIfOneIsAlreadyClaimed(){var a=job("a","P");var b=job("b","P");db.insertJob(a);db.insertJob(b);db.transaction(()->{db.claimJobs(List.of(b),"owner",120000);return null;});assertThrows(IllegalStateException.class,()->db.transaction(()->{db.claimJobs(List.of(a,b),"other",120000);return null;}));assertEquals("READY",db.job("a").status());}
    @Test void expiredDispatchIsFencedAndCannotRetryUntilReconciled(){var j=job("j","P");db.insertJob(j);db.transaction(()->{db.claimJobs(List.of(j),"old",120000);return null;});new JdbcTemplate(ds).update("UPDATE edi_850_job SET lease_until=0 WHERE id='j'");db.recover();assertEquals("UNCONFIRMED",db.job("j").status());db.finishJobs(List.of(j),"old","SYNCED","late reply");assertEquals("UNCONFIRMED",db.job("j").status());assertThrows(IllegalStateException.class,()->db.transaction(()->{db.claimJobs(List.of(j),"new",120000);return null;}));assertEquals("ERROR",db.resolve("P","j",false,"OMS checked: absent").status());db.transaction(()->{db.claimJobs(List.of(db.job("j")),"new",120000);return null;});assertThrows(IllegalStateException.class,()->db.resolve("P","j",true,"still executing"));}
    @Test void onlyOneDispatchingAttemptMayUseTheSameIdempotencyKey() {
        String id="a".repeat(64);
        var j=job(id,"P");
        db.insertJob(j);
        db.createAttempt("owner-1","P",List.of(j),id,"hash");
        var conflict=assertThrows(IllegalStateException.class,()->db.createAttempt("owner-2","P",List.of(j),id,"hash"));
        assertTrue(conflict.getMessage().contains("在途"));
        assertTrue(conflict.getCause() instanceof DuplicateKeyException);
        assertEquals(1,new JdbcTemplate(ds).queryForObject(
            "SELECT COUNT(*) FROM edi_850_attempt WHERE partner_code=? AND idempotency_key=? AND status='DISPATCHING'",Integer.class,"P",id));
        assertEquals(0,new JdbcTemplate(ds).queryForObject(
            "SELECT COUNT(*) FROM (SELECT 1 FROM edi_850_attempt WHERE status='DISPATCHING' GROUP BY partner_code,idempotency_key HAVING COUNT(*)>1)",Integer.class));
    }
    @Test void completedAttemptReleasesInflightKeyForManualReplay() {
        String id="b".repeat(64);
        var j=job(id,"P");
        db.insertJob(j);
        db.createAttempt("owner-1","P",List.of(j),id,"hash");
        db.finishAttempt("owner-1","ERROR","失败可再推");
        db.createAttempt("owner-2","P",List.of(j),id,"hash");
        db.finishAttempt("owner-2","SYNCED","补偿成功");
        assertEquals(2,db.attempts("P",id).size());
        assertEquals(0,new JdbcTemplate(ds).queryForObject(
            "SELECT COUNT(*) FROM edi_850_attempt WHERE status='DISPATCHING'",Integer.class));
    }
    @Test void restoreBatchResponseDecisionsDoesNotPromoteUnconfirmedJobs(){
        String id="a".repeat(64);
        var j=new Order850Runtime.Job(id,"source","P","ORDER-u","T","hash",json.createObjectNode(),"UNCONFIRMED","批量接口已受理；OMS异步处理结果未返回",Instant.now().toString());
        db.insertJob(j);db.createAttempt("batch","P",List.of(j),id,"hash");db.finishAttempt("batch","UNCONFIRMED","批量接口已受理；OMS异步处理结果未返回");
        db.restoreBatchResponseDecisions();db.restoreBatchResponseDecisions();
        assertEquals("UNCONFIRMED",db.job(id).status());
        assertEquals("UNCONFIRMED",db.attempts("P",id).get(0).status());
    }
    @Test void globalAndPartnerSlotsApplyAcrossDatabaseInstances(){var other=PersistenceTestSupport.orderDatabase(ds,json);assertTrue(db.acquireSlots("A","one",2,1,120000));assertFalse(other.acquireSlots("A","two",2,1,120000));assertTrue(other.acquireSlots("B","three",2,1,120000));assertFalse(db.acquireSlots("C","four",2,1,120000));db.releaseSlots("one");assertTrue(other.acquireSlots("C","four",2,1,120000));}
    @Test void backendPagesBeyondOneHundredAndFiltersCounts(){for(int i=0;i<125;i++){db.insertJob(job(String.format("%03d",i),i<120?"A":"B"));db.source(new Order850Runtime.Source("s"+i,i<120?"A":"B","message-"+i,"PARSED","parsed","large XML",Instant.now().toString()));}var first=db.jobs("A",null,null,1,50);var third=db.jobs("A",null,null,3,50);assertEquals(120,first.total());assertEquals(20,third.items().size());assertEquals(120,first.counts().get("READY"));assertTrue(Collections.disjoint(first.items().stream().map(Order850Runtime.Job::id).toList(),third.items().stream().map(Order850Runtime.Job::id).toList()));assertEquals(1,db.jobs("A",null,"ORDER-005",1,20).total());assertEquals(5,db.sources(null,7,20).items().size());assertNull(db.sources("A",1,10).items().get(0).xml());assertThrows(IllegalArgumentException.class,()->db.sources(null,0,20));}
    @Test void inboxCanRecoverWithoutReprocessingCompletedEntries(){db.enqueue("i","P","msg");assertTrue(db.claimInbox("i","old",120000));new JdbcTemplate(ds).update("UPDATE edi_850_inbox SET lease_until=0");db.recover();assertTrue(db.claimInbox("i","new",120000));assertThrows(IllegalStateException.class,()->db.finishInbox("i","old",false,"stale"));db.finishInbox("i","new",false,"done");db.enqueue("i","P","msg");assertTrue(db.inboxCandidates(10).isEmpty());}
    @Test void boundedWorkerQueueRejectsWithoutUnboundedGrowth()throws Exception {var workers=new Order850Workers(1,1,1,120000);var gate=new CountDownLatch(1);var active=new CountDownLatch(1);try{assertTrue(workers.submit(()->{active.countDown();try{gate.await();}catch(InterruptedException e){Thread.currentThread().interrupt();}}));active.await();assertTrue(workers.submit(()->{}));assertFalse(workers.submit(()->{}));assertEquals(1,workers.metrics().get("workerQueue"));}finally{gate.countDown();workers.close();}}
    @Test void finishBatchUpdatesJobsAndAttemptAtomicallyAndRecoverCleansOrphanDispatchingAttempt() {
        String id = "c".repeat(64);
        var j = job(id, "P");
        db.insertJob(j);
        db.transaction(() -> {
            db.claimJobs(List.of(j), "owner-atomic", 120000);
            db.createAttempt("owner-atomic", "P", List.of(j), id, "hash");
            return null;
        });
        db.finishBatch(List.of(j), "owner-atomic", "ERROR", "下游返回错误", "下游返回错误");
        assertEquals("ERROR", db.job(id).status());
        assertEquals("ERROR", db.attempts("P", id).get(0).status());

        // 模拟历史跨事务分裂留下的孤立 DISPATCHING attempt（job 已结束为 ERROR，attempt 仍滞留 DISPATCHING）
        db.createAttempt("owner-orphan", "P", List.of(j), id, "hash");
        assertThrows(IllegalStateException.class, () -> db.createAttempt("owner-next", "P", List.of(j), id, "hash"));
        db.recover();
        assertEquals(0, new JdbcTemplate(ds).queryForObject(
                "SELECT COUNT(*) FROM edi_850_attempt WHERE status='DISPATCHING'", Integer.class));
        // 回收后唯一索引释放，可正常发起下一次尝试
        db.createAttempt("owner-next", "P", List.of(j), id, "hash");
        db.finishAttempt("owner-next", "SYNCED", "重试成功");
    }
    @Test void ackSlotsAreIsolatedFromBusinessDispatchSlots() {
        assertTrue(db.acquireSlots("A", "biz-1", 1, 1, 120000));
        assertFalse(db.acquireSlots("A", "biz-2", 1, 1, 120000));
        // 业务槽位已打满时，997 ACK 独立槽位不受影响
        assertTrue(db.acquireAckSlots("A", "ack-1", 1, 1, 120000));
        assertFalse(db.acquireAckSlots("A", "ack-2", 1, 1, 120000));
        db.releaseSlots("ack-1");
        assertTrue(db.acquireAckSlots("A", "ack-2", 1, 1, 120000));
        // 释放 ACK 槽位不影响业务槽位占用
        assertFalse(db.acquireSlots("A", "biz-2", 1, 1, 120000));
        db.releaseSlots("biz-1");
        db.releaseSlots("ack-2");
    }
}
