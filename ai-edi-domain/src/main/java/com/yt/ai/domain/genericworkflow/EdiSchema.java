package com.yt.ai.domain.genericworkflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.yt.ai.domain.translation.model.valobj.X12Segment;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;

/** A pinned test structure: ordered segments and nested repeating loops, not a full X12 standard catalog. */
public final class EdiSchema {
    private EdiSchema() {}
    public static void validateDefinition(JsonNode s) {
        JsonRules.fields(s,Set.of("kind","transactionSet","version","functionalId","structure","description"));
        if(!"X12".equals(s.path("kind").asText()) || !JsonRules.text(s,"transactionSet").matches("[0-9]{3}") || !"004010".equals(JsonRules.text(s,"version")) || !JsonRules.text(s,"functionalId").matches("[A-Z]{2}"))throw new IllegalArgumentException("Invalid test X12 schema");
        structure(s.path("structure"),0);
    }
    private static void structure(JsonNode list,int depth) {
        if(depth>10 || !list.isArray() || list.isEmpty() || list.size()>100)throw new IllegalArgumentException("Invalid EDI structure");
        var leadingTags=new HashSet<String>();
        for(var n:list) {
            boolean loop="loop".equals(n.path("kind").asText());
            JsonRules.fields(n,loop?Set.of("kind","path","min","max","children"):Set.of("kind","tag","min","max","elements"));
            if(!n.path("min").isInt()||!n.path("max").isInt()||n.path("min").asInt()<0||n.path("max").asInt()<1||n.path("min").asInt()>n.path("max").asInt()||n.path("max").asInt()>1000)throw new IllegalArgumentException("Invalid occurs");
            if(loop){MappingEngine.pointer(n.get("path"));structure(n.get("children"),depth+1);if(n.get("children").get(0).path("min").asInt()<1)throw new IllegalArgumentException("Loop requires mandatory leading segment");}
            else {
                if(!"segment".equals(n.path("kind").asText())||!JsonRules.text(n,"tag").matches("[A-Z][A-Z0-9]{1,2}")||Set.of("ISA","GS","ST","SE","GE","IEA").contains(n.get("tag").asText()))throw new IllegalArgumentException("Invalid business segment");
                if(!n.path("elements").isArray()||n.path("elements").isEmpty()||n.path("elements").size()>99||n.path("max").asInt()!=1)throw new IllegalArgumentException("Use a loop for repeated segments");
                for(var e:n.get("elements")){JsonRules.fields(e,Set.of("value","type","required","minLength","maxLength","enum"));MappingEngine.validate(e.path("value"));if(!Set.of("AN","N","R","DT","ID").contains(JsonRules.text(e,"type"))||!e.path("required").isBoolean()||!e.path("minLength").isInt()||!e.path("maxLength").isInt()||e.path("minLength").asInt()<0||e.path("maxLength").asInt()<e.path("minLength").asInt()||e.path("maxLength").asInt()>1024)throw new IllegalArgumentException("Invalid element contract");if(e.has("enum")){if(!e.get("enum").isArray())throw new IllegalArgumentException("Invalid enum");for(var v:e.get("enum"))if(!v.isTextual())throw new IllegalArgumentException("Element enum must be text");}}
            }
            String leading=loop?first(n.get("children")):n.path("tag").asText();
            if(!leadingTags.add(leading))throw new IllegalArgumentException("Ambiguous sibling segment/loop; qualifier dispatch is not supported");
        }
    }
    public static List<X12Segment> generate(JsonNode s,JsonNode input){validateDefinition(s);var out=new ArrayList<X12Segment>();generate(s.get("structure"),input,out,"");return List.copyOf(out);}
    private static void generate(JsonNode structure,JsonNode input,List<X12Segment> out,String path) {
        for(var n:structure){if("loop".equals(n.get("kind").asText())){var array=input.at(n.get("path").asText());if(!array.isArray()||array.size()<n.get("min").asInt()||array.size()>n.get("max").asInt())throw new IllegalArgumentException(path+n.get("path").asText()+": loop occurs");for(int i=0;i<array.size();i++)generate(n.get("children"),array.get(i),out,path+n.get("path").asText()+"/"+i);}
            else {var values=new ArrayList<String>();int position=0;for(var e:n.get("elements")){var value=MappingEngine.map(e.get("value"),input);if(!value.isValueNode())throw new IllegalArgumentException("Element must be scalar");String text=value.isNull()?"":value.asText();element(e,text,path+"/"+n.get("tag").asText()+"/"+(++position));values.add(text);}if(n.get("min").asInt()>0||values.stream().anyMatch(v->!v.isEmpty()))out.add(new X12Segment(n.get("tag").asText(),values));}
            if(out.size()>10000)throw new IllegalArgumentException("Too many segments");}
    }
    private static void element(JsonNode e,String value,String path) {
        if(value.isEmpty()){if(e.get("required").asBoolean())throw new IllegalArgumentException(path+": required");return;}
        if(value.length()<e.get("minLength").asInt()||value.length()>e.get("maxLength").asInt())throw new IllegalArgumentException(path+": length");
        if(!value.matches("[ -~]+")||value.indexOf('*')>=0||value.indexOf('~')>=0||value.indexOf('>')>=0)throw new IllegalArgumentException(path+": invalid character/delimiter");
        String type=e.get("type").asText();if(type.equals("N")&&!value.matches("-?[0-9]+"))throw new IllegalArgumentException(path+": integer");if(type.equals("R")&&!value.matches("-?[0-9]+(\\.[0-9]+)?"))throw new IllegalArgumentException(path+": decimal");
        if(type.equals("DT"))try{LocalDate.parse(value,DateTimeFormatter.BASIC_ISO_DATE);}catch(Exception ex){throw new IllegalArgumentException(path+": date");}
        if(e.has("enum")){boolean match=false;for(var option:e.get("enum"))if(value.equals(option.asText()))match=true;if(!match)throw new IllegalArgumentException(path+": enum");}
    }
    public static void validateSegments(JsonNode s,List<X12Segment> segments) {validateDefinition(s);int end=match(s.get("structure"),segments,0);if(end!=segments.size())throw new IllegalArgumentException("Unexpected segment at "+end);}
    private static int match(JsonNode structure,List<X12Segment> segments,int index) {
        for(var n:structure) {
            boolean loop="loop".equals(n.get("kind").asText());String first=loop?first(n.get("children")):n.get("tag").asText();int count=0;
            while(index<segments.size()&&segments.get(index).tag().equals(first)&&count<n.get("max").asInt()) {
                if(loop)index=match(n.get("children"),segments,index);
                else {var segment=segments.get(index++);if(segment.size()>n.get("elements").size())throw new IllegalArgumentException("Unexpected element: "+segment.tag());for(int i=0;i<n.get("elements").size();i++)element(n.get("elements").get(i),segment.getElement(i+1),"/"+segment.tag()+"/"+(i+1));}
                count++;
            }
            if(count<n.get("min").asInt())throw new IllegalArgumentException("Missing segment/loop: "+first);
        }
        return index;
    }
    private static String first(JsonNode structure){var n=structure.get(0);return "loop".equals(n.get("kind").asText())?first(n.get("children")):n.get("tag").asText();}
}
