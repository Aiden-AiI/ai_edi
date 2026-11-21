package com.yt.ai.domain.order855.service;

import com.yt.ai.domain.order855.model.OrderConfirmation;
import com.yt.ai.domain.translation.model.valobj.*;
import java.util.*;

/** Business validation after configurable mapping, independent of incoming JSON field names. */
public final class Order855MappedValidator {
    private Order855MappedValidator() {}
    public static OrderConfirmation validate(List<X12Segment> segments, X12Delimiters d) {
        var bak = one(segments, "BAK", null);
        var ref = one(segments, "REF", "IA");
        var td5 = one(segments, "TD5", null);
        var ctt = one(segments, "CTT", null);
        var amt = one(segments, "AMT", "TT");
        var items = new ArrayList<OrderConfirmation.Item>();
        X12Segment po1 = null; String shipDate = null;
        for (var segment : segments) {
            if (segment.tag().equals("PO1")) {
                if (po1 != null) items.add(item(po1, shipDate));
                po1 = segment; shipDate = null;
            } else if (segment.tag().equals("DTM") && segment.getElement(1).equals("017") && po1 != null) {
                if (shipDate != null) throw new IllegalArgumentException("商品循环不能有重复DTM017");
                shipDate = segment.getElement(2);
            }
        }
        if (po1 != null) items.add(item(po1, shipDate));
        var c = new OrderConfirmation(bak.getElement(2), bak.getElement(6), new OrderConfirmation.Details(items),
            new OrderConfirmation.Distributor(ref.getElement(2), bak.getElement(3), bak.getElement(4), td5.getElement(5)),
            new OrderConfirmation.Summary(amt.getElement(2), ctt.getElement(1)), bak.getElement(1), bak.getElement(5));
        new Order855Translator().translate(c, d); // Preserve dates, decimals, totals and the supported AC business contract.
        if (!segments.get(0).tag().equals("BAK")) throw new IllegalArgumentException("855业务段必须以BAK开始");
        return c;
    }
    private static X12Segment one(List<X12Segment> segments, String tag, String qualifier) {
        var values = segments.stream().filter(s -> s.tag().equals(tag) && (qualifier == null || s.getElement(1).equals(qualifier))).toList();
        if (values.size() != 1) throw new IllegalArgumentException("855需要且只能有一个" + tag + (qualifier == null ? "" : qualifier));
        return values.get(0);
    }
    private static OrderConfirmation.Item item(X12Segment po1, String shipDate) {
        String seller = "", buyer = "";
        for (int i = 6; i < po1.size(); i += 2) {
            if (po1.getElement(i).equals("VP")) seller = po1.getElement(i + 1);
            if (po1.getElement(i).equals("BP")) buyer = po1.getElement(i + 1);
        }
        return new OrderConfirmation.Item(seller, po1.getElement(4), po1.getElement(3), shipDate, po1.getElement(2), buyer, po1.getElement(1));
    }
}
