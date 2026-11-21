package com.yt.ai.types.enums;

/** Human evidence is required by the API before choosing either outcome. */
public enum OrderResolution {
    DELIVERED(OrderJobState.SYNCED,"RECONCILED_DELIVERED"),
    NOT_DELIVERED(OrderJobState.ERROR,"RECONCILED_NOT_DELIVERED");
    private final OrderJobState state;
    private final String auditState;
    OrderResolution(OrderJobState state,String auditState){this.state=state;this.auditState=auditState;}
    public String state(){return state.name();}
    public String auditState(){return auditState;}
    public static OrderResolution fromConfirmedDelivery(boolean delivered){return delivered?DELIVERED:NOT_DELIVERED;}
}
