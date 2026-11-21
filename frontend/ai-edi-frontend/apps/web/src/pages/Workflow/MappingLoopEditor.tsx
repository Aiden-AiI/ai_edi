import { useState } from "react"
import { Button } from "@workspace/ui/components/button"
import { Field } from "@/components/common/Controls"
import type { MappingConfig } from "@/types/mapping"
import type { MappingNode } from "./mappingTree"
export function MappingLoopEditor({
  draft,
  sources,
  targets,
  onChange,
}: {
  draft: MappingConfig
  sources: MappingNode[]
  targets: MappingNode[]
  onChange: (config: MappingConfig) => void
}) {
  const [from, setFrom] = useState(""),
    [to, setTo] = useState("")
  const loops = sources.filter((n) => n.children.length && n.fullPath),
    arrays = targets.filter(
      (n) =>
        n.children.length && (n.kind === "array" || n.id.startsWith("LOOP:"))
    )
  const source =
      from ||
      draft.sourceLoop ||
      loops.find((n) => n.label === "PO1Loop")?.fullPath ||
      "",
    target = to || draft.detailPath || ""
  if (draft.loops?.length)
    return (
      <details className="map-loop-editor">
        <summary>嵌套数组与循环映射 · 包裹 → 商品</summary>
        <p>父级循环先执行；商品在各自包裹内独立映射，HL编号由856规则生成。</p>
        {draft.loops.map((loop, index) => (
          <div key={loop.id} className="map-loop-controls">
            <strong>
              {loop.id} · 父级 {loop.parent || "报文根"}
            </strong>
            <Field label={loop.id + " 来源循环"}>
              <input
                className="h-9 w-full rounded border px-2"
                aria-label={loop.id + " 来源循环"}
                value={loop.source}
                onChange={(e) =>
                  onChange({
                    ...draft,
                    loops: draft.loops!.map((l, i) =>
                      i === index ? { ...l, source: e.target.value } : l
                    ),
                  })
                }
              />
            </Field>
            <Field label={loop.id + " 目标数组"}>
              <input
                className="h-9 w-full rounded border px-2"
                aria-label={loop.id + " 目标数组"}
                value={loop.target}
                onChange={(e) =>
                  onChange({
                    ...draft,
                    loops: draft.loops!.map((l, i) =>
                      i === index ? { ...l, target: e.target.value } : l
                    ),
                  })
                }
              />
            </Field>
          </div>
        ))}
      </details>
    )
  return (
    <details
      className="map-loop-editor"
      open={!draft.sourceLoop && !!draft.template && !!draft.detailPath}
    >
      <summary>
        数组与循环映射
        {draft.detailPath
          ? " · " + (draft.sourceLoop || "PO1Loop") + " → " + draft.detailPath
          : ""}
      </summary>
      <p className="text-xs text-muted-foreground">
        重复的 PO1Loop / PO1
        等来源对象，每次生成一个目标数组元素，再映射元素中的字段。也可直接拖拽来源对象到目标数组。
      </p>
      {draft.template ? (
        <div className="map-loop-controls">
          <Field label="来源循环节点">
            <select
              aria-label="来源循环节点"
              className="h-9 w-full rounded border bg-background px-2 text-sm"
              value={source}
              onChange={(e) => setFrom(e.target.value)}
            >
              <option value="">选择来源对象</option>
              {loops.map((n) => (
                <option key={n.id} value={n.fullPath}>
                  {n.label} · {n.fullPath}
                </option>
              ))}
            </select>
          </Field>
          <Field label="目标对象数组">
            <select
              aria-label="目标对象数组"
              className="h-9 w-full rounded border bg-background px-2 text-sm"
              value={target}
              onChange={(e) => setTo(e.target.value)}
            >
              <option value="">选择目标数组</option>
              {arrays.map((n) => (
                <option
                  key={n.id}
                  value={
                    n.id.startsWith("LOOP:")
                      ? n.path
                      : n.scope === "DETAIL"
                        ? draft.detailPath + "." + n.path
                        : n.path
                  }
                >
                  {n.label} · {n.path}
                </option>
              ))}
            </select>
          </Field>
          <Button
            variant="outline"
            disabled={!source || !target}
            onClick={() =>
              onChange({ ...draft, sourceLoop: source, detailPath: target })
            }
          >
            应用循环
          </Button>
        </div>
      ) : (
        <p className="text-xs">
          默认订单模板：PO1Loop → yt_order_detail；多商品自动生成数组。
        </p>
      )}
      <p className="text-xs text-muted-foreground">
        字符串/数字数组可直接映射叶子字段，系统使用 ARRAY_TEXT /
        ARRAY_NUMBER。当前支持一个主循环。
      </p>
    </details>
  )
}
