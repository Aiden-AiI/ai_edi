package com.yt.ai.domain.x12.service;

import com.yt.ai.domain.translation.model.valobj.X12Transaction;
import java.util.*;

/** Functional confirmation is separate from transport delivery. Never treats a rejection as acceptance. */
public final class FunctionalAckPolicy {
    public record Transaction(String type,String control) {}
    public record Result(String functionalId,String groupControl,String status,String detail) {}
    private FunctionalAckPolicy() {}
    /** Earlier versions stored every matched AK9 outcome as ACK_RECEIVED. Interpret its saved evidence honestly. */
    public static String receiptStatus(String status,String detail) {
        if(!"ACK_RECEIVED".equals(status))return status;
        if(detail==null||!detail.matches("^AK9=[A-Z](;.*)?$"))return "ACK_UNVERIFIED";
        return switch(detail.charAt(4)) {
            case 'A' -> "ACK_RECEIVED";
            case 'E' -> "ACK_ACCEPTED_WITH_ERRORS";
            case 'P' -> "ACK_PARTIAL";
            case 'R','M','W','X' -> "ACK_REJECTED";
            default -> "ACK_UNVERIFIED";
        };
    }
    public static String control(String value) {
        if(value==null || !value.matches("[0-9]{1,32}"))throw new IllegalArgumentException("997控制号须为1至32位数字");
        return value.replaceFirst("^0+(?!$)","");
    }
    public static Result read(X12Transaction ack,List<Transaction> expected) {
        var ak1=ack.firstSegment("AK1");var ak9=ack.firstSegment("AK9");
        if(ak1==null||ak9==null||ack.findSegments("AK1").size()!=1||ack.findSegments("AK9").size()!=1)throw new IllegalArgumentException("997缺少AK1/AK9");
        String code=ak9.getElement(1);
        if(!Set.of("A","E","P","R","M","W","X").contains(code))throw new IllegalArgumentException("997 AK9状态无效");
        int total=number(ak9.getElement(2)),received=number(ak9.getElement(3)),accepted=number(ak9.getElement(4));
        if(accepted>received||received>total||total<1)throw new IllegalArgumentException("997 AK9数量矛盾");
        if(expected!=null&&total!=expected.size())throw new IllegalArgumentException("997 AK9单据总数与出站组不一致");
        var seen=new HashSet<String>();Transaction current=null;int detailed=0;boolean errors=false,rejected=false;
        for(var segment:ack.segments()) {
            if(segment.tag().equals("AK2")) {
                if(current!=null)throw new IllegalArgumentException("997 AK2缺少AK5");
                current=new Transaction(segment.getElement(1),control(segment.getElement(2)));
                if(!seen.add(current.type()+":"+current.control()))throw new IllegalArgumentException("997重复AK2");
                var selected=current;
                if(expected!=null&&expected.stream().noneMatch(t->t.type().equals(selected.type())&&control(t.control()).equals(selected.control())))
                    throw new IllegalArgumentException("997 AK2不属于原发送单据");
            } else if(segment.tag().equals("AK5")) {
                if(current==null)throw new IllegalArgumentException("997 AK5缺少AK2");
                String status=segment.getElement(1);
                if(!Set.of("A","E","R","M","W","X").contains(status))throw new IllegalArgumentException("997 AK5状态无效");
                errors|=status.equals("E");rejected|=!Set.of("A","E").contains(status);detailed++;current=null;
            }
        }
        if(current!=null||detailed>received)throw new IllegalArgumentException("997交易确认数量不一致");
        if(code.equals("A")&&(accepted!=total||rejected||errors))throw new IllegalArgumentException("997 AK9接受状态与AK5/数量矛盾");
        if(code.equals("E")&&(accepted!=total||rejected))throw new IllegalArgumentException("997 AK9带错误接受状态与AK5/数量矛盾");
        if(code.equals("P")&&accepted>=total)throw new IllegalArgumentException("997部分接受数量无效");
        if(Set.of("R","M","W","X").contains(code)&&accepted!=0)throw new IllegalArgumentException("997拒绝状态与接受数量矛盾");
        String status=Set.of("R","M","W","X").contains(code)?"ACK_REJECTED":code.equals("P")?"ACK_PARTIAL":code.equals("E")||errors?"ACK_ACCEPTED_WITH_ERRORS":"ACK_RECEIVED";
        return new Result(ak1.getElement(1),control(ak1.getElement(2)),status,"AK9="+code+"; included="+total+"; received="+received+"; accepted="+accepted+"; AK2="+detailed+(expected==null?"; legacy transaction snapshot unavailable":""));
    }
    private static int number(String value) {try {if(!value.matches("[0-9]{1,9}"))throw new IllegalArgumentException();return Integer.parseInt(value);}catch(Exception e){throw new IllegalArgumentException("997 AK9数量无效");}}
}
