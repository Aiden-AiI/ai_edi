package com.yt.ai.types.paging;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/** A bounded window and stable descending position; scope prevents cursor reuse across filters. */
public record ArchiveCursor(long since,long until,Long time,String id) {
    public static final long MAX_WINDOW=31L*86400000;
    private static String fingerprint(String scope) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(scope.getBytes(StandardCharsets.UTF_8))); }
        catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    public static String scope(Object... values) {
        var out=new StringBuilder();for(Object value:values){String s=Objects.toString(value,"");out.append(s.length()).append(':').append(s);}return out.toString();
    }
    public static ArchiveCursor parse(String token,String scope,Long since,Long until) {
        long end=until==null?System.currentTimeMillis():until, start=since==null?Math.max(0,end-MAX_WINDOW):since;
        Long time=null;String id=null;
        if(token!=null&&!token.isEmpty()) {
            try {
                if(token.length()>512)throw new IllegalArgumentException();
                var parts=new String(Base64.getUrlDecoder().decode(token),StandardCharsets.UTF_8).split("\\|",-1);
                if(parts.length!=6||!parts[0].equals("1")||!parts[5].equals(fingerprint(scope)))throw new IllegalArgumentException();
                start=Long.parseLong(parts[1]);end=Long.parseLong(parts[2]);time=Long.parseLong(parts[3]);id=parts[4];
                if(!id.matches("[A-Za-z0-9_-]{1,64}")||(since!=null&&since!=start)||(until!=null&&until!=end))throw new IllegalArgumentException();
            } catch(RuntimeException e){throw new IllegalArgumentException("分页位置无效或筛选条件已改变，请从第一页查询");}
        }
        if(start<0||end<start||end-start>MAX_WINDOW||(time!=null&&(time<start||time>end)))throw new IllegalArgumentException("查询时间范围最多31天");
        return new ArchiveCursor(start,end,time,id);
    }
    public String next(long timestamp,String lastId,String scope) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(("1|"+since+"|"+until+"|"+timestamp+"|"+lastId+"|"+fingerprint(scope)).getBytes(StandardCharsets.UTF_8));
    }
    public static String prefix(String term){return term.replace("!","!!").replace("%","!%").replace("_","!_")+"%";}
}
