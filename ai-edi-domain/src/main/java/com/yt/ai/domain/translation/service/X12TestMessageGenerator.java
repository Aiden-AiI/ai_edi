package com.yt.ai.domain.translation.service;

import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import java.security.SecureRandom;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

/** A synthetic 004010 850 for transport testing, not a partner-specific business mapping. */
public final class X12TestMessageGenerator {
    public enum Direction { OUTBOUND, INBOUND }
    public record Sample(String filename,String content,String direction,String senderId,String receiverId,
                         String controlNumber,String generatedAt,String timeZone) { }
    public static Sample generate(PartnerEntity p,Direction direction) {
        return generate(p,direction,Instant.now(),new SecureRandom().nextInt(999999999)+1);
    }
    static Sample generate(PartnerEntity p,Direction direction,Instant instant,int number) {
        if(direction==null)throw new IllegalArgumentException("请选择测试报文方向");
        if(!"T".equals(p.getUsageIndicator()))throw new IllegalArgumentException("生成测试报文要求伙伴使用标识为 T，请先保存测试配置");
        if(!"00401".equals(p.getX12Version())||!"004010".equals(p.getGsVersion()))throw new IllegalArgumentException("当前测试模板只支持 X12 004010");
        char e=p.getElementSeparator(),t=p.getSegmentTerminator(),c=p.getComponentSeparator();
        if(e==t||e==c||t==c)throw new IllegalArgumentException("三个分隔符必须不同");
        for(char d:new char[]{e,t,c})if(d<33||d>126||Character.isLetterOrDigit(d))throw new IllegalArgumentException("分隔符必须为 ASCII 标点");
        boolean outbound=direction==Direction.OUTBOUND;
        String sq=outbound?p.getSelfIsaQualifier():p.getIsaQualifier(),rq=outbound?p.getIsaQualifier():p.getSelfIsaQualifier();
        String sender=outbound?p.getSelfIsaId():p.getIsaId(),receiver=outbound?p.getIsaId():p.getSelfIsaId();
        String gsSender=outbound?p.getSelfGsId():p.getGsId(),gsReceiver=outbound?p.getGsId():p.getSelfGsId();
        for(String qualifier:new String[]{sq,rq})validate(qualifier,2,true,e,t,c,"双方 ISA 限定符");
        for(String id:new String[]{sender,receiver,gsSender,gsReceiver})validate(id,15,false,e,t,c,"双方 ISA / GS ID");
        if(number<1||number>999999999)throw new IllegalArgumentException("测试控制号无效");
        String control=String.format(Locale.ROOT,"%09d",number),group=Integer.toString(number);
        var time=instant.atZone(ZoneOffset.UTC);String date=time.format(DateTimeFormatter.ofPattern("yyyyMMdd",Locale.ROOT));
        String hhmm=time.format(DateTimeFormatter.ofPattern("HHmm",Locale.ROOT));
        String isa=join(e,"ISA","00","          ","00","          ",sq,pad(sender),rq,pad(receiver),date.substring(2),hhmm,"U","00401",control,"0","T",String.valueOf(c))+t;
        if(isa.length()!=106)throw new IllegalStateException("ISA 定长错误");
        List<String> tx=new ArrayList<>();
        tx.add(join(e,"ST","850",control));
        tx.add(join(e,"BEG","00","DS","TEST"+control,"",date));
        tx.add(join(e,"N1","ST","EDI TEST RECEIVER"));
        tx.add(join(e,"N3","100 TEST STREET"));
        tx.add(join(e,"N4","TEST CITY","CA","90001","US"));
        tx.add(join(e,"PO1","1","1","EA","1","","VP","TESTSKU"));
        tx.add(join(e,"CTT","1"));
        tx.add(join(e,"SE",Integer.toString(tx.size()+1),control));
        String content=isa+join(e,"GS","PO",gsSender,gsReceiver,date,hhmm,group,"X","004010")+t
                +String.join(String.valueOf(t),tx)+t+join(e,"GE","1",group)+t+join(e,"IEA","1",control)+t;
        return new Sample("TEST_850_"+direction+"_"+control+".edi",content,direction.name(),sender,receiver,control,instant.toString(),"UTC");
    }
    private static void validate(String value,int max,boolean exact,char e,char t,char c,String label) {
        if(value==null||value.isBlank()||value.length()>max||(exact&&value.length()!=max))throw new IllegalArgumentException("请先填写并保存"+label+"（限定符2位、ID最多15位）");
        if(!value.matches("[!-~]+")||value.indexOf(e)>=0||value.indexOf(t)>=0||value.indexOf(c)>=0)throw new IllegalArgumentException(label+"需为无空格 ASCII 字符且不能包含报文分隔符");
    }
    private static String pad(String value){return value+" ".repeat(15-value.length());}
    private static String join(char separator,String... values){return String.join(String.valueOf(separator),values);}
}
