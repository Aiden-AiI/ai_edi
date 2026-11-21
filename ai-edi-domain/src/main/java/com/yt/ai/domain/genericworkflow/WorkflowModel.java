package com.yt.ai.domain.genericworkflow;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;

public final class WorkflowModel {
    private WorkflowModel() {}
    public enum Status { RUNNING, SUCCESS, FAILED, RETRYABLE, WAITING_EXTERNAL, UNCONFIRMED, SKIPPED }
    public record Node(String id,String type,String name,JsonNode configuration,double x,double y) {
        public Node { Objects.requireNonNull(configuration,"configuration"); configuration=configuration.deepCopy(); }
        @Override public JsonNode configuration(){return configuration.deepCopy();}
    }
    public record Edge(String source,String target,String branch) {}
    public record Definition(String code,String name,String description,String direction,String partnerId,String transactionSet,String x12Version,String usageIndicator,List<Node> nodes,List<Edge> edges) {
        public Definition { nodes=List.copyOf(nodes);edges=List.copyOf(edges); }
    }
    public record Revision(int revision,Definition definition) {}
    public record Context(String executionId,String nodeId,Revision revision,JsonNode trigger,JsonNode input) {
        public Context { trigger=trigger.deepCopy();input=input.deepCopy(); }
        @Override public JsonNode trigger(){return trigger.deepCopy();}
        @Override public JsonNode input(){return input.deepCopy();}
    }
    public record Result(Status status,JsonNode output,String branch,String error) {
        public Result { Objects.requireNonNull(status);output=output==null?null:output.deepCopy(); }
        @Override public JsonNode output(){return output==null?null:output.deepCopy();}
        public static Result success(JsonNode output){return new Result(Status.SUCCESS,output,null,null);}
    }
    public record Run(String executionId,int revision,Status status,Map<String,Result> nodes) {
        public Run { nodes=Collections.unmodifiableMap(new LinkedHashMap<>(nodes)); }
    }
}
