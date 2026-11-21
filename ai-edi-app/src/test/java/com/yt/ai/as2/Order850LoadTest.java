package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import com.yt.ai.types.enums.EdiEnum;
import java.lang.management.ManagementFactory;
import java.net.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Reproducible local-only smoke benchmark. H2 measurements are not MySQL production capacity claims. */
@EnabledIfSystemProperty(named="edi.load-tests",matches="true")
class Order850LoadTest {
    @TempDir Path directory;
    @Test void twoWorkersAgainstLocalOmsMeasureThroughputQueueAndHeap()throws Exception {
        int total=Integer.getInteger("edi.load.jobs",256);var json=new ObjectMapper();var ds=new DriverManagerDataSource("jdbc:h2:mem:load_"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");var db=PersistenceTestSupport.orderDatabase(ds,json);
        var partners=mock(PartnerConfigurationService.class);var registered=new ArrayList<PartnerEntity>();for(int i=0;i<4;i++){var p=PartnerEntity.builder().partnerCode("BENCH"+i).status(EdiEnum.PartnerStatus.ENABLED).mode(EdiEnum.PartnerMode.LIVE).usageIndicator("T").build();registered.add(p);when(partners.get(p.getPartnerCode())).thenReturn(p);}when(partners.list()).thenReturn(registered);
        var perPartner=new ConcurrentHashMap<String,AtomicInteger>();var maxPartner=new AtomicInteger();var active=new AtomicInteger();var maxActive=new AtomicInteger();var calls=new AtomicInteger();var keys=ConcurrentHashMap.<String>newKeySet();var latencies=new CopyOnWriteArrayList<Long>();
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);var serverWorkers=Executors.newFixedThreadPool(8);server.setExecutor(serverWorkers);
        server.createContext("/oms",exchange->{try{String partner=exchange.getRequestHeaders().getFirst("X-Benchmark-Partner");int partnerActive=perPartner.computeIfAbsent(partner,k->new AtomicInteger()).incrementAndGet();maxPartner.accumulateAndGet(partnerActive,Math::max);int current=active.incrementAndGet();maxActive.accumulateAndGet(current,Math::max);calls.incrementAndGet();assertTrue(keys.add(exchange.getRequestHeaders().getFirst("Idempotency-Key")));exchange.getRequestBody().readAllBytes();Thread.sleep(10);byte[] body="{\"success\":true,\"errCode\":\"0\"}".getBytes();exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);}catch(Exception e){throw new RuntimeException(e);}finally{active.decrementAndGet();perPartner.get(exchange.getRequestHeaders().getFirst("X-Benchmark-Partner")).decrementAndGet();exchange.close();}});server.start();
        var gateway=new OrderHttpGateway(json);String local="http://127.0.0.1:"+server.getAddress().getPort()+"/oms";
        Order850Runtime.Transport transport=(config,body,key)->{
            var node=new Order850Runtime.HttpNode(true,true,local,"POST","OBJECT","NONE",null,null,null,Map.of("X-Benchmark-Partner",config.distributorId()),5000,"JSON_FIELDS");
            long start=System.nanoTime();
            try{return gateway.postHttp(node,null,body,key);}
            finally{latencies.add(TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start));}
        };
        var aWorkers=new Order850Workers(8,2,16,120000);var bWorkers=new Order850Workers(8,2,16,120000);var a=new Order850Runtime(partners,json,directory.toString(),"local-benchmark-password",transport,db,aWorkers,PersistenceTestSupport.mappings(ds,json));var b=new Order850Runtime(partners,json,directory.toString(),"local-benchmark-password",transport,PersistenceTestSupport.orderDatabase(ds,json),bWorkers,PersistenceTestSupport.mappings(ds,json));
        try {
            for(var p:registered)a.configure(p.getPartnerCode(),new Order850Runtime.Configuration(true,"https://benchmark.invalid/order/sync",p.getPartnerCode(),"SUP","US","STANDARD","",false,"dummy-benchmark-token",false,true));
            for(int i=0;i<total;i++){String code=registered.get(i%4).getPartnerCode();String id=As2FileStore.hash(("bench-"+i).getBytes());var body=json.readTree("{\"yt_order\":{\"order_id\":\"B"+i+"\",\"order_date\":\"2026-10-02\",\"yt_distributor_info\":{},\"yt_order_detail\":{\"quantity\":\"1\",\"unit_price\":\"1.00\"}}}");db.insertJob(new Order850Runtime.Job(id,"source-"+i,code,"B"+i,"T",id,body,"READY","load test",Instant.now().toString()));}
            long started=System.nanoTime(),heapStart=heap(),heapPeak=heapStart,maxQueue=0,maxBacklog=total;long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(40);
            while(db.jobs(null,"SYNCED",null,1,1).total()<total&&System.nanoTime()<deadline){a.poll();b.poll();maxQueue=Math.max(maxQueue,((Number)aWorkers.metrics().get("workerQueue")).longValue()+((Number)bWorkers.metrics().get("workerQueue")).longValue());heapPeak=Math.max(heapPeak,heap());Thread.sleep(20);}
            a.awaitIdle();b.awaitIdle();double seconds=(System.nanoTime()-started)/1e9;
            assertEquals(total,db.jobs(null,"SYNCED",null,1,1).total());assertEquals(total,calls.get());assertTrue(maxActive.get()<=8);assertTrue(maxPartner.get()<=2);assertTrue(maxQueue<=32);
            var sorted=latencies.stream().sorted().toList();String result=String.format(Locale.ROOT,"{\"jobs\":%d,\"seconds\":%.3f,\"throughputJobsPerSecond\":%.2f,\"httpP95Ms\":%d,\"maxConcurrentHttp\":%d,\"maxPartnerHttp\":%d,\"maxWorkerQueue\":%d,\"initialDbBacklog\":%d,\"finalDbBacklog\":0,\"heapStartMiB\":%.2f,\"heapPeakMiB\":%.2f}",total,seconds,total/seconds,sorted.get((int)Math.ceil(sorted.size()*.95)-1),maxActive.get(),maxPartner.get(),maxQueue,maxBacklog,heapStart/1048576.0,heapPeak/1048576.0);
            var metrics=json.readTree(result);
            var report=(ObjectNode)metrics;
            report.put("httpRequests",calls.get());report.put("httpQps",Math.round(calls.get()/seconds*100.0)/100.0);
            report.put("httpP50Ms",sorted.get((int)Math.ceil(sorted.size()*.50)-1));
            report.put("httpP99Ms",sorted.get((int)Math.ceil(sorted.size()*.99)-1));
            report.put("httpAverageMs",Math.round(sorted.stream().mapToLong(Long::longValue).average().orElse(0)*100.0)/100.0);
            report.put("successfulJobs",total);report.put("duplicateRequests",calls.get()-keys.size());
            report.put("logicalProcessors",Runtime.getRuntime().availableProcessors());
            report.put("javaVersion",System.getProperty("java.version"));report.put("architecture",System.getProperty("os.arch"));
            report.put("scope","two directly constructed worker facades; H2; actual OrderHttpGateway; loopback mock OMS; one order per HTTP request; 10ms server delay; does not validate multi-instance management deployment");
            result=json.writerWithDefaultPrettyPrinter().writeValueAsString(report);
            Files.createDirectories(Path.of("target/performance"));Files.writeString(Path.of("target/performance/order850-load.json"),result);System.out.println("ORDER850_BENCHMARK "+result);
        }finally{aWorkers.close();bWorkers.close();server.stop(0);serverWorkers.shutdownNow();}
    }
    static long heap(){return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();}
}
