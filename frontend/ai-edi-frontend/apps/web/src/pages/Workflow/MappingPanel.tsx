import { VisualMappingEditor } from "./VisualMappingEditor"
import { useState } from "react"
import { Button } from "@workspace/ui/components/button"
import { Input } from "@workspace/ui/components/input"
import { Textarea } from "@workspace/ui/components/textarea"
import { Field, Feedback, JsonViewer } from "@/components/common/Controls"
import { useRemote, useAction } from "@/hooks/useRemote"
import { mappingApi } from "@/services/mapping"
import { ordersApi } from "@/services/edi"
import type {
  AiSampleResult,
  MappingConfig,
  MappingPreview,
  MappingRule,
} from "@/types/mapping"
export function MappingPanel({
  partner,
  initial,
  onSaved,
  workflow = "850",
}: {
  partner: string
  initial: MappingConfig
  onSaved: () => void
  workflow?: string
}) {
  const [draft, setDraft] = useState(initial),
    [file, setFile] = useState<File>(),
    [preview, setPreview] = useState<MappingPreview>(),
    [instruction, setInstruction] = useState(""),
    [tab, setTab] = useState("rules"),
    [dirty, setDirty] = useState(false)
  const [targetJson, setTargetJson] = useState(""),
    [sampleResult, setSampleResult] = useState<AiSampleResult>()
  const action = useAction(),
    ai = useRemote(partner, () =>
      workflow === "850"
        ? ordersApi.mappingAiStatus(partner)
        : Promise.resolve({
            configured: false,
            model: undefined as string | undefined,
          })
    )
  function change(index: number, patch: Partial<MappingRule>) {
    setDraft((d) => ({
      ...d,
      rules: d.rules.map((r, i) => (i === index ? { ...r, ...patch } : r)),
    }))
    setPreview(undefined)
    setDirty(true)
  }
  function select(
    label: string,
    value: string,
    values: string[],
    onChange: (s: string) => void
  ) {
    return (
      <select
        aria-label={label}
        value={value}
        onChange={(e) => onChange(e.target.value)}
        className="h-9 w-full rounded border bg-background px-2 text-sm"
      >
        {values.map((v) => (
          <option key={v}>{v}</option>
        ))}
      </select>
    )
  }
  return (
    <div className="space-y-4">
      <p className="text-sm text-muted-foreground">
        通用 MAP 端口 · {workflow}{" "}
        工作流。替换左右模板并修改连线、固定值、条件或循环；
        {workflow === "810"
          ? "保存后仅用于草稿转换预览，不发布、不发送。"
          : "保存后用于新接收的报文。"}
        {workflow === "856"
          ? "MAP处理S→O→P→I层级及包裹/商品嵌套映射；X12节点生成信封。目标上传JSON/XML段模型。"
          : workflow === "855"
            ? "MAP输出855业务段，交换头与控制段由下一步X12端口组装。"
            : workflow === "810"
              ? "左侧上传发票JSON/XML，右侧上传目标JSON/XML或X12业务段模板；此预览不验证完整810协议及伙伴合同。"
              : "左侧上传850 X12/XML（或JSON），右侧上传内部系统订单JSON/XML；配置连线后测试并保存。"}
      </p>
      <div className="flex flex-wrap items-center gap-2 border-b pb-3">
        {[
          ["rules", "字段规则"],
          ["preview", "转换预览"],
          ...(workflow === "850" ? [["ai", "AI 修改"]] : []),
        ].map(([id, label]) => (
          <Button
            key={id}
            variant={tab === id ? "default" : "outline"}
            onClick={() => setTab(id)}
          >
            {label}
          </Button>
        ))}
        <span className="ml-auto text-sm text-muted-foreground">
          规则版本 {draft.revision}
          {dirty ? " · 未保存" : ""}
        </span>
      </div>
      {workflow === "850" && draft.sourceName === "内置850示例.xml" && (
        <Feedback notice="当前来源为内置示例，仅用于展示字段与映射；请上传合作伙伴实际模板并核对转换结果。" />
      )}
      <Feedback error={action.error || ai.error} notice={action.notice} />
      {tab === "rules" && (
        <>
          <VisualMappingEditor
            partner={partner}
            workflow={workflow}
            draft={draft}
            busy={action.busy}
            onSample={setFile}
            onChange={(c) => {
              setDraft(c)
              setDirty(true)
              setPreview(undefined)
              setSampleResult(undefined)
            }}
            onTest={() =>
              void action.run(async () => {
                const sample =
                  draft.template && draft.sourceTemplate
                    ? new File([draft.sourceTemplate], "mapping-template.xml", {
                        type: "application/xml",
                      })
                    : file ||
                      (draft.sourceTemplate
                        ? new File(
                            [draft.sourceTemplate],
                            "mapping-template.xml",
                            { type: "application/xml" }
                          )
                        : undefined)
                if (!sample) throw new Error("请先上传来源模板")
                const body = new FormData()
                body.set("file", sample)
                body.set("rules", JSON.stringify(draft))
                setPreview(await mappingApi.preview(partner, workflow, body))
                setTab("preview")
              }, "转换测试完成")
            }
          />
          <details className="rounded-md border p-3">
            <summary className="cursor-pointer text-sm text-muted-foreground">
              高级规则编辑（XPath / 固定值）
            </summary>
            <div className="mt-3 space-y-3">
              <div className="max-h-[44vh] overflow-auto rounded-md border">
                <table className="w-full min-w-[1020px] text-sm">
                  <thead className="sticky top-0 z-10 bg-muted">
                    <tr>
                      {[
                        "作用域",
                        "来源字段路径（XPath）",
                        "目标字段路径",
                        "转换",
                        "固定 / 默认值",
                        "必填",
                        "操作",
                      ].map((t) => (
                        <th key={t} className="p-2 text-left font-medium">
                          {t}
                        </th>
                      ))}
                    </tr>
                  </thead>
                  <tbody>
                    {draft.rules.map((r, i) => (
                      <tr key={i} className="border-t">
                        <td className="w-28 p-2">
                          {select(
                            "规则" + (i + 1) + "作用域",
                            r.scope,
                            [
                              "ORDER",
                              "DETAIL",
                              ...(draft.loops || []).map((loop) => loop.id),
                            ],
                            (scope) =>
                              change(i, {
                                scope: scope as MappingRule["scope"],
                              })
                          )}
                        </td>
                        <td className="min-w-72 p-2">
                          <Input
                            aria-label={"规则" + (i + 1) + "源路径"}
                            value={r.source}
                            disabled={["CONSTANT", "LITERAL"].includes(
                              r.transform
                            )}
                            onChange={(e) =>
                              change(i, { source: e.target.value })
                            }
                          />
                        </td>
                        <td className="min-w-64 p-2">
                          <Input
                            aria-label={"规则" + (i + 1) + "目标路径"}
                            value={r.target}
                            onChange={(e) =>
                              change(i, { target: e.target.value })
                            }
                          />
                        </td>
                        <td className="w-40 p-2">
                          {select(
                            "规则" + (i + 1) + "转换",
                            r.transform,
                            [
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
                            ],
                            (transform) =>
                              change(i, {
                                transform:
                                  transform as MappingRule["transform"],
                              })
                          )}
                        </td>
                        <td className="min-w-36 p-2">
                          <Input
                            aria-label={"规则" + (i + 1) + "默认值"}
                            value={r.value}
                            onChange={(e) =>
                              change(i, { value: e.target.value })
                            }
                          />
                        </td>
                        <td className="p-2 text-center">
                          <input
                            type="checkbox"
                            aria-label={"规则" + (i + 1) + "必填"}
                            checked={r.required}
                            onChange={(e) =>
                              change(i, { required: e.target.checked })
                            }
                          />
                        </td>
                        <td className="p-2">
                          <Button
                            variant="ghost"
                            onClick={() => {
                              setDraft({
                                ...draft,
                                rules: draft.rules.filter((_, n) => n !== i),
                              })
                              setDirty(true)
                              setPreview(undefined)
                            }}
                          >
                            删除
                          </Button>
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
              <Button
                variant="outline"
                disabled={draft.rules.length >= 128}
                onClick={() => {
                  setDraft({
                    ...draft,
                    rules: [
                      ...draft.rules,
                      {
                        scope: "ORDER",
                        source: "",
                        target: "",
                        transform: "COPY",
                        value: "",
                        required: false,
                      },
                    ],
                  })
                  setDirty(true)
                }}
              >
                添加字段规则
              </Button>
            </div>
          </details>
        </>
      )}
      {tab === "preview" && (
        <>
          <div className="flex items-end gap-3">
            <Field label="上传 JSON / XML / X12 样本">
              <Input
                type="file"
                accept=".json,.edi,.x12,.txt,.xml"
                onChange={(e) => {
                  setFile(e.target.files?.[0])
                  setPreview(undefined)
                }}
              />
            </Field>
            <Button
              disabled={!file || action.busy}
              onClick={() =>
                void action.run(async () => {
                  const body = new FormData()
                  body.set("file", file!)
                  body.set("rules", JSON.stringify(draft))
                  setPreview(await mappingApi.preview(partner, workflow, body))
                }, "预览完成，未创建订单或调用内部接口")
              }
            >
              运行草稿预览
            </Button>
          </div>
          {preview?.output && (
            <div>
              <h3 className="mb-2 font-medium">
                MAP 输出 · {preview.outputFormat || "JSON"}
              </h3>
              <div className="max-h-[40vh] overflow-auto">
                {preview.outputFormat === "X12" ? (
                  <pre className="rounded border bg-muted p-3 font-mono text-xs break-all whitespace-pre-wrap">
                    {preview.output}
                  </pre>
                ) : (
                  <JsonViewer value={preview.output} />
                )}
              </div>
            </div>
          )}
          {preview ? (
            <div className="grid gap-3 lg:grid-cols-3">
              {[
                ["来源字段树", preview.sourceXml],
                ["目标字段树", preview.targetXml],
                ...(preview.orders.length
                  ? [["MAP 直接生成 JSON", preview.orders.map((o) => o.json)]]
                  : []),
              ].map(([title, value]) => (
                <div key={String(title)} className="min-w-0">
                  <h3 className="mb-2 font-medium">{String(title)}</h3>
                  <div className="max-h-[48vh] overflow-auto">
                    <JsonViewer value={value} />
                  </div>
                </div>
              ))}
            </div>
          ) : (
            <p className="empty">上传报文后，查看映射字段树和实际输出。</p>
          )}
        </>
      )}
      {tab === "ai" && (
        <>
          <div className="flex justify-between text-sm">
            <span className="text-muted-foreground">
              {ai.data?.configured
                ? "当前模型：" + ai.data.model
                : "请先配置并启用 AI 模型"}
            </span>
            <a href="#/ai-settings">AI 配置 →</a>
          </div>
          <div className="grid gap-4 lg:grid-cols-2">
            <div className="space-y-4">
              <Field label="1. 上传 XML / 完整 850 X12 样本">
                <Input
                  type="file"
                  accept=".json,.edi,.x12,.txt,.xml"
                  onChange={(e) => {
                    setFile(e.target.files?.[0])
                    setSampleResult(undefined)
                  }}
                />
              </Field>
              <Field label="3. 补充映射要求（可选）">
                <Textarea
                  value={instruction}
                  maxLength={4000}
                  onChange={(e) => setInstruction(e.target.value)}
                  placeholder="说明固定值、字段来源、日期计算、必填字段等要求。"
                  rows={5}
                />
              </Field>
              <p className="text-xs text-muted-foreground">
                样本上限 256 KiB。文件与目标 JSON 将发送给所配置的模型服务。
              </p>
            </div>
            <Field label="2. 样本最终应输出的 JSON">
              <Textarea
                aria-label="目标 JSON"
                className="font-mono text-xs"
                value={targetJson}
                onChange={(e) => setTargetJson(e.target.value)}
                placeholder={
                  '{ "purchaseOrder": { "id": "样本订单号", "items": [{ "sku": "样本SKU", "qty": 1 }] } }'
                }
                rows={12}
              />
            </Field>
          </div>
          <div className="flex flex-wrap gap-3">
            <Button
              disabled={
                action.busy ||
                !ai.data?.configured ||
                !file ||
                !targetJson.trim()
              }
              onClick={() =>
                void action.run(async () => {
                  const body = new FormData()
                  body.set("file", file!)
                  body.set("targetJson", targetJson)
                  body.set("instruction", instruction)
                  body.set("revision", String(draft.revision))
                  const result = await ordersApi.mappingAiFromSample(
                    partner,
                    body
                  )
                  setDraft(result.draft)
                  setDirty(true)
                  setPreview(result.preview)
                  setSampleResult(result)
                }, "已生成规则并完成实际转换，核对后保存即可生效")
              }
            >
              {action.busy ? "AI 生成与校验中…" : "生成并校验映射"}
            </Button>
            <Button
              variant="outline"
              disabled={
                action.busy || !ai.data?.configured || !instruction.trim()
              }
              onClick={() =>
                void action.run(async () => {
                  setDraft(
                    await ordersApi.mappingAiDraft(partner, instruction, draft)
                  )
                  setDirty(true)
                  setPreview(undefined)
                  setSampleResult(undefined)
                  setTab("rules")
                }, "规则修改已载入草稿，请预览后保存")
              }
            >
              仅修改当前规则
            </Button>
          </div>
          {sampleResult && (
            <div className="rounded-md border p-4 text-sm">
              <div className="flex justify-between gap-3">
                <strong>
                  {sampleResult.matchesTarget
                    ? "实际输出与目标样例一致"
                    : "已生成，部分输出需要核对"}
                </strong>
                <Button variant="outline" onClick={() => setTab("preview")}>
                  查看转换结果
                </Button>
              </div>
              {sampleResult.differences.length > 0 && (
                <ul className="mt-3 list-inside list-disc space-y-1 text-amber-700">
                  {sampleResult.differences.map((d, i) => (
                    <li key={i}>{d}</li>
                  ))}
                </ul>
              )}
              <details className="mt-3 text-muted-foreground">
                <summary>固定值与校验说明</summary>
                <ul className="mt-2 list-inside list-disc space-y-1">
                  {sampleResult.notes.map((n, i) => (
                    <li key={i}>{n}</li>
                  ))}
                </ul>
              </details>
            </div>
          )}
        </>
      )}
      <div className="flex items-center justify-between border-t pt-4">
        <span className="text-xs text-muted-foreground">
          {workflow} · 配置仅作用于当前伙伴与工作流；预览不会发送报文。
        </span>
        <Button
          disabled={action.busy || !dirty}
          onClick={() =>
            void action.run(
              async () => {
                const saved = await mappingApi.save(partner, workflow, draft)
                setDraft(saved)
                setDirty(false)
                onSaved()
              },
              workflow === "810"
                ? "810草稿映射已保存，仅用于转换预览"
                : "映射规则已保存，新接收报文将使用新规则",
              { toast: true }
            )
          }
        >
          保存映射规则
        </Button>
      </div>
    </div>
  )
}
