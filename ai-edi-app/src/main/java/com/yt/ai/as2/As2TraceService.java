package com.yt.ai.as2;

import com.yt.ai.domain.as2.adapter.repository.IAs2ExchangeRepository;
import com.yt.ai.domain.evidence.adapter.repository.IEventIndexRepository;
import com.yt.ai.domain.inventory846.adapter.repository.IInventory846Repository;
import com.yt.ai.domain.invoice810.adapter.repository.IInvoice810Repository;
import com.yt.ai.domain.order855.adapter.repository.IOrder855Repository;
import com.yt.ai.domain.order856.adapter.repository.IOrder856Repository;
import com.yt.ai.domain.x12.adapter.repository.IX12ProtocolRepository;
import com.yt.ai.infrastructure.storage.Inventory846Files;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import com.yt.ai.inventory846.InventoryFileDownloads;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** Read-only transport evidence, following saved correlations rather than guessing by timestamps. */
@Service
public class As2TraceService {
    public record Entry(String id, String eventId, String type, String direction, String status, String timestamp,
                        String messageId, String detail, Integer httpStatus, boolean rawAvailable) {}
    public record Trace(List<Entry> entries, FunctionalAckQueryService.View functionalAck) {}
    public record Raw(String body,String base64,String sha256,int bytes,Map<String,List<String>> headers,String note,String downloadUrl) {public Raw(String body,String base64,String sha256,int bytes,Map<String,List<String>> headers,String note){this(body,base64,sha256,bytes,headers,note,null);}}
    private IInventory846Repository inventory;
    private Inventory846Files files;
    private InventoryFileDownloads downloads;
    private IInvoice810Repository invoices;
    @Autowired void attachInventory(IInventory846Repository inventory,Inventory846Files files,InventoryFileDownloads downloads){this.inventory=inventory;this.files=files;this.downloads=downloads;}
    @Autowired(required = false) void attachInvoices(IInvoice810Repository invoices) { this.invoices = invoices; }
    private com.yt.ai.domain.translation.service.ITranslationService translation;
    private PartnerGuideService partnerGuides;
    @Autowired(required = false)
    void attachReadableTools(com.yt.ai.domain.translation.service.ITranslationService translation, PartnerGuideService partnerGuides) {
        this.translation = translation;
        this.partnerGuides = partnerGuides;
    }
    private IInventory846Repository.Artifact inventoryFile(String code,String event){var job=inventory==null?null:inventory.forEvent(code,event);return job==null?null:inventory.artifact(code,job.id(),"X12");}
    private final As2Runtime as2;
    private final IAs2ExchangeRepository archive;
    private final IX12ProtocolRepository x12;
    private final FunctionalAckQueryService acks;
    private final IOrder855Repository confirmations;
    private final IOrder856Repository shipments;
    private final IEventIndexRepository eventIndex;
    public As2TraceService(As2Runtime as2, IAs2ExchangeRepository archive, IX12ProtocolRepository x12, FunctionalAckQueryService acks) {
        this(as2,archive,x12,acks,null,null,null);
    }
    @Autowired
    public As2TraceService(As2Runtime as2,IAs2ExchangeRepository archive,IX12ProtocolRepository x12,FunctionalAckQueryService acks,
            IOrder855Repository confirmations,
            IOrder856Repository shipments,
            IEventIndexRepository eventIndex) {
        this.as2=as2; this.archive=archive; this.x12=x12; this.acks=acks;
        this.confirmations=confirmations;this.shipments=shipments;this.eventIndex=eventIndex;
    }
    public Trace trace(String code, String id) throws Exception {
        var root = as2.event(code,id);
        var entries = new LinkedHashMap<String,Entry>();
        addExchange(code,root,entries);
        var replies=archive.replies(id);
        for (String reply : replies) {
            var saved = archive.outbound(reply);
            if (saved == null || !code.equals(saved.partner()) || !id.equals(saved.sourceEventId())) continue;
            As2Runtime.Event event;
            try {event=as2.event(code,reply);} catch(NoSuchElementException missing) {continue;}
            if (!"OUT".equals(event.direction())) continue;
            addExchange(code,event,entries);
        }
        // Older outgoing ACKs kept the generated X12 but not the send-event relation. Show precisely that limit.
        if (replies.isEmpty() && "IN".equals(root.direction()))
            for (var generated : archive.generatedAcks(id)) {
                String hash=As2FileStore.hash(generated.payload());
                var matched=eventIndex==null?List.<String>of():eventIndex.outboundByPayload(code,hash);
                if(!matched.isEmpty()) {
                    boolean linked=false;
                    for(String eventId:matched) {
                        As2Runtime.Event sent;
                        try {sent=as2.event(code,eventId);} catch(NoSuchElementException missing) {continue;}
                        if(!"OUT".equals(sent.direction())||!hash.equals(sent.payloadHash()))continue;
                        addExchange(code,sent,entries);entries.remove("payload:"+eventId);
                        linked=true;
                        String key="generated-send:"+eventId;
                        entries.put(key,new Entry(key,eventId,"997","OUT",sent.status(),sent.timestamp(),sent.messageId(),
                                "历史997原文与实际发送事件的SHA-256一致；"+sent.detail(),null,true));
                    }
                    if(linked)continue;
                }
                String key="generated:"+generated.id();
                entries.put(key,new Entry(key,id,"997","OUT","GENERATED",null,null,
                        "历史997生成存档；未保存发送事件关联，不能据此确认投递成功",null,true));
            }
        var eventIds = entries.values().stream().map(Entry::eventId).distinct().toList();
        for(String outgoing:eventIds) for(String incoming:archive.receivedAcks(outgoing)) {
            As2Runtime.Event receipt;
            try {receipt=as2.event(code,incoming);} catch(NoSuchElementException missing) {continue;}
            if(!"IN".equals(receipt.direction()))continue;
            var saved=archive.incoming(incoming);
            if(saved!=null && As2Runtime.classify(saved.payload()).docTypes().contains("997"))addExchange(code,receipt,entries);
        }
        var expectedGroups=new ArrayList<IX12ProtocolRepository.Expected>();
        for(int offset=0;offset<eventIds.size();offset+=100) expectedGroups.addAll(x12.forEvents(eventIds.subList(offset,Math.min(offset+100,eventIds.size()))));
        for (var expected : expectedGroups) {
            if (!code.equals(expected.partner())) continue;
            var matcher = Pattern.compile("(?:^|[;\\s])source=([a-zA-Z0-9-]{1,64})(?:$|[;\\s])").matcher(expected.detail()==null?"":expected.detail());
            if (!matcher.find()) continue;
            As2Runtime.Event receipt;
            try {receipt=as2.event(code,matcher.group(1));} catch(NoSuchElementException missing) {continue;}
            if (!"IN".equals(receipt.direction())) continue;
            var incoming=archive.incoming(receipt.id());
            if (incoming==null || !As2Runtime.classify(incoming.payload()).docTypes().contains("997")) continue;
            addExchange(code,receipt,entries);
        }
        var rows = new ArrayList<>(entries.values());
        rows.sort(Comparator.comparing(e -> e.timestamp()==null?"":e.timestamp()));
        return new Trace(List.copyOf(rows), "OUT".equals(root.direction())?acks.events(List.of(id)).get(id):null);
    }
    private void addExchange(String code, As2Runtime.Event event, Map<String,Entry> entries) throws Exception {
        byte[] bytes = payload(code,event);
        String types=bytes==null?"AS2":String.join("/",As2Runtime.classify(bytes).docTypes());
        if (types.isEmpty()) types="AS2";
        var saved = archive.outbound(event.id());
        String messageId = event.messageId()!=null?event.messageId():saved!=null?saved.messageId():null;
        entries.put("payload:"+event.id(),new Entry("payload:"+event.id(),event.id(),types,event.direction(),event.status(),"OUT".equals(event.direction())&&saved!=null?saved.timestamp():event.timestamp(),messageId,event.detail(),null,bytes!=null));
        if ("IN".equals(event.direction())) {
            var task=x12.inboundReceipt(code,event.id());
            if(task!=null)entries.put("processing:"+event.id(),new Entry("processing:"+event.id(),event.id(),"997处理","SYSTEM",task.status(),
                    Instant.ofEpochMilli(task.updatedAt()).toString(),messageId,task.detail(),null,false));
        }
        var mdn = archive.mdn(event.id());
        if (mdn != null && code.equals(mdn.partner())) {
            String status="IN".equals(mdn.direction()) ? ("MDN_VERIFIED".equals(event.status())?"MDN_VERIFIED":"MDN_UNVERIFIED")
                    : ("MDN_NEGATIVE".equals(event.status())?"MDN_NEGATIVE":"MDN_RETURNED");
            entries.put("mdn:"+event.id(),new Entry("mdn:"+event.id(),event.id(),"MDN",mdn.direction(),status,mdn.timestamp(),messageId,
                    "IN".equals(mdn.direction())?"对方实际返回的HTTP/MIME回执；验签结果以投递状态为准":"本系统为该次接收保存并返回的同步MDN；不证明对方已读取",mdn.httpStatus(),true));
        } else if ("IN".equals(event.direction())) {
            var legacy=archive.legacyReceipt(event.id());
            if(legacy!=null)entries.put("legacy-mdn:"+event.id(),new Entry("legacy-mdn:"+event.id(),event.id(),"MDN","OUT","MDN_ARCHIVED",null,messageId,
                    "历史返回MDN原文存档；回执时间未单独保存",legacy.status(),true));
        } else {
            entries.put("mdn:"+event.id(),new Entry("mdn:"+event.id(),event.id(),"MDN","IN",
                    "MDN_VERIFIED".equals(event.status())?"MDN_VERIFIED":"MDN_NOT_SAVED",event.timestamp(),messageId,
                    "该次发送未保存MDN原文，无法补回；状态仅来自已有通信事件",null,false));
        }
    }
    private byte[] payload(String code, As2Runtime.Event event) throws Exception {
        if ("IN".equals(event.direction())) {
            String source=event.id();
            if("DUPLICATE_RECEIVED".equals(event.status())) {
                var matcher=Pattern.compile("关联原报文记录 ([a-f0-9]{64})").matcher(event.detail());
                if(matcher.find()) { var original=as2.event(code,matcher.group(1)); if("IN".equals(original.direction()))source=original.id(); }
            }
            var saved=archive.incoming(source);
            return saved==null?null:saved.payload();
        }
        var saved=archive.outbound(event.id());
        if(saved!=null&&code.equals(saved.partner()))return saved.payload();
        var file=inventoryFile(code,event.id());if(file!=null)return files.preview(file);
        if(event.payloadHash()==null)return null;
        var snapshots=new ArrayList<String>();
        if(confirmations!=null)snapshots.addAll(confirmations.x12ForEvent(code,event.id()));
        if(shipments!=null)snapshots.addAll(shipments.x12ForEvent(code,event.id()));
        if(invoices!=null)snapshots.addAll(invoices.x12ForEvent(code,event.id()));
        for(String snapshot:snapshots) {
            byte[] bytes=snapshot.getBytes(StandardCharsets.US_ASCII);
            if(event.payloadHash().equals(As2FileStore.hash(bytes)))return bytes;
        }
        return null;
    }
    public Raw raw(String code,String rootId,String entryId) throws Exception {
        var entry=trace(code,rootId).entries().stream().filter(e->e.id().equals(entryId)).findFirst()
                .orElseThrow(()->new NoSuchElementException("原文不属于该通信链路"));
        if(!entry.rawAvailable())throw new NoSuchElementException("该记录未保存原文");
        var file=entryId.startsWith("payload:")?inventoryFile(code,entry.eventId()):null;
        if(file!=null)return new Raw(new String(files.preview(file),StandardCharsets.UTF_8),null,file.sha256(),Math.toIntExact(file.bytes()),Map.of(),"完整846发送文件已存档，界面只预览前64KiB",downloads.issue(file));
        byte[] bytes; Map<String,List<String>> headers=Map.of();
        if(entryId.startsWith("legacy-mdn:")) {var saved=archive.legacyReceipt(entry.eventId());bytes=saved.body();headers=saved.headers();}
        else if(entryId.startsWith("mdn:")) {var saved=archive.mdn(entry.eventId());bytes=saved.body();headers=saved.headers();}
        else if(entryId.startsWith("generated-send:")) {
            var event=as2.event(code,entry.eventId());
            bytes=archive.generatedAcks(rootId).stream().filter(g->As2FileStore.hash(g.payload()).equals(event.payloadHash())).findFirst().orElseThrow().payload();
        }
        else if(entryId.startsWith("generated:")) bytes=archive.generatedAcks(entry.eventId()).stream().filter(g->("generated:"+g.id()).equals(entryId)).findFirst().orElseThrow().payload();
        else bytes=payload(code,as2.event(code,entry.eventId()));
        // Only protocol headers are displayed. Auth and cookie headers are not transport evidence needed here.
        var safe = new LinkedHashMap<String,List<String>>();
        headers.forEach((key,value)-> {if(Set.of("content-type","content-transfer-encoding","mime-version","message-id","as2-from","as2-to","as2-version","date").contains(key.toLowerCase(Locale.ROOT)))safe.put(key,value);});
        return new Raw(new String(bytes,entry.type().equals("MDN")?StandardCharsets.ISO_8859_1:StandardCharsets.UTF_8),Base64.getEncoder().encodeToString(bytes),As2FileStore.hash(bytes),bytes.length,safe,
                entry.type().equals("MDN")?"保存的HTTP响应正文，包含原始MIME边界和签名；下载保留原始字节":"保存的X12明文；入站为验签解密后的原文，出站为发送输入快照，是否已发送以通信状态为准");
    }

