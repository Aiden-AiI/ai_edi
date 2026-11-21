package com.yt.ai.types.enums;

import java.util.Set;

/** Existing persisted/wire names; unknown historical values remain non-dispatchable. */
public enum OrderJobState {
    READY, PAUSED, DISPATCHING, SYNCED, ERROR, UNCONFIRMED;
    private static final Set<String> DISPATCHABLE=Set.of(READY.name(),PAUSED.name(),ERROR.name());
    private static final Set<String> REVIEWABLE=Set.of(UNCONFIRMED.name(),DISPATCHING.name());
    public static boolean dispatchable(String state){return state!=null&&DISPATCHABLE.contains(state);}
    public static boolean reviewable(String state){return state!=null&&REVIEWABLE.contains(state);}
    public static OrderJobState delivery(boolean success,boolean uncertain){return success?SYNCED:uncertain?UNCONFIRMED:ERROR;}
}
