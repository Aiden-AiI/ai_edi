package com.yt.ai.domain.order856.service;

import com.yt.ai.domain.mapping.service.GenericXmlMappingEngine;
import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Pattern;
import org.w3c.dom.Element;

/** Shipment quantities are reported by unique ASN, independent of AS2 transmission status. */
public final class ShipmentProgressPolicy {
    private ShipmentProgressPolicy() {}
    public record Item(String sku, String part, String unit, BigDecimal quantity) {}
    public record Package(int number, String trackingNumber, String carrier, String shipDate, List<Item> items) {}
    public record Notice(String asnNumber, String purchaseOrder, String usageIndicator, String asnDate, List<Package> packages, String error) {
        public int itemCount() { return packages.stream().mapToInt(p -> p.items().size()).sum(); }
        public BigDecimal quantity() { return packages.stream().flatMap(p -> p.items().stream()).map(Item::quantity).reduce(BigDecimal.ZERO,BigDecimal::add); }
    }
    public record Line(String sku, String part, String unit, BigDecimal ordered, BigDecimal shipped, BigDecimal remaining, BigDecimal overShipped) {}
    public record Progress(String status, String label, int notices, List<Line> lines, List<String> issues) {}
    private record Key(String sku, String part, String unit) {}

    public static Notice notice(String wire) {
        try {
            if (wire == null || !wire.startsWith("ISA") || wire.length() < 106) throw new IllegalArgumentException();
            char element = wire.charAt(3), terminator = wire.charAt(105);
            String asn="", po="", date="";
            var packages = new ArrayList<Package>();
            var items = new ArrayList<Item>();
            String tracking="", carrier="", shipDate="", sku="", part="", level="";
            int number=0;
            for (String segment : wire.split(Pattern.quote(String.valueOf(terminator)))) {
                String[] f = segment.strip().split(Pattern.quote(String.valueOf(element)),-1);
                switch(f[0]) {
                    case "BSN" -> { asn=value(f,2);date=value(f,3); }
                    case "PRF" -> po=value(f,1);
                    case "HL" -> {
                        if ("P".equals(value(f,3))) {
                            if (number>0) packages.add(new Package(number,tracking,carrier,shipDate,List.copyOf(items)));
                            number++; items.clear();tracking="";carrier="";shipDate="";
                        }
                        level=value(f,3);
                    }
                    case "MAN" -> { if ("P".equals(level)) tracking=value(f,2); }
                    case "TD5" -> { if ("P".equals(level)) carrier=value(f,5); }
                    case "DTM" -> { if ("P".equals(level) && "011".equals(value(f,1))) shipDate=value(f,2); }
                    case "LIN" -> {
                        sku="";part="";
                        for(int i=2;i+1<f.length;i+=2) {
                            if ("BP".equals(f[i])) sku=f[i+1];
                            if ("VP".equals(f[i])) part=f[i+1];
                        }
                    }
                    case "SN1" -> {
                        if (!"I".equals(level)||number==0) throw new IllegalArgumentException();
                        items.add(new Item(sku,part,value(f,3),positive(value(f,2))));
                    }
                    default -> { }
                }
            }
            if (number>0) packages.add(new Package(number,tracking,carrier,shipDate,List.copyOf(items)));
            if (asn.isBlank()||po.isBlank()||packages.isEmpty()||packages.stream().anyMatch(p->p.items().isEmpty())) throw new IllegalArgumentException();
            return new Notice(asn,po,wire.substring(102,103),date,List.copyOf(packages),"");
        } catch (RuntimeException e) {
            return new Notice("","","","",List.of(),"冻结856报文无法读取，需核对发货明细");
        }
    }

