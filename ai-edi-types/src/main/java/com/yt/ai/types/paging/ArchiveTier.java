package com.yt.ai.types.paging;

/** Explicit list scope; callers cannot interpolate table names. */
public enum ArchiveTier {
    ACTIVE, HISTORY;
    public static ArchiveTier parse(String value) {
        try{return value==null?ACTIVE:valueOf(value);}
        catch(IllegalArgumentException error){throw new IllegalArgumentException("记录范围须为ACTIVE或HISTORY");}
    }
}
