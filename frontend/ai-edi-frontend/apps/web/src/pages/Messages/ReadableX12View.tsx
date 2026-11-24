import { useState } from "react"
import { readableX12Api } from "@/services/edi"
import type { X12ReadableDocument } from "@/services/edi"
import { Badge } from "@workspace/ui/components/badge"
import { Button } from "@workspace/ui/components/button"

export function ReadableX12View({
  partnerCode,
  eventId,
  document: providedDoc,
}: {
  partnerCode?: string
  eventId?: string
  document?: X12ReadableDocument | null
}) {
  const sourceKey = `${partnerCode ?? ""}:${eventId ?? ""}`
  const [loadedState, setLoadedState] = useState<{
    key: string
    doc: X12ReadableDocument | null
    error: string | null
  }>({ key: "", doc: null, error: null })
  const [loading, setLoading] = useState(false)
  const [onlyErrors, setOnlyErrors] = useState(false)

  const loaded = loadedState.key === sourceKey ? loadedState.doc : null
  const error = loadedState.key === sourceKey ? loadedState.error : null
  const doc = providedDoc ?? loaded

  const loadReadable = async () => {
    if (!eventId) return
    setLoading(true)
    try {
      const res = partnerCode
        ? await readableX12Api.partnerEventReadable(partnerCode, eventId, 2000)
        : await readableX12Api.eventReadable(eventId, 2000)
      setLoadedState({ key: sourceKey, doc: res, error: null })
      setOnlyErrors(false)
    } catch (e) {
      setLoadedState({
        key: sourceKey,
        doc: null,
        error: e instanceof Error ? e.message : "可读化 X12 解析失败",
      })
    } finally {
      setLoading(false)
    }
  }

  if (!doc && !partnerCode && !eventId) {
    return null
  }

  const visibleSegments = doc
    ? onlyErrors
      ? doc.segments.filter((s) => s.errors.length > 0)
      : doc.segments
    : []

  return (
    <section className="space-y-3 rounded-md border bg-card p-4 text-sm">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div>
          <h4 className="font-semibold">可读化 X12 字典视图</h4>
          <p className="text-xs text-muted-foreground">
            确定性映射各段与数据元素中文语义、标准码表及伙伴实施指南违规项
          </p>
        </div>
        {!providedDoc && eventId && (
          <Button
            type="button"
            variant="outline"
            size="sm"
            disabled={loading}
            onClick={loadReadable}
          >
            {loading ? "正在解析..." : doc ? "重新解析 X12" : "加载可读化 X12 视图"}
          </Button>
        )}
      </div>

      {error && (
        <div className="rounded border border-amber-300 bg-amber-50 px-3 py-2 text-xs text-amber-900">
          {error}
        </div>
      )}

      {doc && (
        <div className="space-y-3">
          <div className="flex flex-wrap items-center gap-2 rounded bg-muted/40 px-3 py-2 text-xs">
            <Badge variant="outline">
              单据类型：{doc.docType || "未识别"}
            </Badge>
            <span>
              控制号：{doc.interchangeControlNumber || "-"} · {doc.senderId || "?"} →{" "}
              {doc.receiverId || "?"}
            </span>
            <span>
              段数：{doc.displayedSegments} / {doc.totalSegments}
            </span>
            <Badge variant={doc.errors.length > 0 ? "destructive" : "secondary"}>
              {doc.errors.length > 0
                ? `${doc.errors.length} 项校验违规`
                : "校验通过"}
            </Badge>
            <Badge variant="outline">
              {doc.guideApplied ? "已应用实施指南" : "基础语法模式"}
            </Badge>
          </div>

          <p className="text-xs text-muted-foreground">{doc.guideSummary}</p>

          {doc.truncated && (
            <div className="rounded border border-amber-300 bg-amber-50 px-3 py-2 text-xs text-amber-900">
              大报文保护已触发：当前仅展示前 {doc.displayedSegments} 段（总计{" "}
              {doc.totalSegments} 段），完整原文请使用原文下载功能。
            </div>
          )}

          {doc.errors.length > 0 && (
            <div className="space-y-1.5 rounded border border-destructive/40 bg-destructive/5 p-3">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <span className="text-xs font-semibold text-destructive">
                  检出违规明细（{doc.errors.length}）
                </span>
                <label className="flex cursor-pointer items-center gap-1.5 text-xs">
                  <input
                    type="checkbox"
                    checked={onlyErrors}
                    onChange={(e) => setOnlyErrors(e.target.checked)}
                  />
                  仅看异常段
                </label>
              </div>
              <ul className="space-y-1 text-xs">
                {doc.errors.map((err, idx) => (
                  <li key={`${err.code}-${err.position}-${idx}`}>
                    <span className="font-mono font-semibold">
                      #{err.position} {err.segmentTag}
                      {err.location ? `[${err.location}]` : ""}
                    </span>{" "}
                    <span className="text-muted-foreground">({err.code})</span>{" "}
                    <span>{err.message}</span>
                  </li>
                ))}
              </ul>
            </div>
          )}

          <div className="max-h-[420px] space-y-2 overflow-y-auto pr-1">
            {visibleSegments.length === 0 ? (
              <p className="text-xs text-muted-foreground">没有可展示的 X12 段</p>
            ) : (
              visibleSegments.map((seg) => {
                const segFailed = seg.errors.length > 0
                return (
                  <div
                    key={`${seg.segmentPosition}-${seg.tag}`}
                    className={`rounded border p-3 ${
                      segFailed
                        ? "border-destructive/60 bg-destructive/5"
                        : "border-border bg-background"
                    }`}
                  >
                    <div className="mb-2 flex flex-wrap items-center justify-between gap-2">
                      <div className="flex flex-wrap items-center gap-2">
                        <span className="font-mono text-xs text-muted-foreground">
                          #{seg.segmentPosition}
                        </span>
                        <Badge variant={segFailed ? "destructive" : "outline"}>
                          {seg.tag}
                        </Badge>
                        <span className="font-medium">{seg.tagName}</span>
                      </div>
                      {seg.transactionSetCode && (
                        <span className="text-xs text-muted-foreground">
                          ST {seg.transactionSetCode} #{seg.transactionControlNumber}
                        </span>
                      )}
                    </div>

                    {seg.errors.length > 0 && (
                      <div className="mb-2 space-y-0.5 text-xs text-destructive">
                        {seg.errors.map((err, i) => (
                          <div key={i}>{err.message}</div>
                        ))}
                      </div>
                    )}

                    {seg.elements.length > 0 && (
                      <div className="overflow-x-auto">
                        <table className="w-full text-left text-xs">
                          <thead>
                            <tr className="border-b text-muted-foreground">
                              <th className="py-1 pr-3 font-medium">元素</th>
                              <th className="py-1 pr-3 font-medium">中文含义</th>
                              <th className="py-1 pr-3 font-medium">报文值</th>
                              <th className="py-1 font-medium">码表 / 异常提示</th>
                            </tr>
                          </thead>
                          <tbody>
                            {seg.elements.map((el) => (
                              <tr
                                key={`${seg.segmentPosition}-${el.code}`}
                                className={
                                  el.hasError
                                    ? "bg-destructive/10 text-destructive"
                                    : "border-b border-border/40 last:border-b-0"
                                }
                              >
                                <td className="py-1 pr-3 font-mono">{el.code}</td>
                                <td className="py-1 pr-3">{el.name}</td>
                                <td className="py-1 pr-3 font-mono font-medium">
                                  {el.value || <span className="text-muted-foreground">(空)</span>}
                                </td>
                                <td className="py-1">
                                  {el.hasError ? (
                                    <span className="font-medium">{el.errorMessage}</span>
                                  ) : (
                                    el.codeMeaning || "-"
                                  )}
                                </td>
                              </tr>
                            ))}
                          </tbody>
                        </table>
                      </div>
                    )}
                  </div>
                )
              })
            )}
          </div>
        </div>
      )}
    </section>
  )
}
