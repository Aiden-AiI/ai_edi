package com.yt.ai.domain.inventory846.service;

import java.util.*;

/**
 * Partner-specific inventory mapping, stored with the workflow rather than the partner envelope.
 */
public record Inventory846Profile(
        String sku,
        String description,
        String quantity,
        String price,
        String retailPrice,
        String vendor,
        Map<String, String> warehouses) {
    public static Inventory846Profile sample() {
        var sites = new LinkedHashMap<String, String>();
        for (String site : List.of("Atlanta", "California", "Illinois", "New Jersey"))
            sites.put(site, site);
        return new Inventory846Profile(
                "aces_part_name",
                "description",
                "stock_qty",
                "price",
                "Retail Price",
                "A-Premium",
                sites);
    }

    public Inventory846Profile {
        for (String column : new String[] {sku, description, quantity, price, retailPrice})
            if (column == null || column.isBlank() || column.length() > 80)
                throw new IllegalArgumentException("846映射列名须为1至80个字符");
        if (vendor == null || vendor.isBlank() || vendor.length() > 80)
            throw new IllegalArgumentException("846品牌须为1至80个字符");
        if (warehouses == null || warehouses.size() > 32)
            throw new IllegalArgumentException("最多32个仓库标志列");
        warehouses = Collections.unmodifiableMap(new LinkedHashMap<>(warehouses));
        for (var entry : warehouses.entrySet())
            if (entry.getKey() == null
                    || entry.getValue() == null
                    || entry.getKey().isBlank()
                    || entry.getKey().length() > 80
                    || entry.getValue().isBlank()
                    || entry.getValue().length() > 80)
                throw new IllegalArgumentException("仓库列名及代码须为1至80个字符");
    }

    public Set<String> columns() {
        var columns = new LinkedHashSet<>(List.of(sku, description, quantity, price, retailPrice));
        columns.addAll(warehouses.keySet());
        return columns;
    }
}
