import { As2TracePanel } from "@/components/edi/As2TracePanel"
import { useState } from "react"
import { useRemote } from "@/hooks/useRemote"
import { ordersApi } from "@/services/edi"
import {
  Feedback,
  Loading,
  JsonViewer,
  formatTime,
} from "@/components/common/Controls"
import { ProcessingTimeline } from "@/components/edi/ProcessingTimeline"
import { EdiStatusBadge } from "@/components/edi/EdiStatusBadge"
import { CopyText } from "@/components/common/CopyText"
import { Button } from "@workspace/ui/components/button"
import {
  Tabs,
  TabsList,
  TabsTrigger,
  TabsContent,
} from "@workspace/ui/components/tabs"
import type { OrderJob } from "@/types/edi"
export function OrderTracePanel({ job }: { job: OrderJob }) {
  const trace = useRemote(job.partnerCode + ":" + job.id, () =>
    ordersApi.trace(job.partnerCode, job.id)
  )
  const [attemptId, setAttemptId] = useState("")
  if (trace.loading) return <Loading />
  if (trace.error || !trace.data)
    return <Feedback error={trace.error || "未查询到订单链路"} />
  const t = trace.data,
    current = t.attempts.find((x) => x.id === attemptId) || t.attempts[0]
  const request = current ? t.requests[current.id] : undefined
  const response = current ? t.responses?.[current.id] : undefined
  let responseDisplay: unknown = response?.body
  if (response?.body) {
    try {
      responseDisplay = JSON.parse(response.body)
    } catch {
      /* Non-JSON responses remain text. */
    }
  }
  const formatted =
    t.rawX12 && t.rawX12.length > 105 && t.rawX12.startsWith("ISA")
      ? t.rawX12.split(t.rawX12[105]).join(t.rawX12[105] + "\n")
      : t.rawX12
  return (
    <div className="space-y-5">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <p className="font-mono text-xs break-all">
          Message-ID：
          {t.event?.messageId ||
            t.source?.messageId ||
            t.run?.messageId ||
            "未保存"}
        </p>
        <CopyText
          value={
            t.event?.messageId || t.source?.messageId || t.run?.messageId || ""
          }
          label="复制 Message-ID"
        />
      </div>
      {t.event && (
        <div className="rounded border p-4">
          <div className="mb-2 flex flex-wrap items-center gap-3">
            <EdiStatusBadge status={t.event.status} />
            <span className="muted">
              {formatTime(t.event.timestamp)} · {t.event.bytes} 字节
            </span>
          </div>
          <p>{t.event.detail}</p>
        </div>
      )}
      <Tabs defaultValue="x12">
        <TabsList className="mb-4 flex h-auto flex-wrap">
          <TabsTrigger value="x12">原始 X12</TabsTrigger>
          <TabsTrigger value="xml">解析 XML</TabsTrigger>
          <TabsTrigger value="mapped">映射 XML</TabsTrigger>
          <TabsTrigger value="json">订单 JSON</TabsTrigger>
          <TabsTrigger value="delivery">推送记录</TabsTrigger>
          <TabsTrigger value="logs">链路日志</TabsTrigger>
        </TabsList>
        <TabsContent value="x12">
          {t.rawX12 ? (
            <>
              <div className="mb-3 flex justify-end">
                <CopyText value={t.rawX12} label="复制原始报文" />
              </div>
              <JsonViewer value={formatted} />
              <p className="muted mt-2">
                AS2 验签解密后的接收原文；展示按段换行，复制保留原始格式。
              </p>
            </>
          ) : (
            <p className="empty">原始报文未保存或已被清理。</p>
          )}
        </TabsContent>
        <TabsContent value="xml">
          {t.source?.xml ? (
            <>
              <div className="mb-3 flex justify-end">
                <CopyText value={t.source.xml} label="复制 XML" />
              </div>
              <JsonViewer value={t.source.xml} />
            </>
          ) : (
            <p className="empty">没有保存 XML，可能尚未解析或解析失败。</p>
          )}
        </TabsContent>
        <TabsContent value="mapped">
          {t.mapping ? (
            <>
              <p className="mb-3 text-sm text-muted-foreground">
                实际执行映射版本 v{t.mapping.revision} ·
                同一报文的订单共享转换存档
              </p>
              <div className="grid gap-4 lg:grid-cols-2">
                <div>
                  <h3 className="mb-2 font-medium">MAP 源 XML</h3>
                  <JsonViewer value={t.mapping.sourceXml} />
                </div>
                <div>
                  <h3 className="mb-2 font-medium">
                    MAP 目标 XML / JSON 节点输入
                  </h3>
                  <JsonViewer value={t.mapping.targetXml} />
                </div>
              </div>
            </>
          ) : (
            <p className="empty">
              历史订单没有映射 XML 存档；新接收订单会自动保存。
            </p>
          )}
        </TabsContent>
        <TabsContent value="json">
          <JsonViewer value={t.job.body} />
          <p className="muted mt-2">
            该订单的映射存档。实际发送结构可能经兼容处理，以推送记录中的请求为准。
          </p>
        </TabsContent>
        <TabsContent value="delivery">
          {t.attempts.length ? (
            <div className="space-y-4">
              <div className="flex flex-wrap gap-2">
                {t.attempts.map((a) => (
                  <Button
                    key={a.id}
                    variant={a.id === current?.id ? "default" : "outline"}
                    size="sm"
                    onClick={() => setAttemptId(a.id)}
                  >
                    {formatTime(a.startedAt)} · {a.status}
                  </Button>
                ))}
              </div>
              {current && (
                <div className="rounded border p-4">
                  <div className="mb-2 flex flex-wrap gap-3">
                    <EdiStatusBadge status={current.status} />
                    <span className="muted">
                      开始 {formatTime(current.startedAt)} · 完成{" "}
                      {current.finishedAt
                        ? formatTime(current.finishedAt)
                        : "尚未完成"}
                    </span>
                  </div>
                  <p className="break-words whitespace-pre-wrap">
                    {current.detail || "暂无结果摘要"}
                  </p>
                  <div className="my-4 space-y-3 border-t pt-4">
                    <h4 className="font-medium">内部接口响应</h4>
                    {response ? (
                      <>
                        <p className="text-sm">
                          {response.httpStatus !== null
                            ? `HTTP ${response.httpStatus}`
                            : "未收到 HTTP 响应"}{" "}
                          · {formatTime(response.timestamp)}
                        </p>
                        {response.error && (
                          <p className="text-sm text-destructive">
                            {response.error}
                          </p>
                        )}
                        {response.body ? (
                          <>
                            <JsonViewer value={responseDisplay} />
                            <CopyText
                              value={response.body}
                              label="复制响应正文"
                            />
                          </>
                        ) : (
                          <p className="muted">
                            {response.httpStatus !== null
                              ? "响应正文为空。"
                              : "没有可用的响应正文，请核对内部系统处理结果。"}
                          </p>
                        )}
                        {response.truncated && (
                          <p className="text-sm text-destructive">
                            响应超过 64 KiB，仅保留前 64 KiB，内容已截断。
                          </p>
                        )}
                      </>
                    ) : (
                      <p className="muted">
                        此历史记录未保存响应正文，无法补回。
                      </p>
                    )}
                  </div>
                  {request ? (
                    <>
                      <p className="my-3 font-mono text-xs break-all">
                        POST {request.endpoint}
                      </p>
                      <JsonViewer value={request.body} />
                      <CopyText
                        value={JSON.stringify(request.body, null, 2)}
                        label="复制实际请求 JSON"
                      />
                    </>
                  ) : (
                    <p className="muted mt-3">
                      此记录没有请求快照（历史推送或人工核对），不重新拼装并冒充实际请求。
                    </p>
                  )}
                  <p className="muted mt-3">
                    最近100次推送及人工核对记录；响应中回显的鉴权 token 已脱敏。
                  </p>
                </div>
              )}
            </div>
          ) : (
            <p className="empty">暂无推送记录。</p>
          )}
        </TabsContent>
        <TabsContent value="logs">
          {t.run ? (
            <ProcessingTimeline run={t.run} />
          ) : (
            <p className="empty">暂无关联执行日志。</p>
          )}
          {t.event?.id && (
            <As2TracePanel
              key={t.event.id}
              partner={job.partnerCode}
              eventId={t.event.id}
            />
          )}
          <p className="muted mt-3">
            同一报文中的多个订单共享接收与转换日志，各订单推送记录分别展示。
          </p>
        </TabsContent>
      </Tabs>
    </div>
  )
}
