package com.yt.ai.webhook;

import com.yt.ai.domain.workflow.adapter.repository.IWorkflowRepository;
import com.yt.ai.domain.workflow.webhook.IWebhookRepository;
import com.yt.ai.domain.workflow.webhook.IWebhookRepository.*;
import com.yt.ai.domain.workflow.webhook.WebhookAccessPolicy;
import com.yt.ai.inventory846.Inventory846Service;
import com.yt.ai.invoice810.Invoice810Service;
import com.yt.ai.order855.Order855Service;
import com.yt.ai.order856.Order856Service;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriUtils;

@Service
public class WebhookNodeService {
    public record Input(boolean enabled, boolean autoSend, boolean authenticationRequired, boolean ipRestricted,
                        List<String> allowedIps, String webhookToken, String publicBaseUrl) {}
    public record View(String nodeId, String workflow, boolean enabled, boolean autoSend, boolean workflowEnabled,
                       boolean authenticationRequired, boolean ipRestricted, List<String> allowedIps,
                       boolean tokenConfigured, String publicBaseUrl, String webhookPath, String legacyPath,
                       String method, String contentType, String authorizationHeader, int maxBodyBytes) {}
    public record Receipt(String id, String businessId, String purchaseOrder, String status) {}
    private record RuntimeConfig(boolean enabled, boolean autoSend, boolean workflowEnabled, boolean tokenConfigured, String tokenHash) {}
    private final IWebhookRepository repository;
    private final IWorkflowRepository workflows;
    private final Order855Service confirmations;
    private final Order856Service shipments;
    private final List<String> trustedProxies;
    private final boolean allowAnonymous;
    private Inventory846Service inventory;
    @Autowired void attachInventory(Inventory846Service service){inventory=service;}
    private Invoice810Service invoices;
    @Autowired(required = false) public void attachInvoices(Invoice810Service service){invoices=service;}
    public WebhookNodeService(IWebhookRepository repository,IWorkflowRepository workflows,Order855Service confirmations,
                              Order856Service shipments,String trustedProxies) {
        this(repository,workflows,confirmations,shipments,trustedProxies,false);
    }
    @Autowired
    public WebhookNodeService(IWebhookRepository repository,IWorkflowRepository workflows,Order855Service confirmations,
                              Order856Service shipments,@Value("${edi.webhook.trusted-proxies:}") String trustedProxies,
                              @Value("${edi.webhook.allow-anonymous:false}") boolean allowAnonymous) {
        this.repository=repository;this.workflows=workflows;this.confirmations=confirmations;this.shipments=shipments;
        this.trustedProxies=WebhookAccessPolicy.validateIps(Arrays.asList(trustedProxies.split(",")));
        this.allowAnonymous=allowAnonymous;
    }
    private RuntimeConfig runtime(String partner,String workflow) {
        if ("855".equals(workflow)) {
            var w=confirmations.workflow(partner);
            if(w==null) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"请先发布包含Webhook的855工作流");
            var c=confirmations.configuration(partner);
            return new RuntimeConfig(c.enabled(),c.autoSend(),w.enabled(),c.tokenConfigured(),confirmations.webhookTokenHash(partner));
        }
        if ("856".equals(workflow)) {
            var w=shipments.workflow(partner);
            if(w==null) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"请先发布包含Webhook的856工作流");
            var c=shipments.configuration(partner);
            return new RuntimeConfig(c.enabled(),c.autoSend(),w.enabled(),c.tokenConfigured(),shipments.webhookTokenHash(partner));
        }
        if("846".equals(workflow)) {var c=inventory.configuration(partner);if(!c.installed())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"请先发布846工作流");return new RuntimeConfig(c.webhookEnabled(),c.autoSend(),c.enabled(),false,"");}
        if("810".equals(workflow) && invoices != null) {
            var w = invoices.workflow(partner);
            if (w == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "请先发布包含Webhook的810工作流");
            var c = invoices.configuration(partner);
            return new RuntimeConfig(c.enabled(), c.autoSend(), w.enabled(), c.tokenConfigured(), invoices.webhookTokenHash(partner));
        }
        throw new ResponseStatusException(HttpStatus.NOT_FOUND,"该工作流尚无Webhook业务执行器");
    }
    private Key key(String partner,String workflow,String node) {
        runtime(partner,workflow);
        String active=activeNode(partner,workflow);
        if(!active.equals(node)) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"此节点不是已发布工作流的Webhook入口");
        return new Key(partner,workflow,node);
    }
    private String activeNode(String partner,String workflow) {
        var design=workflows.get(partner,workflow);
        if(design==null||design.published()==null) return "WEBHOOK"; // Existing runtime workflows predate the design table.
        var nodes=design.published().nodes().stream().filter(n -> "WEBHOOK".equals(n.port())).toList();
        if(nodes.size()!=1) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"当前执行器需要一个已发布的Webhook入口");
        return nodes.get(0).id();
    }
    public View view(String partner,String workflow,String node) {
        var key=key(partner,workflow,node);
        var runtime=runtime(partner,workflow);
        var security=security(key,runtime);
        String path="/api/webhooks/partners/"+encode(partner)+"/workflows/"+encode(workflow)+"/nodes/"+encode(node);
        String legacyPath = "846".equals(workflow) ? ""
                : "810".equals(workflow) ? "/api/webhooks/partners/" + encode(partner) + "/invoice810"
                : "/api/webhooks/partners/" + encode(partner) + "/order" + workflow;
        int maxBytes = "846".equals(workflow) ? (int) inventory.maxBytes() : ("810".equals(workflow) ? 524288 : 262144);
        return new View(node,workflow,runtime.enabled()&&(repository.get(key)!=null||!repository.hasOtherNode(key)),runtime.autoSend(),runtime.workflowEnabled(),security.authenticationRequired(),security.ipRestricted(),security.allowedIps(),
            !security.tokenHash().isEmpty()||security.legacyToken()&&runtime.tokenConfigured(),security.publicBaseUrl(),path,
            legacyPath,"POST","846".equals(workflow)?"text/csv":"application/json","Authorization: Bearer <WEBHOOK_TOKEN>",maxBytes);
    }
    private Security security(Key key,RuntimeConfig runtime) {
        var saved=repository.get(key);
        return saved==null?new Security(true,false,List.of(),repository.hasOtherNode(key)||runtime.tokenHash()==null?"":runtime.tokenHash(),false,""):saved;
    }
    @Transactional
    public View save(String partner,String workflow,String node,Input input) {
        var key=key(partner,workflow,node);
        var runtime=runtime(partner,workflow);
        var old=security(key,runtime);
        var ips=WebhookAccessPolicy.validateIps(input.allowedIps());
        if(!allowAnonymous&&!input.authenticationRequired()) throw new IllegalArgumentException("Webhook不能关闭鉴权");
        if(input.ipRestricted()&&ips.isEmpty()) throw new IllegalArgumentException("启用IP限制时至少填写一个IP或CIDR网段");
        String base=WebhookAccessPolicy.baseUrl(input.publicBaseUrl());
        String token=input.webhookToken()==null?"":input.webhookToken().trim();
        if(!token.isEmpty()&&!token.matches("[A-Za-z0-9_-]{32,128}")) throw new IllegalArgumentException("令牌须为32至128位字母、数字、下划线或短横线");
        String tokenHash=token.isEmpty()?old.tokenHash():hash(token);
        boolean legacy=token.isEmpty()&&old.legacyToken();
        if(input.enabled()&&input.authenticationRequired()&&tokenHash.isEmpty()&&!(legacy&&runtime.tokenConfigured()))
            throw new IllegalArgumentException("启用鉴权前请生成并保存Webhook令牌");
        // Keep legacy business runtime activation compatible; all public aliases use this access policy.
        String runtimeToken=token;
        if(input.enabled()&&!runtime.tokenConfigured()&&runtimeToken.isEmpty()) {
            byte[] bytes=new byte[32];new SecureRandom().nextBytes(bytes);
            runtimeToken=HexFormat.of().formatHex(bytes);
        }
        if("855".equals(workflow)) confirmations.configure(partner,new Order855Service.ConfigurationInput(input.enabled(),input.autoSend(),runtimeToken));
        else if("856".equals(workflow)) shipments.configure(partner,new Order856Service.ConfigurationInput(input.enabled(),input.autoSend(),runtimeToken));
        else if("810".equals(workflow) && invoices != null) invoices.configure(partner, new Invoice810Service.ConfigurationInput(input.enabled(), input.autoSend(), runtimeToken, null, null));
        else {var c=inventory.configuration(partner);inventory.configure(partner,c.revision(),c.enabled(),input.enabled(),input.autoSend(),c.profile());}
        repository.save(key,new Security(input.authenticationRequired(),input.ipRestricted(),ips,tokenHash,legacy,base));
        return view(partner,workflow,node);
    }
    /** Old management clients rotate the same active node token and retain its IP/auth settings. */
    @Transactional
    public void configureLegacy(String partner,String workflow,boolean enabled,boolean autoSend,String token) {
        String node=activeNode(partner,workflow);
        var current=view(partner,workflow,node);
        save(partner,workflow,node,new Input(enabled,autoSend,current.authenticationRequired(),current.ipRestricted(),current.allowedIps(),token,current.publicBaseUrl()));
    }
    public void authenticateAlias(String partner,String workflow,String authorization,String remote,String forwardedFor) {
        authenticate(partner,workflow,activeNode(partner,workflow),authorization,remote,forwardedFor);
    }
    public void authenticate(String partner,String workflow,String node,String authorization,String remote,String forwardedFor) {
        var key=key(partner,workflow,node);
        var runtime=runtime(partner,workflow);
        if(repository.get(key)==null&&repository.hasOtherNode(key)) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"新Webhook节点尚未配置");
        if(!runtime.enabled()||!runtime.workflowEnabled()) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Webhook或工作流未启用");
        var security=security(key,runtime);
        if(security.ipRestricted()) {
            String client;
            try { client=WebhookAccessPolicy.clientIp(remote,forwardedFor,trustedProxies); }
            catch(IllegalArgumentException e) { throw new ResponseStatusException(HttpStatus.FORBIDDEN,"来源IP无法核对"); }
            if(!WebhookAccessPolicy.allowed(client,security.allowedIps())) throw new ResponseStatusException(HttpStatus.FORBIDDEN,"来源IP不在Webhook白名单中");
        }
        if(allowAnonymous&&!security.authenticationRequired()) return;
        if(security.legacyToken()&&security.tokenHash().isEmpty()) {
            if("855".equals(workflow)) confirmations.authenticate(partner,authorization);
            else if("810".equals(workflow) && invoices != null) invoices.authenticate(partner, authorization);
            else shipments.authenticate(partner,authorization);
            return;
        }
        String token=authorization!=null&&authorization.startsWith("Bearer ")?authorization.substring(7):"";
        if(token.isEmpty()||token.length()>128||security.tokenHash().isEmpty()||!MessageDigest.isEqual(hash(token).getBytes(StandardCharsets.US_ASCII),security.tokenHash().getBytes(StandardCharsets.US_ASCII)))
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Webhook令牌缺失或错误");
    }
    public Receipt receive(String partner,String workflow,String body) {
        return receive(partner, workflow, null, body);
    }
    public Receipt receive(String partner,String workflow,String idempotencyKey,String body) {
        if("855".equals(workflow)) {var job=confirmations.receive(partner,body);return new Receipt(job.id(),job.orderId(),job.purchaseOrder(),job.status());}
        if("856".equals(workflow)) {var job=shipments.receive(partner,body);return new Receipt(job.id(),job.asnNumber(),job.purchaseOrder(),job.status());}
        if("810".equals(workflow) && invoices != null) {var job=invoices.receive(partner,idempotencyKey,body);return new Receipt(job.id(),job.invoiceNo(),job.poNumber(),job.status());}
        throw new ResponseStatusException(HttpStatus.NOT_FOUND,"没有对应Webhook业务执行器");
    }
    private static String encode(String value) { return UriUtils.encodePathSegment(value,StandardCharsets.UTF_8); }
    private static String hash(String token) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8))); }
        catch(Exception e) { throw new IllegalStateException(e); }
    }
}
