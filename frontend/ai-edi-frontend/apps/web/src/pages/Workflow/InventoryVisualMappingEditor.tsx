import { useLayoutEffect, useMemo, useRef, useState } from "react"
import { Input } from "@workspace/ui/components/input"
import { Field, Feedback } from "@/components/common/Controls"
import type { InventoryProfile } from "@/services/inventory846"
import { MappingDrag, MappingDropRow, MappingFieldButton } from "./MappingDrag"
import type { MappingNode } from "./mappingTree"
import "./mapping-editor.css"

const fieldTargets = [
  ["sku", "LIN.LIN05", "商品编码 · VP"],
  ["description", "PID.PID05", "商品描述"],
  ["quantity", "QTY.QTY02", "库存数量 · QTY01=33"],
  ["price", "LIN.LIN13", "供货价格 · VC"],
  ["retailPrice", "CTP.CTP03", "零售价格 · RS"],
] as const
const namespace = "http://arc.cdata.com/ns/flatfileconnector"
export function inventorySourceColumns(text: string) {
  if (text.length > 262144 || /<!DOCTYPE|<!ENTITY/i.test(text))
    throw new Error("来源XML最大256KiB，不允许DTD或实体声明")
  const doc = new DOMParser().parseFromString(text, "application/xml")
  const rows = Array.from(doc.documentElement.children)
  if (
    doc.querySelector("parsererror") ||
    doc.documentElement.tagName !== "Items" ||
    !rows.length ||
    rows.some((r) => r.tagName !== "data")
  )
    throw new Error("请上传CSV节点生成的Items/data XML")
  const fields = Array.from(rows[0].children)
  if (!fields.length || fields.length > 128)
    throw new Error("来源需包含1至128列")
  const columns = fields.map((field) => {
    if (field.children.length) throw new Error("库存列不能包含嵌套对象")
    const name = field.getAttributeNS(namespace, "column") || field.tagName
    if (!name.trim() || name.length > 80)
      throw new Error("来源列名须为1至80个字符")
    return { name, value: field.textContent || "" }
  })
  if (new Set(columns.map((c) => c.name)).size !== columns.length)
    throw new Error("来源列名重复")
  return columns
}
function node(id: string, label: string, value = ""): MappingNode {
  return {
    id,
    label,
    path: id,
    scope: "DETAIL",
    kind: "string",
    value,
    children: [],
  }
}

