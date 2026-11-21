import { useState } from "react"
import { Button } from "@workspace/ui/components/button"
import { Input } from "@workspace/ui/components/input"
import { Feedback, Loading } from "@/components/common/Controls"
import { useAction, useRemote } from "@/hooks/useRemote"
import { InventoryVisualMappingEditor } from "./InventoryVisualMappingEditor"
import {
  inventoryApi,
  type InventoryConfig,
  type InventoryProfile,
} from "@/services/inventory846"
function warehouseMapping(text: string): Record<string, string> {
  const value: unknown = JSON.parse(text)
  if (
    !value ||
    Array.isArray(value) ||
    typeof value !== "object" ||
    Object.values(value).some((v) => typeof v !== "string")
  )
    throw new Error("仓库映射必须为JSON对象，值为字符串")
  return value as Record<string, string>
}
export function InventoryMappingPanel({
  partner,
  port,
  onSaved,
}: {
  partner: string
  port: string
  onSaved: () => void
}) {
  const remote = useRemote(partner + ":inventory-mapping", () =>
    inventoryApi.config(partner)
  )
  const [draft, setDraft] = useState<InventoryConfig | null>(null),
    [warehouses, setWarehouses] = useState<string | null>(null)
  const action = useAction(),
    value = draft || remote.data
  let warehouseError = ""
  if (warehouses !== null) {
    try {
      warehouseMapping(warehouses)
    } catch {
      warehouseError =
        "仓库映射必须为JSON对象，值为字符串；请修正后继续配置或保存"
    }
  }
  if (!value)
    return remote.loading ? <Loading /> : <Feedback error={remote.error} />
  if (port === "CSV")
    return (
      <section className="space-y-3">
        <h3 className="font-medium">CSV → XML</h3>
        <p>
          UTF-8（支持BOM）· 逗号分隔 · 首行为列名 ·
          支持带引号的逗号、换行和双引号。
        </p>
        <p className="muted">
          逐行生成 Items/data XML；空格替换为下划线，原列名保存在
          flatfile:column 属性中。每行最多1MiB字符、最多128列。
        </p>
        <p className="muted">
          后续MAP需要的列：
          {Object.values(value.profile)
            .filter((v) => typeof v === "string")
            .slice(0, 5)
            .join("、")}
          。仓库列配置在MAP节点。
        </p>
      </section>
    )
  const fields: [keyof Omit<InventoryProfile, "warehouses">, string, string][] =
    [
      ["sku", "商品编码", "LIN05 VP"],
      ["description", "商品描述", "PID05"],
      ["quantity", "可用库存", "QTY02（限定符33）"],
      ["price", "供货价格", "LIN13 VC（伙伴样例约定）"],
      ["retailPrice", "零售价格", "CTP03"],
      ["vendor", "品牌固定值", "LIN09 VB"],
    ]
  return (
    <section className="space-y-4">
      <Feedback
        error={remote.error || action.error || warehouseError}
        notice={action.notice}
      />
      <p className="muted">
        来源：CSV节点的 Items/data
        XML；目标：X12Business段模型XML。字段映射保存在该伙伴的846工作流，修改仅影响后续接收的文件。
      </p>
      <InventoryVisualMappingEditor
        profile={value.profile}
        busy={action.busy || !!warehouseError}
        onChange={(profile) => {
          setDraft({ ...value, profile })
          setWarehouses(null)
        }}
      />
      <div className="grid gap-3 md:grid-cols-2">
        {fields.map(([key, label, target]) => (
          <label key={key} className="space-y-1">
            <span>
              {label} → {target}
            </span>
            <Input
              value={value.profile[key]}
              onChange={(e) =>
                setDraft({
                  ...value,
                  profile: { ...value.profile, [key]: e.target.value },
                })
              }
            />
          </label>
        ))}
      </div>
      <label className="block space-y-1">
        <span>仓库可用标志映射（CSV列名 → REF*WS仓库代码）</span>
        <textarea
          className="min-h-36 w-full rounded border p-3 font-mono"
          value={
            warehouses ?? JSON.stringify(value.profile.warehouses, null, 2)
          }
          onChange={(e) => {
            const text = e.target.value
            setWarehouses(text)
            try {
              setDraft({
                ...value,
                profile: {
                  ...value.profile,
                  warehouses: warehouseMapping(text),
                },
              })
            } catch {
              /* Preserve invalid input until it is corrected. */
            }
          }}
        />
      </label>
      <p className="muted">
        仓库列必须为0或1，1才生成REF*WS。库存数量取{value.profile.quantity}
        列；不会把仓库标志当成数量。LIN01=1，UP/BP留一个空格，BC留空，CC=0，CTT两项均为商品条数，保持样例约定。
      </p>
      <Button
        disabled={action.busy}
        onClick={() =>
          void action.run(async () => {
            const sites = JSON.parse(
              warehouses ?? JSON.stringify(value.profile.warehouses)
            ) as Record<string, string>
            if (
              !sites ||
              Array.isArray(sites) ||
              typeof sites !== "object" ||
              Object.values(sites).some((v) => typeof v !== "string")
            )
              throw new Error("仓库映射必须为JSON对象，值为字符串")
            const saved = await inventoryApi.save(partner, {
              ...value,
              profile: { ...value.profile, warehouses: sites },
            })
            setDraft(saved)
            onSaved()
          }, "846映射已保存")
        }
      >
        保存846映射
      </Button>
    </section>
  )
}
