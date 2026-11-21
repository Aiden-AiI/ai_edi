import { SearchChoice } from "./SearchChoice"
import { useId, cloneElement, isValidElement } from "react"
import type { ReactNode, ReactElement, FormEvent } from "react"
import {
  Select,
  SelectTrigger,
  SelectValue,
  SelectContent,
  SelectItem,
} from "@workspace/ui/components/select"
import { Alert, AlertTitle } from "@workspace/ui/components/alert"
import { Skeleton } from "@workspace/ui/components/skeleton"
export function Field({
  label,
  children,
  hint,
}: {
  label: string
  children: ReactNode
  hint?: string
}) {
  const id = useId()
  const search =
    isValidElement(children) &&
    (children.props as { type?: string }).type === "search"
  const control = isValidElement(children)
    ? cloneElement(
        children as ReactElement<{ id?: string; "aria-describedby"?: string }>,
        {
          id,
          "aria-describedby": [
            (children.props as { "aria-describedby"?: string })["aria-describedby"],
            hint ? id + "-hint" : undefined,
          ].filter(Boolean).join(" ") || undefined,
        }
      )
    : children
  // Hint sits inline with the label (not inside it) so grid rows keep every
  // control on one baseline and the accessible name stays exactly the label.
  return (
    <div className={search ? "field inline-filter" : "field"}>
      <div className="field-label-row">
        <label htmlFor={id}>{label}</label>
        {hint && (
          <small id={id + "-hint"} className="field-hint" title={hint}>
            {hint}
          </small>
        )}
      </div>
      {control}
    </div>
  )
}
export function Choice({
  label,
  ariaLabel,
  name,
  value,
  options,
  onChange,
  required = false,
}: {
  label?: string
  ariaLabel?: string
  name?: string
  value?: string
  options: (string | [string, string])[]
  onChange?: (s: string) => void
  required?: boolean
}) {
  const id = useId()
  const searchable =
    label === "交易伙伴" || label === "绑定交易伙伴" || label === "伙伴"
  if (searchable)
    return (
      <SearchChoice
        label={label}
        name={name}
        value={value}
        options={options}
        onChange={onChange}
        required={required}
      />
    )
  const selected = options.find((o) => (Array.isArray(o) ? o[0] : o) === value)
  const placeholder = Array.isArray(selected)
    ? selected[1]
    : selected || "请选择"
  return (
    <div className="field">
      {label && <label htmlFor={id}>{label}</label>}
      <Select
        name={name}
        value={value}
        onValueChange={(s) => onChange?.(String(s ?? ""))}
        required={required}
        items={options.map((o) => ({
          value: Array.isArray(o) ? o[0] : o,
          label: Array.isArray(o) ? o[1] : o,
        }))}
      >
        <SelectTrigger id={id} aria-label={ariaLabel} className="w-full">
          <SelectValue placeholder={placeholder} />
        </SelectTrigger>
        <SelectContent>
          {options.map((o) => {
            const [v, t] = Array.isArray(o) ? o : [o, o]
            return (
              <SelectItem key={v} value={v}>
                {t}
              </SelectItem>
            )
          })}
        </SelectContent>
      </Select>
    </div>
  )
}
export function Feedback({
  error,
  notice,
}: {
  error?: string
  notice?: string
}) {
  return (
    <>
      {error && (
        <Alert variant="destructive" role="alert">
          <AlertTitle>{error}</AlertTitle>
        </Alert>
      )}
      {notice && (
        <Alert className="notice" role="status">
          <AlertTitle>{notice}</AlertTitle>
        </Alert>
      )}
    </>
  )
}
export function Loading() {
  return (
    <div className="loading-state space-y-3" role="status" aria-label="正在加载">
      <span className="sr-only">正在加载数据，请稍候</span>
      <Skeleton className="h-8 w-2/5" />
      <Skeleton className="h-20 w-full" />
      <Skeleton className="h-4 w-3/5" />
    </div>
  )
}
export function JsonViewer({ value }: { value: unknown }) {
  return (
    <pre className="code-view">
      {typeof value === "string" ? value : JSON.stringify(value, null, 2)}
    </pre>
  )
}
export function Confirmation({
  text = "已核对对端结果，确认执行",
}: {
  text?: string
}) {
  return (
    <label className="confirmation">
      <input name="confirmed" type="checkbox" required /> <span>{text}</span>
    </label>
  )
}
export const formData = (e: FormEvent<HTMLFormElement>) => {
  e.preventDefault()
  return new FormData(e.currentTarget)
}
export const formatTime = (s: string) => {
  const d = new Date(s)
  return Number.isNaN(+d) ? s : d.toLocaleString("zh-CN", { hour12: false })
}
