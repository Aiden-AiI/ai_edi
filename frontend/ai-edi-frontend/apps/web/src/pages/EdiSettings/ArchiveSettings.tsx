import { useState } from "react"
import { Button } from "@workspace/ui/components/button"
import { Input } from "@workspace/ui/components/input"
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@workspace/ui/components/dialog"
import { Field, Loading } from "@/components/common/Controls"
import { useRemote } from "@/hooks/useRemote"
import { errorMessage } from "@/services/api"
import {
  archiveApi,
  type ArchivePolicy,
  type ArchiveStatus,
  type CleanupPreview,
} from "@/services/archive"

type Popup = {
  title: string
  description: string
  confirm?: boolean
  preview?: CleanupPreview[]
}
export function ArchiveSettings() {
  const remote = useRemote("edi-archive", archiveApi.get, {
    pollIntervalMs: 2000,
    shouldPoll: (value) => value.running,
  })
  const [dismissed, setDismissed] = useState("")
  return (
    <section className="surface space-y-4 p-5" aria-label="归档设置">
      <h2 className="font-semibold">数据归档</h2>
      {remote.loading && !remote.data ? (
        <Loading />
      ) : remote.data ? (
        <ArchiveForm status={remote.data} refresh={remote.refresh} />
      ) : (
        <Button
          variant="outline"
          onClick={() => {
            setDismissed("")
            remote.refresh()
          }}
        >
          重新加载归档设置
        </Button>
      )}
      {remote.error && remote.error !== dismissed && (
        <Dialog
          open
          onOpenChange={(open) => {
            if (!open) setDismissed(remote.error)
          }}
        >
          <DialogContent>
            <DialogHeader>
              <DialogTitle>归档设置加载失败</DialogTitle>
              <DialogDescription>{remote.error}</DialogDescription>
            </DialogHeader>
            <DialogFooter>
              <Button onClick={() => setDismissed(remote.error)}>知道了</Button>
            </DialogFooter>
          </DialogContent>
        </Dialog>
      )}
    </section>
  )
}
function ArchiveForm({
  status,
  refresh,
}: {
  status: ArchiveStatus
  refresh: () => void
}) {
  const [draft, setDraft] = useState(status.policy)
  const [busy, setBusy] = useState(false)
  const [popup, setPopup] = useState<Popup | null>(null)
  const dirty = JSON.stringify(draft) !== JSON.stringify(status.policy)
  async function run(work: () => Promise<Popup>) {
    setBusy(true)
    try {
      setPopup(await work())
    } catch (error) {
      setPopup({ title: "操作失败", description: errorMessage(error) })
    } finally {
      setBusy(false)
    }
  }
  const number = (
    key: keyof Pick<
      ArchivePolicy,
      "hotDays" | "batchSize" | "intervalMs" | "previewDays"
    >,
    label: string,
    min: number,
    max: number
  ) => (
    <Field label={label}>
      <Input
        className="h-9"
        type="number"
        required
        min={min}
        max={max}
        step={1}
        value={Number.isFinite(draft[key]) ? draft[key] : ""}
        disabled={busy}
        onChange={(e) =>
          setDraft((v) => ({
            ...v,
            [key]: e.target.value ? Number(e.target.value) : Number.NaN,
          }))
        }
      />
    </Field>
  )
  return (
    <>
      <form
        noValidate
        className="space-y-4"
        onSubmit={(e) => {
          e.preventDefault()
          const invalid = Array.from(
            e.currentTarget.querySelectorAll("input")
          ).find((input) => !input.checkValidity())
          if (invalid || draft.previewDays <= draft.hotDays) {
            setPopup({
              title: "输入有误",
              description:
                "请检查归档参数；清理预览保留期必须大于热数据保留期。",
            })
            return
          }
          void run(async () => {
            setDraft(await archiveApi.save(draft))
            refresh()
            return {
              title: "保存成功",
              description: "归档策略已保存并立即生效。",
            }
          })
        }}
      >
        <label className="flex items-center gap-2 text-sm">
          <input
            type="checkbox"
            className="h-4 w-4"
            checked={draft.enabled}
            disabled={busy}
            onChange={(e) =>
              setDraft((v) => ({ ...v, enabled: e.target.checked }))
            }
          />
          自动归档
        </label>
        <div className="grid gap-4 md:grid-cols-2 xl:grid-cols-4">
          {number("hotDays", "热数据保留（天）", 1, 3650)}
          {number("batchSize", "每类归档批次上限", 1, 500)}
          {number("intervalMs", "执行间隔（毫秒）", 10000, 86400000)}
          {number(
            "previewDays",
            "清理预览保留期（天）",
            draft.hotDays + 1,
            36500
          )}
        </div>
        <div className="flex flex-wrap gap-2">
          <Button type="submit" className="h-9" disabled={busy || !dirty}>
            保存归档策略
          </Button>
          <Button
            type="button"
            variant="outline"
            className="h-9"
            disabled={busy}
            onClick={() =>
              void run(async () => {
                setDraft((await archiveApi.get()).policy)
                refresh()
                return {
                  title: "已重新读取",
                  description: "已载入最新归档策略。",
                }
              })
            }
          >
            重新读取策略
          </Button>
          <Button
            type="button"
            variant="outline"
            className="h-9"
            disabled={busy || status.running}
            onClick={() =>
              setPopup({
                title: "执行一批归档",
                description:
                  "按已保存策略归档超过保留期的已完成记录。原文和业务任务保留，归档记录可在历史列表查看。",
                confirm: true,
              })
            }
          >
            归档一批
          </Button>
          <Button
            type="button"
            variant="outline"
            className="h-9"
            disabled={busy}
            onClick={() =>
              void run(async () => ({
                title: "清理预览",
                description:
                  "仅预览超过保留期的历史记录。SQL 与 NAS 引用未完全解除前，不执行删除。",
                preview: await archiveApi.preview(),
              }))
            }
          >
            清理预览
          </Button>
        </div>
      </form>
      <div className="flex flex-wrap items-center gap-x-5 gap-y-2 text-sm text-muted-foreground">
        <span>{status.running ? "归档处理中" : "归档空闲"}</span>
        <span>
          最近运行：
          {status.lastRun
            ? new Date(status.lastRun).toLocaleString("zh-CN", {
                hour12: false,
              })
            : "尚未运行"}
        </span>
        <span>
          AS2 {status.events} 条 · 端口 {status.ports} 条 · 跳过{" "}
          {status.skipped} 条
        </span>
        <Button className="h-9" size="sm" variant="outline" onClick={refresh}>
          刷新归档状态
        </Button>
        {status.error && (
          <Button
            variant="outline"
            className="h-9"
            onClick={() =>
              setPopup({ title: "最近归档结果", description: status.error })
            }
          >
            查看异常
          </Button>
        )}
      </div>
      {popup && (
        <Dialog
          open
          onOpenChange={(open) => {
            if (!open && !busy) setPopup(null)
          }}
        >
          <DialogContent
            showCloseButton={!busy}
            className="max-h-[85dvh] overflow-y-auto sm:max-w-xl"
          >
            <DialogHeader>
              <DialogTitle>{popup.title}</DialogTitle>
              <DialogDescription>{popup.description}</DialogDescription>
            </DialogHeader>
            {popup.preview &&
              (popup.preview.length ? (
                <ul className="space-y-3 text-sm">
                  {popup.preview.map((row) => (
                    <li key={row.logId} className="border-b pb-3 last:border-0">
                      <p className="font-medium">
                        {row.partner} · {row.workflow} ·{" "}
                        {new Date(row.timestamp).toLocaleDateString("zh-CN")}
                      </p>
                      <p className="font-mono text-xs break-all text-muted-foreground">
                        {row.logId}
                      </p>
                      <p>{row.reason}</p>
                    </li>
                  ))}
                </ul>
              ) : (
                <p className="text-sm">当前批次没有超过保留期的历史记录。</p>
              ))}
            <DialogFooter>
              <Button
                disabled={busy}
                variant={popup.confirm ? "outline" : "default"}
                onClick={() => setPopup(null)}
              >
                {popup.confirm ? "取消" : "知道了"}
              </Button>
              {popup.confirm && (
                <Button
                  disabled={busy}
                  onClick={() =>
                    void run(async () => {
                      await archiveApi.run()
                      refresh()
                      return {
                        title: "任务已提交",
                        description: "后台正在执行一批归档，可刷新查看结果。",
                      }
                    })
                  }
                >
                  {busy ? "提交中…" : "确认归档"}
                </Button>
              )}
            </DialogFooter>
          </DialogContent>
        </Dialog>
      )}
    </>
  )
}