    public com.yt.ai.domain.translation.model.valobj.X12ReadableDocument readable(
            String code, String eventId, int maxSegments) throws Exception {
        if (translation == null) {
            throw new IllegalStateException("X12 翻译引擎未配置");
        }
        int limit = maxSegments <= 0 ? 2000 : Math.min(maxSegments, 5000);
        var ev = as2.event(code, eventId);
        String dir = "IN".equals(ev.direction()) ? "INBOUND" : "OUTBOUND";
        var file = inventoryFile(code, ev.id());
        try {
            if (file != null && files != null) {
                var guide = partnerGuides == null
                        ? null
                        : partnerGuides.findActiveGuide(code, "846", dir).orElse(null);
                try (var stream = files.open(file)) {
                    return translation.renderReadable(stream, guide, limit);
                }
            }
            byte[] bytes = payload(code, ev);
            if (bytes == null || bytes.length == 0) {
                throw new NoSuchElementException("该通信记录未保存可解析的 X12 原文");
            }
            String head = new String(bytes, 0, Math.min(bytes.length, 32), StandardCharsets.UTF_8).trim();
            if (!head.startsWith("ISA")) {
                throw new IllegalArgumentException("该记录正文非 X12 交换报文（例如原始 HTTP/MDN 文本）");
            }
            var meta = As2Runtime.classify(bytes);
            String docType = meta.docTypes().stream()
                    .filter(dt -> !"997".equals(dt))
                    .findFirst()
                    .orElse(meta.docTypes().isEmpty() ? "" : meta.docTypes().get(0));
            var guide = (partnerGuides == null || docType.isEmpty())
                    ? null
                    : partnerGuides.findActiveGuide(code, docType, dir).orElse(null);
            try (var stream = new java.io.ByteArrayInputStream(bytes)) {
                return translation.renderReadable(stream, guide, limit);
            }
        } catch (com.yt.ai.types.exception.AppException ex) {
            throw new IllegalArgumentException(ex.getInfo(), ex);
        }
    }
}
