import type { ShipmentNotice, ShipmentProgress } from "@/services/order856"
import { DataTable } from "@/components/common/DataTable"

export function ShipmentProgressLabel({
  progress,
}: {
  progress?: ShipmentProgress
}) {
  if (!progress) return <span className="text-muted-foreground">无法核对</span>
  const complete = progress.status === "COMPLETE"
  const warning = ["UNKNOWN", "EXCEPTION"].includes(progress.status)
  return (
    <span
      className={
        complete
          ? "text-emerald-700"
          : warning
            ? "text-amber-700"
            : "text-muted-foreground"
      }
    >
      {complete ? "✓ " : warning ? "⚠ " : "◷ "}
      {progress.status === "UNKNOWN" &&
      progress.issues.includes("未找到同伙伴、同测试/生产环境的850订单")
        ? "未关联订单"
        : progress.label}
    </span>
  )
}

export function ShipmentDetails({
  shipment,
  progress,
}: {
  shipment?: ShipmentNotice
  progress?: ShipmentProgress
}) {
  const rows =
    shipment?.packages.flatMap((pack) =>
      pack.items.map((item, index) => ({
        ...item,
        id: `${pack.number}:${index}`,
        package: pack.number,
        trackingNumber: pack.trackingNumber,
        carrier: pack.carrier,
        shipDate: pack.shipDate,
      }))
    ) || []
  return (
    <div className="space-y-4">
      <div>
        <h4 className="mb-2 font-medium">本次发货明细</h4>
        <p className="mb-2 text-sm text-muted-foreground">
          ASN日期：{shipment?.asnDate || "—"} ·{" "}
          {shipment?.usageIndicator === "T" ? "测试报文" : "生产报文"} ·{" "}
          {shipment?.packages.length || 0} 个包裹
        </p>
        {shipment?.error && (
          <p className="text-sm text-amber-700">{shipment.error}</p>
        )}
        <DataTable
          showLabel={false}
          label="本次发货明细"
          rows={rows}
          columns={[
            { accessorKey: "package", header: "包裹" },
            { accessorKey: "sku", header: "买方SKU" },
            { accessorKey: "part", header: "商品编码" },
            { accessorKey: "quantity", header: "本次发货数量" },
            { accessorKey: "unit", header: "单位" },
            { accessorKey: "carrier", header: "承运商" },
            { accessorKey: "trackingNumber", header: "物流单号" },
            { accessorKey: "shipDate", header: "发货日期" },
          ]}
          sortable={false}
        />
      </div>
      <div>
        <h4 className="mb-2 font-medium">
          订单累计发货 · <ShipmentProgressLabel progress={progress} />
        </h4>
        <p className="mb-2 text-sm text-muted-foreground">
          按内部系统已提交的 {progress?.notices || 0} 次唯一 ASN
          累计，与原始850订购数量核对；AS2回传状态单独展示。相同SKU、商品编码和单位的订购行合并统计。
        </p>
        {progress?.issues.map((issue) => (
          <p key={issue} className="mb-1 text-sm text-amber-700">
            ⚠ {issue}
          </p>
        ))}
        <DataTable
          showLabel={false}
          label="订单累计发货明细"
          rows={progress?.lines || []}
          columns={[
            { accessorKey: "sku", header: "买方SKU" },
            { accessorKey: "part", header: "商品编码" },
            { accessorKey: "unit", header: "单位" },
            { accessorKey: "ordered", header: "订购数量" },
            { accessorKey: "shipped", header: "累计已发" },
            { accessorKey: "remaining", header: "剩余待发" },
            {
              accessorKey: "overShipped",
              header: "超发数量",
              cell: ({ row }) => (
                <span
                  className={
                    row.original.overShipped > 0 ? "text-amber-700" : ""
                  }
                >
                  {row.original.overShipped}
                </span>
              ),
            },
          ]}
          sortable={false}
        />
      </div>
    </div>
  )
}