    /** Read original PO1 quantities, independent of workflow MAP output fields. */
    public static List<Item> ordered(String sourceXml, String purchaseOrder) {
        try {
            var doc=GenericXmlMappingEngine.document(sourceXml);
            var all=doc.getElementsByTagNameNS("*","*");
            var result=new ArrayList<Item>();
            String current="";int matchingTransactions=0;
            for(int i=0;i<all.getLength();i++) {
                var e=(Element)all.item(i);
                String name=e.getLocalName()==null?e.getTagName():e.getLocalName();
                if ("BEG".equals(name)) {
                    current=child(e,"BEG03");
                    if (purchaseOrder.equals(current)) matchingTransactions++;
                }
                if (!"PO1".equals(name)||!purchaseOrder.equals(current)) continue;
                String sku="",part="";
                for(int n=6;n<100;n+=2) {
                    String qualifier=child(e,"PO1"+String.format(Locale.ROOT,"%02d",n));
                    if (qualifier.isBlank()) break;
                    String code=child(e,"PO1"+String.format(Locale.ROOT,"%02d",n+1));
                    if ("BP".equals(qualifier)) sku=code;
                    if ("VP".equals(qualifier)) part=code;
                }
                // Normalized PO1Loop representation used by mapping snapshots.
                if (e.getParentNode() instanceof Element parent) {
                    String normalizedSku=descendant(parent,"BP"),normalizedPart=descendant(parent,"VP");
                    if(sku.isBlank())sku=normalizedSku;
                    if(part.isBlank())part=normalizedPart;
                }
                if(sku.isBlank()&&part.isBlank()) throw new IllegalArgumentException();
                result.add(new Item(sku,part,child(e,"PO103"),positive(child(e,"PO102"))));
            }
            if (matchingTransactions!=1||result.isEmpty()) throw new IllegalArgumentException();
            return List.copyOf(result);
        } catch (Exception e) { return List.of(); }
    }
    public static Progress progress(List<Item> ordered, List<Notice> notices, String orderIssue) {
        var issues=new ArrayList<String>();
        if (orderIssue!=null&&!orderIssue.isBlank()) issues.add(orderIssue);
        if (ordered.isEmpty()) {
            if(issues.isEmpty()) issues.add("未找到可核对的原始850订购明细");
            return new Progress("UNKNOWN","无法核对",notices.size(),List.of(),List.copyOf(issues));
        }
        var quantities=new LinkedHashMap<Key,BigDecimal>();
        ordered.forEach(i -> quantities.merge(new Key(i.sku(),i.part(),i.unit()),i.quantity(),BigDecimal::add));
        var shipped=new HashMap<Key,BigDecimal>();
        for (var notice:notices) {
            if (!notice.error().isBlank()) { issues.add(notice.error());continue; }
            for(var item:notice.packages().stream().flatMap(p -> p.items().stream()).toList()) {
                var matches=quantities.keySet().stream().filter(k -> k.unit().equals(item.unit())
                    && (!item.sku().isBlank()?item.sku().equals(k.sku()):true)
                    && (!item.part().isBlank()?item.part().equals(k.part()):true)
                    && (!item.sku().isBlank()||!item.part().isBlank())).toList();
                if(matches.size()!=1) { issues.add(notice.asnNumber()+"：商品 "+item.sku()+" / "+item.part()+"（"+item.unit()+"）无法唯一匹配850");continue; }
                shipped.merge(matches.get(0),item.quantity(),BigDecimal::add);
            }
        }
        var lines=new ArrayList<Line>();
        quantities.forEach((key,qty) -> {
            var sent=shipped.getOrDefault(key,BigDecimal.ZERO);
            var over=sent.subtract(qty).max(BigDecimal.ZERO);
            lines.add(new Line(key.sku(),key.part(),key.unit(),qty,sent,qty.subtract(sent).max(BigDecimal.ZERO),over));
            if(over.signum()>0) issues.add("商品 "+key.sku()+" / "+key.part()+" 超发 "+over.toPlainString()+" "+key.unit());
        });
        String status=!issues.isEmpty()?"EXCEPTION":lines.stream().allMatch(l->l.remaining().signum()==0)?"COMPLETE":lines.stream().anyMatch(l->l.shipped().signum()>0)?"PARTIAL":"NONE";
        String label=switch(status){case "COMPLETE"->"全部发货";case "PARTIAL"->"部分发货";case "NONE"->"未发货";default->"发货待核对";};
        return new Progress(status,label,notices.size(),List.copyOf(lines),List.copyOf(issues));
    }
    private static String value(String[] fields,int n){return n<fields.length?fields[n]:"";}
    private static BigDecimal positive(String value){var qty=new BigDecimal(value);if(qty.signum()<=0)throw new IllegalArgumentException();return qty;}
    private static String child(Element e,String name){for(var n=e.getFirstChild();n!=null;n=n.getNextSibling())if(n instanceof Element c && name.equals(c.getLocalName()==null?c.getTagName():c.getLocalName()))return c.getTextContent().trim();return "";}
    private static String descendant(Element e,String name){var nodes=e.getElementsByTagNameNS("*",name);return nodes.getLength()>0?nodes.item(0).getTextContent().trim():"";}
}
