package com.yt.ai.workflow;

import com.yt.ai.domain.inventory846.adapter.repository.IInventory846Repository;
import com.yt.ai.domain.workflow.adapter.repository.IWorkflowPortLogRepository;
import com.yt.ai.domain.workflow.adapter.repository.IWorkflowRepository;
import com.yt.ai.infrastructure.storage.Inventory846Files;
import com.yt.ai.infrastructure.storage.WorkflowPayloadFiles;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.Arrays;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** Capture at execution time, never rerun today's mappings to manufacture historical output. */
@Service
public class WorkflowPortArchive {
    public record Context(String partner,String workflow,String execution,String reference,int revision,Map<String,String> nodes) {}
    private Inventory846Files files;
    private IInventory846Repository inventory;
    @Autowired void attachFiles(Inventory846Files files,IInventory846Repository inventory){this.files=files;this.inventory=inventory;}
    private WorkflowPayloadFiles payloads;
    @Autowired void attachPayloads(WorkflowPayloadFiles value) { payloads=value; }
    private final IWorkflowPortLogRepository logs;
    private final IWorkflowRepository workflows;
    public WorkflowPortArchive(IWorkflowPortLogRepository logs,IWorkflowRepository workflows) { this.logs=logs;this.workflows=workflows; }
    public boolean historyComplete(String partner,String workflow){return logs.historyComplete(partner,workflow);}
    public void historyComplete(String partner,String workflow,boolean complete){logs.historyComplete(partner,workflow,complete);}
    public List<String> communicationWorkflows(String partner,String execution) { return logs.communicationWorkflows(partner,execution); }
    public void linkExecutions(String partner,String workflow,String execution,String related) {
        if(execution!=null && related!=null)logs.linkExecutions(partner,workflow,execution,related);
    }
    public Context context(String partner,String workflow,String execution,String reference) {
        var design=workflows.get(partner,workflow);
        var nodes=new HashMap<String,String>();
        if(design!=null && design.published()!=null) design.published().nodes().forEach(n->nodes.put(n.port(),n.id()));
        return new Context(partner,workflow,execution,Objects.toString(reference,""),design==null?0:design.revision(),Map.copyOf(nodes));
    }
    public void capture(Context c,String port,String side,String key,String format,String status,String body,String detail) {
        save(c.partner(),c.workflow(),c.nodes().getOrDefault(port,port),port,side,c.execution(),c.reference(),key,format,status,System.currentTimeMillis(),c.revision(),"LIVE",body,detail,null);
    }
    public void captureBytes(Context c,String port,String side,String key,String format,String status,byte[] bytes,String detail) {
        save(c.partner(),c.workflow(),c.nodes().getOrDefault(port,port),port,side,c.execution(),c.reference(),key,format,status,System.currentTimeMillis(),c.revision(),"LIVE",new String(bytes,format.equals("MDN")?StandardCharsets.ISO_8859_1:StandardCharsets.UTF_8),detail,bytes);
    }
    public void captureFile(Context c,String port,String side,String key,String format,String status,IInventory846Repository.Artifact artifact) throws IOException {
        String node=c.nodes().getOrDefault(port,port);
        String id=hash(String.join("\n",c.partner(),c.workflow(),node,port,side,c.execution(),key).getBytes(StandardCharsets.UTF_8));
        var entry=new IWorkflowPortLogRepository.Entry(id,c.partner(),c.workflow(),node,port,side,c.execution(),c.reference(),format,status,System.currentTimeMillis(),c.revision(),"LIVE","完整文件已存档；界面仅预览前64KiB，下载可获取完整原文",Math.toIntExact(artifact.bytes()),artifact.sha256(),true);
        logs.insert(new IWorkflowPortLogRepository.Snapshot(entry,new String(files.preview(artifact),StandardCharsets.UTF_8),null));inventory.link(id,artifact.id());
    }
    public void historical(String partner,String workflow,String port,String side,String execution,String reference,String key,String format,String status,long time,String body,String detail) {
        save(partner,workflow,"",port,side,execution,reference,key,format,status,time,0,"ARCHIVE",body,detail,null);
    }
    public void historicalBytes(String partner,String workflow,String port,String side,String execution,String reference,String key,String format,String status,long time,byte[] bytes,String detail) {
        save(partner,workflow,"",port,side,execution,reference,key,format,status,time,0,"ARCHIVE",new String(bytes,format.equals("MDN")?StandardCharsets.ISO_8859_1:StandardCharsets.UTF_8),detail,bytes);
    }
    private void save(String partner,String workflow,String node,String port,String side,String execution,String reference,String key,String format,String status,long time,int revision,String origin,String body,String detail,byte[] original) {
        byte[] bytes=original!=null?original:body==null?new byte[0]:body.getBytes(StandardCharsets.UTF_8);
        if(bytes.length>16*1024*1024) throw new IllegalArgumentException("端口原文超过16MiB");
        String id=hash(String.join("\n",partner,workflow,node,port,side,execution,key).getBytes(StandardCharsets.UTF_8));
        var entry=new IWorkflowPortLogRepository.Entry(id,partner,workflow,node,port,side,execution,limit(reference,256),format,status,time,revision,origin,limit(detail,1024),bytes.length,body==null?"":hash(bytes),body!=null);
        if (payloads!=null && body!=null) {
            try {
                String payload=payloads.put(bytes);
                String preview=new String(Arrays.copyOf(bytes,Math.min(bytes.length,65536)),format.equals("MDN")?StandardCharsets.ISO_8859_1:StandardCharsets.UTF_8);
                logs.insert(new IWorkflowPortLogRepository.Snapshot(entry,preview,null,null,payload));
            } catch(IOException e) { throw new UncheckedIOException("端口原文持久化失败",e); }
        } else logs.insert(new IWorkflowPortLogRepository.Snapshot(entry,body,body==null?null:Base64.getEncoder().encodeToString(bytes)));
    }
    private static String limit(String value,int max) { value=Objects.toString(value,""); return value.length()>max?value.substring(0,max):value; }
    private static String hash(byte[] value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value)); }
        catch(NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
