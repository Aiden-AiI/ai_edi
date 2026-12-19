package com.yt.ai.archive;

import com.yt.ai.domain.archive.adapter.repository.IArchiveRepository;
import com.yt.ai.types.observability.TechnicalFailure;
import jakarta.annotation.PreDestroy;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** Independent bounded archival worker; no partner IO and no NAS reads. */
@Service
public class ArchiveService implements com.yt.ai.config.GracefulExecutors.Participant {
    private final IArchiveRepository repository;
    private final ThreadPoolExecutor worker=new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(1),new ThreadPoolExecutor.AbortPolicy());
    public ArchiveService(IArchiveRepository repository){this.repository=repository;}
    public IArchiveRepository.Status status(){return repository.status(System.currentTimeMillis());}
    public IArchiveRepository.Policy save(IArchiveRepository.Policy policy){return repository.save(policy);}
    public List<IArchiveRepository.Preview> preview(int limit){var policy=status().policy();return repository.preview(Math.max(0,System.currentTimeMillis()-policy.previewDays()*86400000L),limit);}
    public synchronized IArchiveRepository.Status request(boolean manual){
        if(worker.getActiveCount()!=0||!worker.getQueue().isEmpty()){if(manual)throw new ResponseStatusException(HttpStatus.CONFLICT,"归档任务正在执行，请稍后刷新");return status();}
        String owner=UUID.randomUUID().toString();long now=System.currentTimeMillis();
        if(!repository.claim(owner,now,manual)){if(manual)throw new ResponseStatusException(HttpStatus.CONFLICT,"归档任务正在执行，请稍后刷新");return status();}
        try{worker.execute(()->run(owner));}
        catch(RejectedExecutionException stopped){repository.finish(owner,System.currentTimeMillis(),new IArchiveRepository.Batch(0,0,0,0),"归档线程已停止，请重启后重试");throw stopped;}
        return status();
    }
    private void run(String owner){
        var result=new IArchiveRepository.Batch(0,0,0,0);String error="";
        try{result=repository.archive(owner,System.currentTimeMillis());}
        catch(Exception failure){error="归档批次失败；已提交记录保留，未提交记录未移动，请核对服务日志";LoggerFactory.getLogger(getClass()).warn("EDI_FAILURE stage=archive evidence={}",TechnicalFailure.capture(failure));}
        finally{try{repository.finish(owner,System.currentTimeMillis(),result,error);}catch(Exception failure){LoggerFactory.getLogger(getClass()).warn("EDI_FAILURE stage=archive-finish evidence={}",TechnicalFailure.capture(failure));}}
    }
    @Scheduled(initialDelay=10000,fixedDelay=10000) public void scheduled(){try{request(false);}catch(Exception failure){LoggerFactory.getLogger(getClass()).warn("EDI_FAILURE stage=archive-schedule evidence={}",TechnicalFailure.capture(failure));}}
    @Override public java.util.List<com.yt.ai.config.GracefulExecutors.Pool> managedExecutors(){return java.util.List.of(com.yt.ai.config.GracefulExecutors.primary("archive-worker", worker));}
    @PreDestroy public void close(){com.yt.ai.config.GracefulExecutors.shutdown(worker, "archive-worker", 10);}
}
