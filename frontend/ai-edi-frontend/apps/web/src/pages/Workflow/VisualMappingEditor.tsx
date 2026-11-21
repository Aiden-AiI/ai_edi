import { useCallback, useLayoutEffect, useMemo, useRef, useState } from "react"
import { Button } from "@workspace/ui/components/button"
import { Input } from "@workspace/ui/components/input"
import { Field, Feedback } from "@/components/common/Controls"
import { useAction } from "@/hooks/useRemote"
import { mappingApi } from "@/services/mapping"
import type { MappingConfig, MappingRule } from "@/types/mapping"
import {
  adoptTarget,
  buildRule,
  flattenTree,
  parseTarget,
  sourceTree,
  targetTree,
} from "./mappingTree"
import type { MappingNode } from "./mappingTree"
import "./mapping-editor.css"
import { MappingDrag, MappingDropRow, MappingFieldButton } from "./MappingDrag"
import { MappingConditionEditor } from "./MappingConditionEditor"
import { MappingLoopEditor } from "./MappingLoopEditor"
export function VisualMappingEditor({
  partner,
  draft,
  onChange,
  onSample,
  onTest,
  busy,
  workflow = "850",
}: {
  workflow?: string
  partner: string
  draft: MappingConfig
  onChange: (c: MappingConfig) => void
  onSample: (file: File) => void
  onTest: () => void
  busy: boolean
}) {
  const action = useAction(),
    [sourceSearch, setSourceSearch] = useState(""),
    [targetSearch, setTargetSearch] = useState(""),
    [collapsed, setCollapsed] = useState<Set<string>>(new Set()),
    [chosen, setChosen] = useState<MappingNode>(),
    [selected, setSelected] = useState<string>(),
    [notice, setNotice] = useState(""),
    [error, setError] = useState(""),
    [dragging, setDragging] = useState(false),
    [paths, setPaths] = useState<{ id: string; d: string; loop: boolean }[]>([])
  const box = useRef<HTMLDivElement>(null),
    sources = useRef(new Map<string, HTMLDivElement>()),
    targets = useRef(new Map<string, HTMLDivElement>()),
    panes = useRef(new Map<string, HTMLDivElement>())
  const measureFrame = useRef(0)
  const source = useMemo(
    () => sourceTree(draft.sourceTemplate || "", draft.sourceLoop, draft.loops),
    [draft.sourceTemplate, draft.sourceLoop, draft.loops]
  )
  const fallback = useMemo(() => {
    const order: Record<string, unknown> = {
      order_id: "",
      order_type: "",
      distributor_id: "",
      order_date: "",
      yt_distributor_info: {
        order_id: "",
        distributor_id: "",
        supplier_id: "",
        ship_no_later: "",
        ship_via: "",
        contact_name: "",
        contact_phone: "",
        contact_email: "",
        store_name: "",
        store_id: "",
      },
      yt_shipping_info: {
        order_id: "",
        distributor_id: "",
        recipient_name: "",
        recipient_id: "",
        recipient_delivery_contact: "",
        recipient_phone: "",
        address_line1: "",
        address_line2: "",
        city: "",
        province: "",
        postal_code: "",
        country: "",
      },
      yt_order_detail: {
        order_id: "",
        distributor_id: "",
        line_number: "",
        distributor_sku: "",
        aces_part_name: "",
        quantity: "",
        unit_of_measure: "",
        unit_price: "",
        description: "",
      },
      yt_supplier_info: {
        order_id: "",
        distributor_id: "",
        supplier_name: "",
        supplier_number: "",
        delivery_contact: "",
        phone: "",
        address_line1: "",
        address_line2: "",
        city: "",
        province: "",
        postal_code: "",
        country: "",
      },
    }
    for (const r of draft.rules) {
      let node =
        r.scope === "DETAIL"
          ? (order.yt_order_detail as Record<string, unknown>)
          : order
      const parts = r.target.split(".")
      parts.slice(0, -1).forEach((k) => {
        if (!node[k] || typeof node[k] !== "object") node[k] = {}
        node = node[k] as Record<string, unknown>
      })
      node[parts.at(-1)!] = ""
    }
    return order
  }, [draft.rules])
  const target = useMemo(
    () =>
      draft.template
        ? targetTree(draft.template, draft.detailPath, draft.loops)
        : [
            {
              id: "ORDER:ROOT",
              label: "yt_order",
              path: "",
              scope: "ORDER" as const,
              kind: "object" as const,
              value: "",
              children: targetTree(fallback, "yt_order_detail"),
            },
          ],
    [draft.template, draft.detailPath, draft.loops, fallback]
  )
  const sourceFields = useMemo(() => flattenTree(source), [source])
  const ruleByTarget = useMemo(
    () => new Map(draft.rules.map((r) => [r.scope + ":" + r.target, r])),
    [draft.rules]
  )
  const targetFields = useMemo(() => flattenTree(target), [target]),
    rule = draft.rules.find((r) => r.scope + ":" + r.target === selected)
  function update(config: MappingConfig) {
    setError("")
    onChange(config)
  }
  function connect(s: MappingNode, t: MappingNode) {
    try {
      if (s.children?.length) {
        if (draft.loops?.length)
          throw new Error(
            "嵌套循环请在数组与循环映射中修改；字段连线请选择叶子字段"
          )
        if (!draft.template) throw new Error("请先上传目标模板，再配置循环")
        if (!["object", "array"].includes(t.kind) || !t.children.length)
          throw new Error("循环需连接到含字段的对象或数组")
        const path = t.id.startsWith("LOOP:")
          ? t.path
          : t.scope === "DETAIL"
            ? draft.detailPath + "." + t.path
            : t.path
        update({
          ...draft,
          detailPath: path,
          sourceLoop: s.fullPath || "PO1Loop",
        })
        setNotice("循环已连接：" + (s.fullPath || "PO1Loop") + " → " + path)
        return
      }
      if (s.children.length) throw new Error("请选择来源字段")
      const next = buildRule(s, t),
        existing = draft.rules.findIndex(
          (r) => r.scope === next.scope && r.target === next.target
        )
      if (existing < 0 && draft.rules.length >= 128)
        throw new Error("字段规则最多128条")
      update({
        ...draft,
        rules:
          existing < 0
            ? [...draft.rules, next]
            : draft.rules.map((r, i) => (i === existing ? next : r)),
      })
      setSelected(next.scope + ":" + next.target)
      setNotice("已连接：" + s.path + " → " + t.path)
      setChosen(undefined)
    } catch (e) {
      setError(e instanceof Error ? e.message : "映射失败")
    }
  }

  function patch(patch: Partial<MappingRule>) {
    if (rule)
      update({
        ...draft,
        rules: draft.rules.map((r) => (r === rule ? { ...r, ...patch } : r)),
      })
  }
  function remove() {
    if (rule) {
      update({ ...draft, rules: draft.rules.filter((r) => r !== rule) })
      setSelected(undefined)
      setNotice("已移除字段映射")
    }
  }
  const measure = useCallback(() => {
    const frame = box.current?.getBoundingClientRect()
    if (!frame) return
    const result: { id: string; d: string; loop: boolean }[] = [],
      left = panes.current.get("source")?.getBoundingClientRect(),
      right = panes.current.get("target")?.getBoundingClientRect()
    function line(
      id: string,
      sourceId: string,
      targetId: string,
      loop = false
    ) {
      const a = sources.current
          .get(sourceId)
          ?.querySelector(".map-socket")
          ?.getBoundingClientRect(),
        b = targets.current
          .get(targetId)
          ?.querySelector(".map-socket")
          ?.getBoundingClientRect()
      if (!a || !b || !left || !right) return
      const ay = a.top + a.height / 2,
        by = b.top + b.height / 2
      if (
        ay < left.top ||
        ay > left.bottom ||
        by < right.top ||
        by > right.bottom
      )
        return
      const x1 = a.left + a.width / 2 - frame!.left,
        x2 = b.left + b.width / 2 - frame!.left,
        y1 = ay - frame!.top,
        y2 = by - frame!.top,
        m = (x1 + x2) / 2
      result.push({
        id,
        d: `M ${x1} ${y1} C ${m} ${y1}, ${m} ${y2}, ${x2} ${y2}`,
        loop,
      })
    }
    draft.rules.forEach((r) => {
      const field =
        sourceFields.find(
          (n) =>
            n.path === r.source &&
            n.scope === (r.sourceScope === "ROOT" ? "ORDER" : r.scope)
        ) || sourceFields.find((n) => n.fullPath === r.source)
      line(
        r.scope + ":" + r.target,
        field?.id || r.scope + ":" + r.source,
        r.scope + ":" + r.target
      )
    })
    if (draft.template && draft.detailPath)
      line(
        "loop",
        "DETAIL:" + (draft.sourceLoop || "PO1Loop"),
        "LOOP:" + draft.detailPath,
        true
      )
    setPaths(result)
  }, [
    draft.rules,
    draft.template,
    draft.detailPath,
    draft.sourceLoop,
    sourceFields,
  ])
  useLayoutEffect(() => {
    let raf = 0
    const schedule = () => {
      cancelAnimationFrame(raf)
      raf = requestAnimationFrame(measure)
    }
    schedule()
    const observer = new ResizeObserver(schedule)
    if (box.current) observer.observe(box.current)
    window.addEventListener("resize", schedule)
    return () => {
      cancelAnimationFrame(raf)
      observer.disconnect()
      window.removeEventListener("resize", schedule)
    }
  }, [measure, source, target, sourceSearch, targetSearch, collapsed])
  const scheduleMeasure = useCallback(() => {
    cancelAnimationFrame(measureFrame.current)
    measureFrame.current = requestAnimationFrame(measure)
  }, [measure])
  useLayoutEffect(() => () => cancelAnimationFrame(measureFrame.current), [])
  function matches(n: MappingNode, q: string): boolean {
    return (
      !q ||
      [n.label, n.path, n.value].some((v) =>
        v.toLowerCase().includes(q.toLowerCase())
      ) ||
      n.children.some((c) => matches(c, q))
    )
  }
  function rows(
    nodes: MappingNode[],
    side: "source" | "target",
    depth = 0
  ): React.ReactNode {
    const q = side === "source" ? sourceSearch : targetSearch
    return nodes
      .filter((n) => matches(n, q))
      .map((n) => {
        const isSource = side === "source",
          group =
            n.kind === "object" ||
            (n.kind === "array" && n.children.length > 0),
          mapped = !isSource && ruleByTarget.get(n.scope + ":" + n.path),
          active = isSource
            ? chosen?.id === n.id
            : selected === n.scope + ":" + n.path,
          loop =
            n.id.startsWith("LOOP:") ||
            n.id === "DETAIL:" + (draft.sourceLoop || "PO1Loop"),
          open = !collapsed.has(side + n.id) || !!q
        return (
          <div key={n.id}>
            <MappingDropRow
              node={n}
              side={side}
              rowRef={(el) => {
                const map = isSource ? sources.current : targets.current
                if (el) map.set(n.id, el)
                else map.delete(n.id)
              }}
              className={
                "map-row " +
                (group ? "map-group " : "") +
                (active ? "map-active " : "") +
                (mapped || loop ? "map-connected" : "")
              }
              style={{ paddingLeft: depth * 18 + 12 }}
            >
              {group ? (
                <button
                  className="map-disclosure"
                  aria-label={(open ? "折叠 " : "展开 ") + side + " " + n.label}
                  aria-expanded={open}
                  onClick={() =>
                    setCollapsed((old) => {
                      const next = new Set(old)
                      if (next.has(side + n.id)) next.delete(side + n.id)
                      else next.add(side + n.id)
                      return next
                    })
                  }
                >
                  <svg
                    viewBox="0 0 16 16"
                    width="14"
                    height="14"
                    aria-hidden="true"
                    className={open ? "rotate-90" : ""}
                  >
                    <path
                      d="m6 3 5 5-5 5"
                      fill="none"
                      stroke="currentColor"
                      strokeWidth="1.5"
                    />
                  </svg>
                </button>
              ) : (
                <span className="map-leaf-indent" />
              )}
              {!isSource && <span className="map-socket" aria-hidden="true" />}
              <MappingFieldButton
                node={n}
                side={side}
                className="map-field"
                aria-label={
                  (isSource ? "选择来源 " : "映射目标 ") +
                  n.path +
                  (loop ? " 循环" : "")
                }
                onClick={() => {
                  setError("")
                  if (isSource) {
                    setChosen(n)
                    setNotice("已选择来源，点击右侧目标字段建立映射")
                  } else if (chosen) connect(chosen, n)
                  else {
                    setSelected(n.scope + ":" + n.path)
                    setNotice(
                      mapped
                        ? "编辑当前字段映射"
                        : "先选择来源字段，或设置固定值"
                    )
                  }
                }}
                title={n.path}
              >
                <span className="map-field-name">{n.label}</span>
                {loop && <span className="map-loop-badge">FOREACH</span>}
                {!group && (
                  <span className="map-type">
                    {isSource ? n.value || "空值" : n.kind}
                  </span>
                )}
                {!isSource && mapped && (
                  <span
                    className="map-assignment"
                    title={mapped.source || mapped.value}
                  >
                    {["CONSTANT", "LITERAL"].includes(mapped.transform)
                      ? "固定：" + mapped.value
                      : mapped.source}
                    <span className="map-transform">
                      {mapped.condition ? "IF / ELSE" : mapped.transform}
                    </span>
                  </span>
                )}
              </MappingFieldButton>
              {isSource && <span className="map-socket" aria-hidden="true" />}
              {!isSource && !!draft.template && group && !loop && (
                <button
                  className="map-loop-action"
                  title="先选择来源对象，再将此节点设为循环"
                  aria-label={"设置循环 " + n.path}
                  onClick={() => {
                    if (chosen?.children.length) connect(chosen, n)
                    else setError("先选择左侧来源对象，再点击循环")
                  }}
                >
                  循环
                </button>
              )}
            </MappingDropRow>
            {group && open && rows(n.children, side, depth + 1)}
          </div>
        )
      })
  }
  async function uploadSource(file?: File) {
    if (!file) return
    setNotice("")
    setError("")
    await action.run(async () => {
      const body = new FormData()
      body.set("file", file)
      const result = await mappingApi.source(partner, workflow, body)
      sourceTree(result.sourceXml)
      onSample(file)
      update({
        ...draft,
        sourceTemplate: result.sourceXml,
        sourceName: file.name,
      })
      setCollapsed(new Set())
      setChosen(undefined)
    }, "来源模板已加载，可拖拽字段建立映射")
  }
  async function uploadTarget(file?: File) {
    if (!file) return
    setNotice("")
    setError("")
    await action.run(async () => {
      if (file.size > 65536) throw new Error("目标模板最大64KiB")
      const text = await file.text()
      const x12 =
        !text.trim().startsWith("{") &&
        !text.trim().startsWith("[") &&
        !text.trim().startsWith("<")
      if (x12) {
        if (workflow === "850")
          throw new Error(
            "此工作流目标需为JSON/XML结构；856使用包含包裹和商品循环的段模型"
          )
        const body = new FormData()
        body.set("file", file)
        const result = await mappingApi.target(partner, workflow, body)
        update({
          ...adoptTarget(draft, result.template, file.name),
          outputFormat: result.outputFormat,
          targetXmlTemplate: undefined,
        })
      } else {
        const template = parseTarget(text)
        update({
          ...adoptTarget(draft, template, file.name),
          outputFormat:
            workflow === "855"
              ? "X12"
              : text.trim().startsWith("<")
                ? "XML"
                : "JSON",
          targetXmlTemplate: text.trim().startsWith("<") ? text : undefined,
        })
      }
      setSelected(undefined)
      setCollapsed(new Set())
    }, "目标模板已载入；已保留路径匹配的规则，样本值不会作为默认数据发送")
  }
  const selectedNode = targetFields.find(
    (n) => n.scope + ":" + n.path === selected && !n.children.length
  )
  return (
    <div className="space-y-3">
      <div className="map-toolbar">
        <p className="text-sm text-muted-foreground">
          拖拽字段建立映射；报文根字段也可映射到循环内
        </p>
        <div className="flex gap-2">
          <select
            aria-label="MAP输出格式"
            className="h-8 rounded border bg-background px-2 text-xs"
            value={draft.outputFormat || "JSON"}
            onChange={(e) =>
              update({
                ...draft,
                outputFormat: e.target.value as MappingConfig["outputFormat"],
              })
            }
          >
            {workflow !== "855" && (
              <>
                <option value="JSON">输出 JSON</option>
                <option value="XML">输出 XML</option>
              </>
            )}
            {workflow === "855" && <option value="X12">输出 X12 业务段</option>}
          </select>
          <span className="self-center text-xs text-muted-foreground">
            {draft.rules.length} 条映射
          </span>
          <Button
            variant="outline"
            disabled={busy || action.busy || !draft.sourceTemplate}
            onClick={onTest}
          >
            测试转换
          </Button>
        </div>
      </div>
      <Feedback
        error={error || (!notice ? action.error : "")}
        notice={notice || action.notice}
      />
      <div className="map-templates">
        <div>
          <Field label="来源模板">
            <Input
              aria-label="上传来源模板"
              fileName={draft.sourceName}
              type="file"
              accept=".json,.xml,.edi,.x12,.txt"
              disabled={action.busy}
              onChange={(e) => void uploadSource(e.target.files?.[0])}
            />
          </Field>
          <p className="map-template-name">
            {draft.sourceName || "上传 JSON / XML；850 也支持完整 X12 样本"}
          </p>
        </div>
        <div className="map-template-arrow" aria-hidden="true">
          →
        </div>
        <div>
          <Field label="目标模板">
            <Input
              aria-label="上传目标模板"
              fileName={draft.targetName}
              type="file"
              accept=".json,.xml,.edi,.x12,.txt"
              disabled={action.busy}
              onChange={(e) => void uploadTarget(e.target.files?.[0])}
            />
          </Field>
          <p className="map-template-name">
            {draft.targetName ||
              (draft.template
                ? "自定义目标模板"
                : "可上传 JSON / XML / X12 业务段模板替换")}
          </p>
        </div>
      </div>
      <div className="map-search-grid">
        <div className="map-search">
          <Field label="来源">
            <Input
              aria-label="搜索来源字段"
              type="search"
              placeholder="搜索来源字段或样本值"
              value={sourceSearch}
              onChange={(e) => setSourceSearch(e.target.value)}
            />
          </Field>
          <button
            onClick={() =>
              setCollapsed(
                (old) =>
                  new Set([...old].filter((k) => !k.startsWith("source")))
              )
            }
          >
            展开
          </button>
          <button
            onClick={() =>
              setCollapsed(
                (old) =>
                  new Set([
                    ...old,
                    ...flattenTree(source)
                      .filter((n) => n.children.length)
                      .map((n) => "source" + n.id),
                  ])
              )
            }
          >
            折叠
          </button>
        </div>
        <span />
        <div className="map-search">
          <Field label="目标">
            <Input
              aria-label="搜索目标字段"
              type="search"
              placeholder="搜索目标字段"
              value={targetSearch}
              onChange={(e) => setTargetSearch(e.target.value)}
            />
          </Field>
          <button
            onClick={() =>
              setCollapsed(
                (old) =>
                  new Set([...old].filter((k) => !k.startsWith("target")))
              )
            }
          >
            展开
          </button>
          <button
            onClick={() =>
              setCollapsed(
                (old) =>
                  new Set([
                    ...old,
                    ...targetFields
                      .filter((n) => n.children.length)
                      .map((n) => "target" + n.id),
                  ])
              )
            }
          >
            折叠
          </button>
        </div>
      </div>
      <MappingLoopEditor
        draft={draft}
        sources={sourceFields}
        targets={targetFields}
        onChange={update}
      />
      <MappingDrag
        onConnect={connect}
        onActive={(active) => {
          setDragging(active)
          if (active) setChosen(undefined)
        }}
      >
        <div
          ref={box}
          className={"map-canvas " + (dragging ? "map-dragging" : "")}
        >
          <div
            className="map-tree"
            ref={(el) => {
              if (el) panes.current.set("source", el)
            }}
            onScroll={scheduleMeasure}
          >
            {source.length ? (
              rows(source, "source")
            ) : (
              <div className="map-empty">
                <strong>上传来源模板</strong>
                <p>展示报文层级、字段与样本值</p>
              </div>
            )}
          </div>
          <div className="map-gutter" />
          <div
            className="map-tree"
            ref={(el) => {
              if (el) panes.current.set("target", el)
            }}
            onScroll={scheduleMeasure}
          >
            {rows(target, "target")}
          </div>
          <svg className="map-lines" aria-label="字段映射连线">
            <defs>
              <marker
                id="map-arrow"
                markerWidth="6"
                markerHeight="6"
                refX="5"
                refY="3"
                orient="auto"
              >
                <path d="M0 0 L6 3 L0 6" fill="currentColor" />
              </marker>
            </defs>
            {paths.map((p) => (
              <g
                key={p.id}
                className={p.id === selected ? "map-line-active" : ""}
              >
                <path
                  d={p.d}
                  fill="none"
                  stroke="currentColor"
                  strokeWidth={p.id === selected ? 2.5 : 1.5}
                  strokeDasharray={p.loop ? "5 4" : undefined}
                  markerEnd="url(#map-arrow)"
                />
                <path
                  d={p.d}
                  fill="none"
                  stroke="transparent"
                  strokeWidth="12"
                  className="map-line-hit"
                  onClick={() => {
                    setSelected(p.id)
                    setChosen(undefined)
                  }}
                />
              </g>
            ))}
          </svg>
        </div>
      </MappingDrag>
      {(rule || selectedNode) && (
        <section className="map-properties">
          <div className="flex items-center justify-between gap-3">
            <h3 className="text-sm font-semibold">
              {rule ? "映射设置" : "未映射字段"} ·{" "}
              {selectedNode?.label || rule?.target}
            </h3>
            <div className="flex gap-2">
              {rule && (
                <Button variant="ghost" onClick={remove}>
                  移除映射
                </Button>
              )}
              <Button
                variant="ghost"
                aria-label="关闭映射设置"
                onClick={() => setSelected(undefined)}
              >
                关闭
              </Button>
            </div>
          </div>
          {rule ? (
            <>
              <div className="mb-3 text-xs break-all text-muted-foreground">
                {rule.scope} ·{" "}
                {rule.sourceScope === "ROOT"
                  ? "报文根节点"
                  : rule.scope !== "ORDER"
                    ? "循环项"
                    : "报文根节点"}{" "}
                · {rule.source || "固定值"} → {rule.target}
              </div>
              {rule.scope !== "ORDER" &&
                !["CONSTANT", "LITERAL"].includes(rule.transform) && (
                  <Field label="来源数据范围">
                    <select
                      aria-label="来源数据范围"
                      className="mb-3 h-9 w-full rounded border bg-background px-2 text-sm"
                      value={rule.sourceScope || "LOOP"}
                      onChange={(e) =>
                        patch({
                          sourceScope: e.target.value as "ROOT" | "LOOP",
                        })
                      }
                    >
                      <option value="LOOP">当前循环项</option>
                      <option value="ROOT">报文根节点</option>
                    </select>
                  </Field>
                )}
              <div className="grid items-end gap-4 md:grid-cols-[180px_1fr_100px]">
                <Field label="转换方式">
                  <select
                    aria-label="映射转换方式"
                    className="h-9 w-full rounded border bg-background px-2 text-sm"
                    value={rule.transform}
                    onChange={(e) =>
                      patch({
                        transform: e.target.value as MappingRule["transform"],
                      })
                    }
                  >
                    {[
                      "COPY",
                      "DATE",
                      "DATE_PLUS_ONE",
                      "NUMBER",
                      "BOOLEAN",
                      "CONSTANT",
                      "LITERAL",
                      "ARRAY_TEXT",
                      "ARRAY_NUMBER",
                      "ARRAY_BOOLEAN",
                    ].map((v) => (
                      <option key={v}>{v}</option>
                    ))}
                  </select>
                </Field>
                <Field
                  label={
                    ["CONSTANT", "LITERAL"].includes(rule.transform)
                      ? "固定值"
                      : "来源为空时的默认值"
                  }
                >
                  <Input
                    aria-label="映射默认值"
                    value={rule.value}
                    onChange={(e) => patch({ value: e.target.value })}
                  />
                </Field>
                <label className="flex h-9 items-center gap-2 text-sm">
                  <input
                    type="checkbox"
                    checked={rule.required}
                    onChange={(e) => patch({ required: e.target.checked })}
                  />
                  必填
                </label>
              </div>
              <MappingConditionEditor
                rule={rule}
                fields={sourceFields}
                onChange={patch}
              />
            </>
          ) : (
            <div className="flex items-center justify-between text-sm text-muted-foreground">
              <span>选择来源字段并点击此字段建立连接，或指定固定值。</span>
              <Button
                variant="outline"
                onClick={() => {
                  if (selectedNode)
                    update({
                      ...draft,
                      rules: [
                        ...draft.rules,
                        {
                          scope: selectedNode.scope,
                          source: "",
                          target: selectedNode.path,
                          transform: "CONSTANT",
                          value: "",
                          required: false,
                        },
                      ],
                    })
                }}
              >
                设置固定值
              </Button>
            </div>
          )}
        </section>
      )}
      {!!draft.template && draft.detailPath && (
        <p className="text-xs text-muted-foreground">
          循环：{draft.sourceLoop || "PO1Loop"} → {draft.detailPath} ·
          每项独立执行循环字段映射
        </p>
      )}
    </div>
  )
}
