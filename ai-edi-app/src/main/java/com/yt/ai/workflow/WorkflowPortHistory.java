package com.yt.ai.workflow;

import com.yt.ai.as2.As2TraceService;
import com.yt.ai.as2.Order850Runtime;
import com.yt.ai.domain.order.adapter.repository.IOrder850Repository;
import com.yt.ai.domain.order855.adapter.repository.IOrder855Repository;
import com.yt.ai.domain.order856.adapter.repository.IOrder856Repository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import jakarta.annotation.PreDestroy;

/** Lazy bounded background projection of original archives. No historical transformation or sending. */
@Slf4j
@Service
public class WorkflowPortHistory implements com.yt.ai.config.GracefulExecutors.Participant {
    public record State(boolean importing,String error) {}
    private final WorkflowPortArchive archive;
    private final IOrder850Repository orders;
    private final IOrder855Repository confirmations;
    private final IOrder856Repository shipments;
    private final Order850Runtime runtime;
    private final As2TraceService traces;
    private final ThreadPoolExecutor worker=new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(32),new ThreadPoolExecutor.AbortPolicy());
    private final Set<String> completed=ConcurrentHashMap.newKeySet();
    private final Map<String,State> states=new ConcurrentHashMap<>();
    private final Map<String,Long> refreshed=new ConcurrentHashMap<>();
    public WorkflowPortHistory(WorkflowPortArchive archive,IOrder850Repository orders,IOrder855Repository confirmations,IOrder856Repository shipments,Order850Runtime runtime,As2TraceService traces) {
        this.archive=archive;this.orders=orders;this.confirmations=confirmations;this.shipments=shipments;this.runtime=runtime;this.traces=traces;
    }
    public synchronized State request(String partner,String workflow) {
        String key=partner+"/"+workflow;
        var old=states.getOrDefault(key,new State(false,""));
        if(completed.contains(key) || old.importing() || System.currentTimeMillis()-refreshed.getOrDefault(key,0L)<30000) return old;
        if(archive.historyComplete(partner,workflow)){completed.add(key);return old;}
        states.put(key,new State(true,""));
        try { worker.execute(()->{
            try { project(partner,workflow); archive.historyComplete(partner,workflow,true); completed.add(key); states.put(key,new State(false,"")); }
            catch(Exception e) { states.put(key,new State(false,"部分历史存档读取失败，请刷新或检查服务日志")); log.warn("PORT_HISTORY_IMPORT_FAILED partner={} workflow={} error={}",partner,workflow,e.getClass().getSimpleName()); }
            finally { refreshed.put(key,System.currentTimeMillis()); }
        }); } catch(RejectedExecutionException e) { states.put(key,new State(false,"历史索引任务繁忙，请稍后刷新")); }
        return states.get(key);
    }
    private void project(String partner,String workflow) throws Exception {
        if(workflow.equals("850")) {
            for(int page=1;!Thread.currentThread().isInterrupted();page++) {
                var sources=orders.sources(partner,page,100);
                for(var summary:sources.items()) {
                    var source=orders.source(summary.id());
                    if(source==null || !partner.equals(source.partnerCode()))continue;
                    exchange(partner,workflow,source.id(),source.id());
                    var related=orders.related(source.id());
                    boolean read=false;
                    for(var job:related) {
                        var trace=runtime.orderTrace(partner,job.id());
                        long time=time(source.timestamp());
                        if(!read) {
                            read=true;
                            archive.historical(partner,workflow,"X12","INPUT",source.id(),source.messageId(),"x12","X12",source.status(),time,trace.rawX12(),"历史接收原文");
                            archive.historical(partner,workflow,"X12","OUTPUT",source.id(),source.messageId(),"xml","XML",source.status(),time,source.xml(),"历史解析XML存档");
                            if(trace.mapping()!=null) archive.historical(partner,workflow,"MAP","INPUT",source.id(),source.messageId(),"source","XML",source.status(),time,trace.mapping().sourceXml(),"历史MAP输入存档；包含执行时的上下文字段");
                        }
                        archive.historical(partner,workflow,"MAP","OUTPUT",source.id(),job.orderId(),job.id(),"JSON","SUCCESS",time,job.body().toString(),"历史已保存的订单JSON；未重新执行映射");
                        for(var attempt:trace.attempts()) {
                            var request=trace.requests().get(attempt.id());
                            var response=trace.responses().get(attempt.id());
                            if(request!=null) archive.historical(partner,workflow,"REST","INPUT",attempt.id(),job.orderId(),"request","JSON",attempt.status(),time(request.timestamp()),request.body().toString(),"实际HTTP请求体；批量请求按发送尝试展示");
                            if(response!=null) archive.historical(partner,workflow,"REST","OUTPUT",attempt.id(),job.orderId(),"response","HTTP",attempt.status(),time(response.timestamp()),response.body(),response.error()!=null?response.error():"HTTP "+response.httpStatus()+(response.truncated()?"；响应已截断":"；敏感凭据已脱敏"));
                        }
                    }
                    if(related.isEmpty() && source.xml()!=null) archive.historical(partner,workflow,"X12","OUTPUT",source.id(),source.messageId(),"xml","XML",source.status(),time(source.timestamp()),source.xml(),"历史解析XML存档");
                }
                if((long)page*100>=sources.total())break;
            }
        } else if(workflow.equals("855")||workflow.equals("856")) {
            for(int page=1;!Thread.currentThread().isInterrupted();page++) {
                long total;
                if(workflow.equals("855")) {
                    var result=confirmations.page(partner,page,100);total=result.total();
                    for(var job:result.items()) {
                        outbound(partner,workflow,job.id(),job.purchaseOrder(),job.json(),job.x12(),job.createdAt());
                        var attempts=confirmations.attempts(partner,job.id());
                        if(job.eventId()!=null)exchange(partner,workflow,job.eventId(),job.id());
                        for(var attempt:attempts)if(attempt.eventId()!=null)exchange(partner,workflow,attempt.eventId(),job.id());
                    }
                } else {
                    var result=shipments.page(partner,page,100);total=result.total();
                    for(var job:result.items()) {
                        outbound(partner,workflow,job.id(),job.purchaseOrder(),job.json(),job.x12(),job.createdAt());
                        if(job.eventId()!=null)exchange(partner,workflow,job.eventId(),job.id());
                        for(var attempt:shipments.attempts(partner,job.id()))if(attempt.eventId()!=null)exchange(partner,workflow,attempt.eventId(),job.id());
                    }
                }
                if((long)page*100>=total)break;
            }
        }
    }
    private void outbound(String partner,String workflow,String id,String reference,String json,String x12,long time) {
        archive.historical(partner,workflow,"WEBHOOK","INPUT",id,reference,"request","JSON","ACCEPTED",time,json,"历史已接收业务JSON存档（标准化后）；原始HTTP响应未保存");
        archive.historical(partner,workflow,"MAP","INPUT",id,reference,"request","JSON","SUCCESS",time,json,"历史MAP输入JSON存档");
        archive.historical(partner,workflow,"MAP","OUTPUT",id,reference,"missing","XML","NOT_ARCHIVED",time,null,"历史MAP输出未保存，不能使用当前映射配置重建原文");
        archive.historical(partner,workflow,"X12","INPUT",id,reference,"missing","XML","NOT_ARCHIVED",time,null,"历史X12输入中间模型未保存");
        archive.historical(partner,workflow,"X12","OUTPUT",id,reference,"result","X12","GENERATED",time,x12,"冻结X12生成存档；是否发送及收到MDN/997请查看AS2通信记录");
    }
    private void exchange(String partner,String workflow,String eventId,String businessExecution) throws Exception {
        try {
            for(var entry:traces.trace(partner,eventId).entries()) {
                if(entry.direction().equals("SYSTEM") || entry.status().equals("SENDING") || entry.status().equals("GENERATED"))continue;
                archive.linkExecutions(partner,workflow,entry.eventId(),businessExecution);
                String side=entry.direction().equals("IN")?"INPUT":"OUTPUT";
                String format=entry.type().equals("MDN")?"MDN":"X12";
                String reference=Objects.toString(entry.messageId(),entry.type());
                String detail=entry.type()+" · "+entry.detail()+"；历史节点编号未保存，按工作流端口归档";
                if(entry.rawAvailable()) {
                    var raw=traces.raw(partner,eventId,entry.id());
                    archive.historicalBytes(partner,workflow,"AS2",side,entry.eventId(),reference,entry.id(),format,entry.status(),time(entry.timestamp()),Base64.getDecoder().decode(raw.base64()),detail);
                } else archive.historical(partner,workflow,"AS2",side,entry.eventId(),reference,entry.id(),format,entry.status(),time(entry.timestamp()),null,detail);
            }
        } catch(NoSuchElementException missing) { /* Deleted historical transport artifacts remain absent. */ }
    }
    private static long time(String value) { if(value==null)return 0;try{return Instant.parse(value).toEpochMilli();}catch(Exception e){return 0;} }
    @Override public java.util.List<com.yt.ai.config.GracefulExecutors.Pool> managedExecutors() { return java.util.List.of(com.yt.ai.config.GracefulExecutors.primary("workflow-port-history", worker)); }
    @PreDestroy public void shutdown() { com.yt.ai.config.GracefulExecutors.shutdown(worker, "workflow-port-history", 5); }
}
