import { Input } from "@workspace/ui/components/input"
import { Field } from "@/components/common/Controls"
import type {
  MappingBranch,
  MappingCondition,
  MappingRule,
} from "@/types/mapping"
import type { MappingNode } from "./mappingTree"
const operators = [
  ["EQ", "等于"],
  ["NE", "不等于"],
  ["GT", "大于"],
  ["GTE", "大于或等于"],
  ["LT", "小于"],
  ["LTE", "小于或等于"],
  ["EMPTY", "为空"],
  ["NOT_EMPTY", "不为空"],
  ["CONTAINS", "包含"],
  ["STARTS_WITH", "开头是"],
  ["ENDS_WITH", "结尾是"],
  ["IN", "属于列表（逗号分隔）"],
]
export function MappingConditionEditor({
  rule,
  fields,
  onChange,
}: {
  rule: MappingRule
  fields: MappingNode[]
  onChange: (patch: Partial<MappingRule>) => void
}) {
  const choices = fields
    .filter(
      (n) =>
        !n.children.length &&
        (rule.scope === "ORDER" ||
          n.scope === "ORDER" ||
          n.scope === rule.scope)
    )
    .map((n) => ({
      path: rule.scope === "ORDER" ? n.fullPath || n.path : n.path,
      scope: (rule.scope === "ORDER" || n.scope === "ORDER"
        ? "ROOT"
        : "LOOP") as "ROOT" | "LOOP",
      label:
        (rule.scope === "DETAIL" && n.scope === "DETAIL"
          ? "循环项 · "
          : "报文 · ") +
        n.label +
        " — " +
        (n.fullPath || n.path),
    }))
  const unique = Array.from(
      new Map(choices.map((n) => [n.scope + ":" + n.path, n])).values()
    ),
    condition = rule.condition
  function choose(
    label: string,
    path: string | undefined,
    scope: string | undefined,
    onSelect: (path: string, scope: "ROOT" | "LOOP") => void
  ) {
    return (
      <select
        aria-label={label}
        className="h-9 w-full rounded border bg-background px-2 text-sm"
        value={JSON.stringify({ path: path || "", scope: scope || "LOOP" })}
        onChange={(e) => {
          const value = JSON.parse(e.target.value)
          onSelect(value.path, value.scope)
        }}
      >
        <option value={JSON.stringify({ path: "", scope: scope || "LOOP" })}>
          选择来源字段
        </option>
        {unique.map((n) => (
          <option
            key={n.scope + ":" + n.path}
            value={JSON.stringify({ path: n.path, scope: n.scope })}
          >
            {n.label}
          </option>
        ))}
      </select>
    )
  }
  function patch(patch: Partial<MappingCondition>) {
    if (condition) onChange({ condition: { ...condition, ...patch } })
  }
  function branch(key: "thenBranch" | "elseBranch", label: string) {
    const value = condition![key],
      field = value.source != null
    function change(next: MappingBranch) {
      patch({ [key]: next })
    }
    return (
      <section className="map-condition-branch">
        <strong className="text-sm">{label}</strong>
        <select
          aria-label={label + "输出方式"}
          className="h-9 rounded border bg-background px-2 text-sm"
          value={field ? "FIELD" : "VALUE"}
          onChange={(e) =>
            change(
              e.target.value === "FIELD"
                ? {
                    source: "",
                    sourceScope: rule.scope === "DETAIL" ? "LOOP" : "ROOT",
                  }
                : { value: "" }
            )
          }
        >
          <option value="VALUE">固定值</option>
          <option value="FIELD">来源字段</option>
        </select>
        {field ? (
          choose(
            label + "来源字段",
            value.source,
            value.sourceScope,
            (source, sourceScope) => change({ source, sourceScope })
          )
        ) : (
          <Input
            aria-label={label + "固定值"}
            value={value.value || ""}
            placeholder={label === "命中时" ? "例如 A" : "例如 B"}
            onChange={(e) => change({ value: e.target.value })}
          />
        )}
      </section>
    )
  }
  return (
    <section className="map-condition-editor">
      <label className="flex items-center gap-2 text-sm font-medium">
        <input
          type="checkbox"
          aria-label="启用条件映射"
          checked={!!condition}
          disabled={rule.transform.startsWith("ARRAY_")}
          onChange={(e) =>
            onChange(
              e.target.checked
                ? {
                    sourceScope: rule.scope === "DETAIL" ? "LOOP" : "ROOT",
                    condition: {
                      source: rule.source || unique[0]?.path || "",
                      sourceScope: rule.source
                        ? rule.sourceScope ||
                          (rule.scope === "DETAIL" ? "LOOP" : "ROOT")
                        : unique[0]?.scope || "ROOT",
                      operator: "EQ",
                      operand: "",
                      thenBranch: { value: "A" },
                      elseBranch: { value: "B" },
                    },
                  }
                : { condition: undefined }
            )
          }
        />
        条件映射 · IF / ELSE
      </label>
      {condition && (
        <>
          <div className="map-condition-predicate">
            <Field label="判断字段">
              {choose(
                "条件判断字段",
                condition.source,
                condition.sourceScope,
                (source, sourceScope) => patch({ source, sourceScope })
              )}
            </Field>
            <Field label="比较方式">
              <select
                aria-label="条件比较方式"
                className="h-9 w-full rounded border bg-background px-2 text-sm"
                value={condition.operator}
                onChange={(e) =>
                  patch({
                    operator: e.target.value as MappingCondition["operator"],
                  })
                }
              >
                {operators.map(([value, label]) => (
                  <option key={value} value={value}>
                    {label}
                  </option>
                ))}
              </select>
            </Field>
            <Field label="比较值">
              <Input
                aria-label="条件比较值"
                disabled={["EMPTY", "NOT_EMPTY"].includes(condition.operator)}
                value={condition.operand}
                placeholder={
                  ["GT", "GTE", "LT", "LTE"].includes(condition.operator)
                    ? "数值，例如 10"
                    : "例如 SA"
                }
                onChange={(e) => patch({ operand: e.target.value })}
              />
            </Field>
          </div>
          <div className="map-condition-branches">
            {branch("thenBranch", "命中时")}
            {branch("elseBranch", "否则")}
          </div>
          <p className="text-xs text-muted-foreground">
            每个循环项独立判断；分支结果再按上方转换方式处理。数值比较使用实际数值，无法转换的数值会报错。
          </p>
        </>
      )}
    </section>
  )
}