/** Visual editing of the real streaming profile; target structure is owned by the 846 converter. */
export function InventoryVisualMappingEditor({
  profile,
  onChange,
  busy,
}: {
  profile: InventoryProfile
  onChange: (profile: InventoryProfile) => void
  busy: boolean
}) {
  const [sample, setSample] = useState<{
    name: string
    columns: { name: string; value: string }[]
  }>()
  const [chosen, setChosen] = useState("")
  const [error, setError] = useState("")
  const [paths, setPaths] = useState<string[]>([])
  const box = useRef<HTMLDivElement>(null)
  const sources = useRef(new Map<string, HTMLDivElement>())
  const targets = useRef(new Map<string, HTMLDivElement>())
  const columns = useMemo(
    () =>
      sample?.columns ||
      Array.from(
        new Set([
          ...fieldTargets.map(([key]) => profile[key]),
          ...Object.keys(profile.warehouses),
        ])
      ).map((name) => ({ name, value: "" })),
    [sample, profile]
  )
  const mappings = useMemo(
    () => [
      ...fieldTargets.map(([key, target, label]) => ({
        id: key,
        target,
        label,
        column: profile[key],
        note: "COPY",
      })),
      ...Object.entries(profile.warehouses).map(([column, code]) => ({
        id: "warehouse:" + column,
        target: "REF.REF02",
        label: "仓库 " + code,
        column,
        note: "列值=1 → REF*WS*" + code + "；0不输出",
      })),
    ],
    [profile]
  )
  useLayoutEffect(() => {
    const measure = () => {
      const bounds = box.current?.getBoundingClientRect()
      if (!bounds) return
      setPaths(
        mappings.flatMap((mapping) => {
          const s = sources.current.get(mapping.column)?.getBoundingClientRect()
          const t = targets.current.get(mapping.id)?.getBoundingClientRect()
          if (!s || !t) return []
          const x1 = s.right - bounds.left,
            y1 = s.top + s.height / 2 - bounds.top
          const x2 = t.left - bounds.left,
            y2 = t.top + t.height / 2 - bounds.top
          return [`M${x1} ${y1} C${x1 + 40} ${y1},${x2 - 40} ${y2},${x2} ${y2}`]
        })
      )
    }
    measure()
    const observer = new ResizeObserver(measure)
    if (box.current) observer.observe(box.current)
    const current = box.current
    current?.addEventListener("scroll", measure, true)
    return () => {
      observer.disconnect()
      current?.removeEventListener("scroll", measure, true)
    }
  }, [columns, mappings])
  const connect = (source: MappingNode, target: MappingNode) => {
    if (busy) return
    setError("")
    if (target.id.startsWith("warehouse:")) {
      const old = target.id.slice("warehouse:".length)
      if (
        source.path !== old &&
        Object.hasOwn(profile.warehouses, source.path)
      ) {
        setError("该来源列已映射到仓库，请先调整仓库配置")
        return
      }
      onChange({
        ...profile,
        warehouses: Object.fromEntries(
          Object.entries(profile.warehouses).map(([key, value]) => [
            key === old ? source.path : key,
            value,
          ])
        ),
      })
    } else {
      const key = fieldTargets.find(([field]) => field === target.id)?.[0]
      if (!key) return
      onChange({ ...profile, [key]: source.path })
    }
    setChosen("")
  }
  return (
    <section className="space-y-3" aria-label="846可视化字段映射">
      <Feedback error={error} />
      <p className="text-sm text-muted-foreground">
        Items/data逐商品映射到846业务段。拖拽字段或依次点击来源、目标即可改连线；品牌固定值及仓库代码在下方编辑。
      </p>
      <div className="map-templates">
        <Field label="来源模板 · CSV → Items/data XML">
          <Input
            aria-label="上传846来源模板"
            type="file"
            accept=".xml"
            disabled={busy}
            onChange={async (event) => {
              const file = event.target.files?.[0]
              if (!file) return
              try {
                if (file.size > 262144)
                  throw new Error("来源XML最大256KiB，请使用小样本")
                const result = inventorySourceColumns(await file.text())
                setSample({ name: file.name, columns: result })
                setChosen("")
                setError("")
              } catch (e) {
                setError(e instanceof Error ? e.message : "模板读取失败")
              }
            }}
          />
          <p className="map-template-name">
            {sample?.name ||
              "根据当前配置显示字段结构，无样本值；可上传CSV节点的XML查看实际字段"}
          </p>
        </Field>
        <div className="map-template-arrow" aria-hidden="true">
          →
        </div>
        <div>
          <strong className="text-sm">目标模板 · X12Business / 846</strong>
          <p className="map-template-name">
            LIN / PID / CTP / QTY / REF；结构由846执行器固定，来源映射可编辑。
          </p>
          <p className="text-xs text-muted-foreground">
            模板样本仅在本次编辑中查看，保存的是字段映射配置。
          </p>
        </div>
      </div>
      <MappingDrag onConnect={connect} onActive={() => setChosen("")}>
        <div className="map-canvas" ref={box}>
          <div className="map-tree" aria-label="846来源字段树">
            <div className="map-row map-group px-3">
              Items / data · 商品循环
            </div>
            {columns.map((column) => (
              <MappingDropRow
                key={column.name}
                node={node(column.name, column.name)}
                side="source"
                rowRef={(el) => {
                  if (el) sources.current.set(column.name, el)
                  else sources.current.delete(column.name)
                }}
                className={
                  "map-row px-3 " + (chosen === column.name ? "map-active" : "")
                }
              >
                <MappingFieldButton
                  node={node(column.name, column.name)}
                  side="source"
                  disabled={busy}
                  className="map-field"
                  aria-label={"选择846来源 " + column.name}
                  onClick={() => setChosen(column.name)}
                >
                  <span className="map-field-name">{column.name}</span>
                  <span className="map-type">{column.value}</span>
                </MappingFieldButton>
                <span className="map-socket" />
              </MappingDropRow>
            ))}
          </div>
          <div className="map-gutter" />
          <div className="map-tree" aria-label="846目标字段树">
            <div className="map-row map-group px-3">
              X12Business · 每商品业务段
            </div>
            {mappings.map((mapping) => (
              <MappingDropRow
                key={mapping.id}
                node={node(mapping.id, mapping.target)}
                side="target"
                rowRef={(el) => {
                  if (el) targets.current.set(mapping.id, el)
                  else targets.current.delete(mapping.id)
                }}
                className="map-row map-connected px-3"
              >
                <span className="map-socket" />
                <MappingFieldButton
                  node={node(mapping.id, mapping.target)}
                  side="target"
                  className="map-field"
                  disabled={busy}
                  aria-label={"映射846目标 " + mapping.label}
                  onClick={() => {
                    if (chosen)
                      connect(
                        node(chosen, chosen),
                        node(mapping.id, mapping.target)
                      )
                  }}
                >
                  <span className="map-field-name">
                    {mapping.target} · {mapping.label}
                  </span>
                  <span className="map-assignment">
                    {mapping.column} → {mapping.target} · {mapping.note}
                  </span>
                  {sample &&
                    !columns.some((c) => c.name === mapping.column) && (
                      <span className="text-xs text-destructive">
                        来源模板缺少该列
                      </span>
                    )}
                </MappingFieldButton>
              </MappingDropRow>
            ))}
            <div className="map-row px-3">
              <span className="map-field text-sm">
                LIN.LIN09 ← 固定值 {profile.vendor}（VB）
              </span>
            </div>
            <div className="map-row px-3">
              <span className="map-field text-xs text-muted-foreground">
                BIA头信息、限定符及CTT商品计数由执行器生成。
              </span>
            </div>
          </div>
          <svg className="map-lines" aria-label="846字段映射连线">
            {paths.map((path, i) => (
              <path
                key={i}
                d={path}
                fill="none"
                stroke="currentColor"
                strokeWidth={1.5}
              />
            ))}
          </svg>
        </div>
      </MappingDrag>
    </section>
  )
}
