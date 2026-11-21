package com.yt.ai.domain.mapping.service;

import com.yt.ai.domain.document.model.entity.PurchaseOrder;
import com.yt.ai.domain.translation.model.valobj.X12Transaction;

/** 850 事务集 ↔ 标准采购订单。第一期用声明式核心字段映射，伙伴差异后续用规则 JSON 覆盖。 */
public interface IPurchaseOrderMapping {

    PurchaseOrder toOrder(X12Transaction transaction);

    X12Transaction toAck855(PurchaseOrder order, String ackCode);
}
