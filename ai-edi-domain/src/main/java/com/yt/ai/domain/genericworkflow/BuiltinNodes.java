package com.yt.ai.domain.genericworkflow;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.yt.ai.domain.translation.model.valobj.*;
import com.yt.ai.domain.translation.service.ITranslationService;
import java.io.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.*;
import static com.yt.ai.domain.genericworkflow.WorkflowModel.*;

public final class BuiltinNodes {
    public interface Connector { Result send(Context context,JsonNode artifact); }
    private final SchemaRegistry schemas;private final ArtifactStore artifacts;private final ITranslationService translation;private final LongSupplier control;private final Map<String,Connector> connectors;private final ObjectMapper json;
    public BuiltinNodes(SchemaRegistry schemas,ArtifactStore artifacts,ITranslationService translation,LongSupplier control,Map<String,Connector> connectors,ObjectMapper json){this.schemas=schemas;this.artifacts=artifacts;this.translation=translation;this.control=control;this.connectors=Map.copyOf(connectors);this.json=json;}
    public List<NodeHandler> handlers(){return List.of(
        handler("MANUAL",n->JsonRules.fields(n.configuration(),Set.of()),(c,n)->Result.success(c.input())),
        handler("WEBHOOK",n->JsonRules.fields(n.configuration(),Set.of()),(c,n)->Result.success(c.input())),
        handler("MAP",n->MappingEngine.validate(n.configuration()),(c,n)->Result.success(MappingEngine.map(n.configuration(),c.input()))),
        handler("VALIDATE",n->{var s=schemas.resolve(n.configuration());if(!"JSON".equals(s.path("kind").asText()))throw new IllegalArgumentException("Expected JSON schema");JsonRules.schema(s.path("schema"));},(c,n)->{var errors=JsonRules.validate(schemas.resolve(n.configuration()).get("schema"),c.input());return errors.isEmpty()?Result.success(c.input()):new Result(Status.FAILED,null,null,String.join("; ",errors));}),
        handler("CONDITION",n->{JsonRules.fields(n.configuration(),Set.of("path","equals"));MappingEngine.pointer(n.configuration().get("path"));if(!n.configuration().has("equals"))throw new IllegalArgumentException("Condition equals required");},(c,n)->new Result(Status.SUCCESS,c.input(),Boolean.toString(c.input().at(n.configuration().get("path").asText()).equals(n.configuration().get("equals"))),null)),
        handler("X12_GENERATE",n->EdiSchema.validateDefinition(schemas.resolve(n.configuration())),this::generate),
        handler("EDI_VALIDATE",n->EdiSchema.validateDefinition(schemas.resolve(n.configuration())),this::validateEdi),
        handler("X12_PARSE",n->JsonRules.fields(n.configuration(),Set.of()),(c,n)->{var parsed=translation.parse(new ByteArrayInputStream(artifacts.read(c.input())));if(parsed.hasErrors())return new Result(Status.FAILED,null,null,"X12 envelope validation failed");return Result.success(json.valueToTree(parsed.interchange()));}),
        handler("CONNECTOR",n->{JsonRules.fields(n.configuration(),Set.of("connectorId"));if(!connectors.containsKey(JsonRules.text(n.configuration(),"connectorId")))throw new IllegalArgumentException("Connector is not allowlisted");},(c,n)->{try{return connectors.get(n.configuration().get("connectorId").asText()).send(c,c.input());}catch(RuntimeException uncertain){return new Result(Status.UNCONFIRMED,null,null,"Connector threw after invocation; manual reconciliation required");}})
    );}
    private NodeHandler handler(String type,Consumer<Node> validator,BiFunction<Context,Node,Result> execute){return new NodeHandler(){public String type(){return type;}public void validate(Node n){validator.accept(n);}public Result execute(Context c,Node n){return execute.apply(c,n);}};}
    private Result generate(Context c,Node node) {
        var schema=schemas.resolve(node.configuration());
        if(!schema.get("transactionSet").asText().equals(c.revision().definition().transactionSet())||!schema.get("version").asText().equals(c.revision().definition().x12Version()))return new Result(Status.FAILED,null,null,"Schema does not match workflow transaction/version");
        List<X12Segment> segments;try{segments=EdiSchema.generate(schema,c.input());}catch(IllegalArgumentException invalid){return new Result(Status.FAILED,null,null,invalid.getMessage());}
        long number=control.getAsLong();if(number<1||number>999999999)throw new IllegalStateException("Test control range exhausted");String counter=String.format(Locale.ROOT,"%09d",number);
        var now=Instant.now().atZone(ZoneOffset.UTC);String date=now.toLocalDate().format(DateTimeFormatter.BASIC_ISO_DATE),time=now.format(DateTimeFormatter.ofPattern("HHmm"));
        var tx=new X12Transaction(schema.get("transactionSet").asText(),counter,segments);
        var group=new X12FunctionalGroup(schema.get("functionalId").asText(),"TESTSELF","TESTPARTNER",date,time,Long.toString(number),"004010",List.of(tx));
        var envelope=new X12Interchange(X12Delimiters.DEFAULT,"ZZ","TESTSELF","ZZ","TESTPARTNER",date.substring(2),time,"00401",counter,false,"T",List.of(group));
        var out=new ByteArrayOutputStream();translation.writeTo(envelope,out);return Result.success(artifacts.put(out.toByteArray(),"application/edi-x12"));
    }
    private Result validateEdi(Context c,Node n) {
        var parsed=translation.parse(new ByteArrayInputStream(artifacts.read(c.input())));if(parsed.hasErrors())return new Result(Status.FAILED,null,null,"X12 envelope validation failed");
        var schema=schemas.resolve(n.configuration());var interchange=parsed.interchange();
        if(!"T".equals(interchange.usageIndicator())||!"00401".equals(interchange.version()))return new Result(Status.FAILED,null,null,"Only test 004010 envelopes supported");
        try {for(var group:interchange.groups()){if(!schema.get("functionalId").asText().equals(group.functionalId())||!schema.get("version").asText().equals(group.version()))throw new IllegalArgumentException("Group schema mismatch");for(var tx:group.transactions()){if(!schema.get("transactionSet").asText().equals(tx.transactionSetCode()))throw new IllegalArgumentException("Transaction schema mismatch");EdiSchema.validateSegments(schema,tx.segments());}}}catch(IllegalArgumentException invalid){return new Result(Status.FAILED,null,null,invalid.getMessage());}
        return Result.success(c.input());
    }
    public static Map<String,Connector> mockConnectors() {
        var map=new HashMap<String,Connector>();for(var status:List.of(Status.SUCCESS,Status.FAILED,Status.UNCONFIRMED))map.put("mock-as2-"+status.name().toLowerCase(Locale.ROOT),(ctx,artifact)->{
            var evidence=JsonNodeFactory.instance.objectNode();evidence.put("mock",true);evidence.put("transport",status.name());evidence.put("messageId",ctx.executionId()+"/"+ctx.nodeId());evidence.put("functionalAck","NOT_ASSESSED");evidence.put("businessAck","NOT_ASSESSED");evidence.set("artifact",artifact);
            return new Result(status,evidence,null,status==Status.SUCCESS?null:"Mock transport "+status.name());
        });return Map.copyOf(map);
    }
}
