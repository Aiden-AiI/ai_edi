package com.yt.ai.domain.order856.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yt.ai.domain.mapping.service.MappingFormats;
import com.yt.ai.domain.translation.model.valobj.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Pattern;

/** SOPI business profile supplied by the partner. HL and LIN sequence belong to MAP. */
public final class Order856MappedTranslator {
    public record Shipment(String asnNumber, String purchaseOrder, List<X12Segment> segments) {}
    private Order856MappedTranslator() {}
    /** Import a856 SOPI sample into the editable nested target model; sample values are neutralized by the editor. */
    public static JsonNode templateFromX12(String text) {
        if(text==null || text.length()>65536)throw new IllegalArgumentException("856目标模板最大64KiB");
        text=text.strip();char element='*',end='^';
        if(text.startsWith("ISA") && text.length()>=106){element=text.charAt(3);end=text.charAt(105);}
        else if(text.contains("~"))end='~';
        var json=new ObjectMapper();
        var model=json.createObjectNode();var shipment=model.putObject("Shipment");var order=model.putObject("Order");var packages=model.putArray("PackageLoop");
        ObjectNode current=null,pack=null;String level="";
        for(String line:text.split(Pattern.quote(String.valueOf(end)))) {
            if(line.isBlank())continue;
            String[] cells=line.strip().split(Pattern.quote(String.valueOf(element)),-1);String tag=cells[0];
            if(Set.of("ISA","GS","ST","SE","GE","IEA").contains(tag)){if(tag.equals("ST")&&(cells.length<2||!cells[1].equals("856")))throw new IllegalArgumentException("目标报文必须为856");continue;}
            if(tag.equals("HL")){
                if(cells.length<4)throw new IllegalArgumentException("HL缺少层级");
                level=cells[3];
                switch(level){case "S"->current=shipment;case "O"->current=order;case "P"->{pack=json.createObjectNode();packages.add(pack);pack.putArray("ItemLoop");current=pack;}case "I"->{if(pack==null)throw new IllegalArgumentException("商品HL缺少包裹父级");current=json.createObjectNode();pack.withArray("ItemLoop").add(current);}default->throw new IllegalArgumentException("当前856模板仅支持S/O/P/I");}
                continue;
            }
            ObjectNode destination=tag.equals("BSN")?model:current;
            if(destination==null || destination.has(tag))throw new IllegalArgumentException("856段重复或缺少HL层级："+tag);
            var segment=destination.putObject(tag);
            for(int i=1;i<cells.length;i++)segment.put(tag+String.format(Locale.ROOT,"%02d",i),cells[i]);
        }
        translate(model,new X12Delimiters(element,end,'>',null));
        // Template arrays contain one prototype per loop; samples may contain many packages/items.
        var first=(ObjectNode)packages.get(0).deepCopy();var items=first.withArray("ItemLoop");var firstItem=items.get(0).deepCopy();items.removeAll().add(firstItem);packages.removeAll().add(first);
        return model;
    }
    public static Shipment translate(JsonNode mapped, X12Delimiters d) {
        if (!mapped.isObject() || mapped.size()!=4 || !mapped.has("BSN") || !mapped.has("Shipment") || !mapped.has("Order") || !mapped.has("PackageLoop")) throw new IllegalArgumentException("856目标需包含BSN、Shipment、Order、PackageLoop");
        var out = new ArrayList<X12Segment>();
        add(out, mapped, List.of("BSN"), d);
        var bsn = out.get(0);
        require(bsn,1,"00"); required(bsn,2); date(value(bsn,3)); time(value(bsn,4));
        hl(out,1,0,"S");
        keys(mapped.path("Shipment"),Set.of("TD1","REF"));
        add(out,mapped.path("Shipment"),List.of("TD1","REF"),d);
        weight(out.get(2)); require(out.get(3),1,"IA");required(out.get(3),2);
        hl(out,2,1,"O");
        keys(mapped.path("Order"),Set.of("PRF"));
        add(out,mapped.path("Order"),List.of("PRF"),d); required(out.get(5),1);
        String purchaseOrder=value(out.get(5),1);
        if(value(bsn,2).length()>50 || purchaseOrder.length()>128) throw new IllegalArgumentException("ASN编号最多50字符，采购订单号最多128字符");
        var packages=mapped.path("PackageLoop");
        if(!packages.isArray() || packages.isEmpty() || packages.size()>1000) throw new IllegalArgumentException("856需要1至1000个包裹");
        int id=2,line=0;
        for(var pack:packages) {
            keys(pack,Set.of("TD1","TD5","MAN","DTM","ItemLoop"));
            int parent=++id; hl(out,parent,2,"P");
            int start=out.size();
            add(out,pack,List.of("TD1","TD5","MAN","DTM"),d);
            weight(out.get(start));required(out.get(start+1),5);require(out.get(start+1),12,"G2");
            require(out.get(start+2),1,"CP");required(out.get(start+2),2);
            require(out.get(start+3),1,"011");date(value(out.get(start+3),2));
            var items=pack.path("ItemLoop");
            if(!items.isArray() || items.isEmpty()) throw new IllegalArgumentException("每个包裹必须包含商品");
            for(var item:items) {
                keys(item,Set.of("LIN","SN1"));
                if(!item.path("LIN").isObject())throw new IllegalArgumentException("LIN必须为段元素对象");
                if(++line>1000) throw new IllegalArgumentException("856最多1000条商品");
                hl(out,++id,parent,"I");
                var normalized=(ObjectNode)item.deepCopy();
                if(normalized.path("LIN").path("LIN01").asText().isBlank()) ((ObjectNode)normalized.path("LIN")).put("LIN01",String.valueOf(line));
                start=out.size();add(out,normalized,List.of("LIN","SN1"),d);
                require(out.get(start),2,"VP");required(out.get(start),3);require(out.get(start),4,"BP");required(out.get(start),5);
                positive(value(out.get(start+1),2));require(out.get(start+1),3,"EA");
            }
        }
        return new Shipment(value(bsn,2),purchaseOrder,List.copyOf(out));
    }
    private static void keys(JsonNode value,Set<String> expected) {
        if(!value.isObject() || value.size()!=expected.size())throw new IllegalArgumentException("856层级结构或业务段不符合SOPI模板");
        value.fieldNames().forEachRemaining(name->{if(!expected.contains(name))throw new IllegalArgumentException("856目标包含未知业务段："+name);});
    }
    private static void add(List<X12Segment> out,JsonNode source,List<String> tags,X12Delimiters d) {
        if(!source.isObject())throw new IllegalArgumentException("856段模型无效");
        var selected=new ObjectMapper().createObjectNode();
        for(String tag:tags) { if(!source.has(tag))throw new IllegalArgumentException("缺少856段："+tag); selected.set(tag,source.get(tag)); }
        var segments=MappingFormats.segments(selected,d);
        if(segments.size()!=tags.size())throw new IllegalArgumentException("856段重复");
        out.addAll(segments);
    }
    private static void hl(List<X12Segment> out,int id,int parent,String level) {out.add(new X12Segment("HL",List.of(String.valueOf(id),parent==0?"":String.valueOf(parent),level)));}
    private static String value(X12Segment s,int index) {return s.elements().size()<index?"":s.elements().get(index-1);}
    private static void required(X12Segment s,int index) {if(value(s,index).isBlank())throw new IllegalArgumentException(s.tag()+index+"不能为空");}
    private static void require(X12Segment s,int index,String expected) {if(!expected.equals(value(s,index)))throw new IllegalArgumentException("856当前规范要求"+s.tag()+index+"="+expected);}
    private static void positive(String value) {try {if(!value.matches("[0-9]+(\\.[0-9]+)?") || new BigDecimal(value).signum()<=0)throw new IllegalArgumentException();}catch(Exception e){throw new IllegalArgumentException("发货数量须为正数");}}
    private static void weight(X12Segment s) {try {if(!value(s,7).matches("[0-9]+(\\.[0-9]+)?") || new BigDecimal(value(s,7)).signum()<0)throw new IllegalArgumentException();}catch(Exception e){throw new IllegalArgumentException("重量须为非负数");} require(s,8,"LB");}
    private static void date(String value) {try {if(!value.matches("[0-9]{8}"))throw new IllegalArgumentException(); LocalDate.parse(value,DateTimeFormatter.BASIC_ISO_DATE);}catch(Exception e){throw new IllegalArgumentException("856日期须为有效yyyyMMdd");}}
    private static void time(String value) {try {if(!value.matches("[0-9]{4}"))throw new IllegalArgumentException();LocalTime.of(Integer.parseInt(value.substring(0,2)),Integer.parseInt(value.substring(2)));}catch(Exception e){throw new IllegalArgumentException("856时间须为有效HHmm");}}
}
