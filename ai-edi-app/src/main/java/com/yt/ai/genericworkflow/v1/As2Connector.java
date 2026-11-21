package com.yt.ai.genericworkflow.v1;
import com.fasterxml.jackson.databind.*;
import com.yt.ai.domain.genericworkflow.*;
import com.yt.ai.domain.genericworkflow.CanonicalJson;
import com.yt.ai.domain.genericworkflow.WorkflowRepository;
import com.yt.ai.domain.translation.service.ITranslationService;
import com.yt.ai.genericworkflow.GenericFileStore;
import com.yt.ai.infrastructure.transport.as2.SynchronousAs2Channel;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.security.cert.X509Certificate;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

import static com.yt.ai.domain.genericworkflow.WorkflowModel.*;

/** Reuses phase2 signing, encryption, certificate, MIC and signed synchronous MDN validation. */
public final class As2Connector implements NodeHandler {
    public record Target(String id,int revision,URI origin,String selfISA,String peerISA,String selfGS,String peerGS,
                         String selfAs2,String peerAs2,String selfCertificateDigest,String peerCertificateDigest,
                         String sign,String encrypt,boolean compress,int connectMs,int readMs,HttpConnector.SecretReference keyReference) {
        public Target {
            if(id==null||!id.matches("[A-Za-z0-9_-]{1,64}")||revision<1||origin==null||!"http".equals(origin.getScheme())||!"127.0.0.1".equals(origin.getHost())||origin.getPort()<1||origin.getPort()>65535||!"/as2".equals(origin.getPath())||origin.getQuery()!=null||origin.getUserInfo()!=null||origin.getFragment()!=null)throw new IllegalArgumentException("V1 AS2 only admits explicitly registered local TEST receivers");
            for(String v:List.of(selfISA,peerISA,selfGS,peerGS,selfAs2,peerAs2))if(v.isBlank()||v.length()>128)throw new IllegalArgumentException("Invalid identity");
            if(!selfCertificateDigest.matches("[a-f0-9]{64}")||!peerCertificateDigest.matches("[a-f0-9]{64}")||!Set.of("SHA-256","SHA-384","SHA-512").contains(sign)||!Set.of("AES128_CBC","AES256_CBC").contains(encrypt)||connectMs<1000||readMs<1000||connectMs>10000||readMs>10000||keyReference==null)throw new IllegalArgumentException("Invalid security contract");
        }
    }
    public interface SecurityMaterial { SynchronousAs2Channel.Settings resolve(HttpConnector.SecretReference reference); }
    private final Map<String,Target> targets;private final SecurityMaterial material;private final ArtifactStore artifacts;private final ITranslationService translation;private final HttpConnector.Audit audit;private final ObjectMapper json;
    public As2Connector(List<Target> registered,SecurityMaterial material,ArtifactStore artifacts,ITranslationService translation,HttpConnector.Audit audit,ObjectMapper json) {
        var map=new HashMap<String,Target>();for(var t:registered)if(map.putIfAbsent(t.id()+"/"+t.revision(),t)!=null)throw new IllegalArgumentException("Duplicate AS2 revision");targets=Map.copyOf(map);this.material=material;this.artifacts=artifacts;this.translation=translation;this.audit=audit;this.json=json;
    }
    public String type(){return "AS2";}
    public String fingerprint(Target t){return GenericFileStore.digest(CanonicalJson.bytes(json,t));}
    private Target target(JsonNode config){var t=targets.get(JsonRules.text(config,"connectorId")+"/"+config.path("connectorRevision").asInt());if(t==null||!fingerprint(t).equals(config.path("connectorDigest").asText()))throw new IllegalArgumentException("AS2 contract changed or unknown");return t;}
    public void validate(Node n){JsonRules.fields(n.configuration(),Set.of("connectorId","connectorRevision","connectorDigest"));target(n.configuration());}
    private String certificate(X509Certificate cert)throws Exception{return GenericFileStore.digest(cert.getEncoded());}
    public Result execute(Context context,Node node) {
        validate(node);Target t=target(node.configuration());String operation=WorkflowRepository.digest(context.executionId()+"/"+context.nodeId()),messageId="<gw-"+operation+"@test.invalid>";
        byte[] payload;SynchronousAs2Channel channel;
        try {
            if(!"T".equals(context.revision().definition().usageIndicator())||!"application/edi-x12".equals(context.input().path("mediaType").asText()))throw new IllegalArgumentException("TEST X12 artifact required");
            payload=artifacts.read(context.input());var parsed=translation.parse(new ByteArrayInputStream(payload));
            if(parsed.hasErrors()||!"00401".equals(parsed.interchange().version())||!"T".equals(parsed.interchange().usageIndicator())||!t.selfISA().equals(parsed.interchange().senderId().trim())||!t.peerISA().equals(parsed.interchange().receiverId().trim()))throw new IllegalArgumentException("Frozen envelope mismatch");
            for(var group:parsed.interchange().groups()){if(!context.revision().definition().x12Version().equals(group.version())||!t.selfGS().equals(group.senderCode())||!t.peerGS().equals(group.receiverCode()))throw new IllegalArgumentException("Frozen GS mismatch");for(var tx:group.transactions())if(!context.revision().definition().transactionSet().equals(tx.transactionSetCode()))throw new IllegalArgumentException("Frozen transaction mismatch");}
            var keys=material.resolve(t.keyReference());
            if(keys==null||!t.selfAs2().equals(keys.selfId())||!t.peerAs2().equals(keys.partnerId())||!t.selfCertificateDigest().equals(certificate(keys.selfCertificate()))||!t.peerCertificateDigest().equals(certificate(keys.partnerCertificate())))throw new IllegalArgumentException("Frozen key reference mismatch");
            var settings=new SynchronousAs2Channel.Settings(t.selfAs2(),t.peerAs2(),keys.selfKey(),keys.selfCertificate(),keys.partnerCertificate(),t.sign(),t.encrypt(),t.compress(),true,true,true,true,true,true,t.connectMs(),t.readMs());channel=new SynchronousAs2Channel(settings);
        }catch(Exception beforeDispatch){return new Result(Status.FAILED,null,null,"AS2 preflight failed; not sent");}
        var request=json.createObjectNode().put("operationId",operation).put("messageId",messageId).put("connectorId",t.id()).put("connectorRevision",t.revision()).put("payloadDigest",GenericFileStore.digest(payload));request.set("payload",context.input());
        var boundAudit=audit.bind(context);boundAudit.record(context,request); // Throws before transport if durable evidence cannot be saved.
        var rawMdn=new AtomicReference<JsonNode>();
        try {
            var sent=channel.sendFrozen(t.origin(),payload,messageId,new SynchronousAs2Channel.ExchangeObserver(){
                public void request(String value){if(!messageId.equals(value))throw new IllegalStateException("Message-ID drift");boundAudit.record(context,request.deepCopy().put("dispatchStarted",true));}
                public void mdn(String value,SynchronousAs2Channel.HttpReply reply){var evidence=request.deepCopy().put("httpStatus",reply.status());JsonNode mdn=artifacts.put(reply.body(),"application/pkcs7-mime");rawMdn.set(mdn);evidence.set("rawMdn",mdn);boundAudit.record(context,evidence);}
            });
            var result=request.deepCopy().put("mdnVerified",true).put("signedMdn",sent.signedMdn()).put("mic",sent.mic()).put("disposition",sent.disposition()).put("functionalAck","NOT_ASSESSED").put("businessAck","NOT_ASSESSED");if(rawMdn.get()!=null)result.set("rawMdn",rawMdn.get());boundAudit.record(context,result);return Result.success(result);
        }catch(Exception uncertain){var unknown=request.deepCopy().put("mdnVerified",false);if(rawMdn.get()!=null)unknown.set("rawMdn",rawMdn.get());return new Result(Status.UNCONFIRMED,unknown,null,"AS2 result unknown; no automatic resend");}
    }
}
