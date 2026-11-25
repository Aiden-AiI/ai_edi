import { currentTab, subNavigation } from "@/components/layout/navigation"
import { PageHeader } from "@/components/layout/PageHeader"
import { ArchiveSettings } from "./ArchiveSettings"
import { useState, type ReactNode } from "react"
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
  ediSettingsApi,
  type EdiSettings,
  type EdiSettingsView,
  type StorageChecks,
} from "@/services/ediSettings"

const fields = {
  as2DataDir: { label: "AS2 与 846 存储目录", property: "edi.as2.data-dir" },
  storageRoot: { label: "业务文件与临时目录", property: "edi.storage.root" },
  receiveConcurrency: {
    label: "接收并发上限",
    property: "edi.as2.receive-concurrency",
  },
  orderGlobalConcurrency: {
    label: "全局处理并发",
    property: "edi.order850.concurrency.global",
  },
  orderPerPartnerConcurrency: {
    label: "单伙伴处理并发",
    property: "edi.order850.concurrency.per-partner",
  },
  orderQueueCapacity: {
    label: "线程池排队容量",
    property: "edi.order850.concurrency.queue-capacity",
  },
  orderLeaseMs: {
    label: "任务租约（毫秒）",
    property: "edi.order850.lease-ms",
  },
  orderPollMs: {
    label: "队列轮询间隔（毫秒）",
    property: "edi.order850.poll-ms",
  },
} satisfies Record<keyof EdiSettings, { label: string; property: string }>
const bytes = (value: number) => {
  const units = ["B", "KiB", "MiB", "GiB", "TiB", "PiB"]
  let unit = 0
  while (value >= 1024 && unit < units.length - 1) {
    value /= 1024
    unit++
  }
  return `${value.toLocaleString("zh-CN", { maximumFractionDigits: 1 })} ${units[unit]}`
}
function SettingsDialog({
  title,
  description,
  children,
  busy = false,
  confirm,
  close,
}: {
  title: string
  description: string
  children?: ReactNode
  busy?: boolean
  confirm?: () => void
  close: () => void
}) {
  return (
    <Dialog
      open
      onOpenChange={(open) => {
        if (!open && !busy) close()
      }}
    >
      <DialogContent
        showCloseButton={!busy}
        className="max-h-[85dvh] overflow-y-auto rounded-md sm:max-w-xl"
      >
        <DialogHeader className="pr-8">
          <DialogTitle>{title}</DialogTitle>
          <DialogDescription>{description}</DialogDescription>
        </DialogHeader>
        {children}
        <DialogFooter>
          <Button
            type="button"
            className="h-9"
            variant={confirm ? "outline" : "default"}
            disabled={busy}
            onClick={close}
          >
            {confirm ? "取消" : "知道了"}
          </Button>
          {confirm && (
            <Button
              type="button"
              className="h-9"
              disabled={busy}
              onClick={confirm}
            >
              {busy ? "保存中…" : "确认保存"}
            </Button>
          )}
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}
export function EdiSettingsPage({ tab = "" }: { tab?: string }) {
  const section = currentTab("edi-settings", tab)
  const remote = useRemote("edi-settings", ediSettingsApi.get)
  const [dismissedError, setDismissedError] = useState("")
  const sectionLabel =
    subNavigation["edi-settings"]!.find(([id]) => id === section)?.[1] ||
    "目录与并发"
  return (
    <div className="space-y-4">
      <PageHeader
        eyebrow={`EDI RUNTIME · ${section.toUpperCase()}`}
        title="EDI 设置"
        description={sectionLabel}
      />
      {remote.error && remote.error !== dismissedError && (
        <SettingsDialog
          title="加载失败"
          description={remote.error}
          close={() => setDismissedError(remote.error)}
        />
      )}
      {remote.loading && !remote.data ? (
        <Loading />
      ) : remote.data ? (
        section === "archive" ? (
          <ArchiveSettings />
        ) : (
          <SettingsForm
            key={remote.data.revision + JSON.stringify(remote.data.active)}
            initial={remote.data}
          />
        )
      ) : (
        <Button
          className="h-9"
          variant="outline"
          onClick={() => {
            setDismissedError("")
            remote.refresh()
          }}
        >
          重新加载
        </Button>
      )}
    </div>
  )
}
type Popup = {
  title: string
  description: string
  info?: boolean
  checks?: StorageChecks
  confirm?: boolean
}
function SettingsForm({ initial }: { initial: EdiSettingsView }) {
  const [view, setView] = useState(initial)
  const [draft, setDraft] = useState(initial.saved)
  const [busy, setBusy] = useState(false)
  const [popup, setPopup] = useState<Popup | null>(null)
  const dirty = JSON.stringify(draft) !== JSON.stringify(view.saved)
  const storageChanged =
    draft.as2DataDir !== view.active.as2DataDir ||
    draft.storageRoot !== view.active.storageRoot
  const managed = (key: keyof EdiSettings) =>
    view.externallyManaged.includes(fields[key].property)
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
  function save(confirmed: boolean) {
    void run(async () => {
      const saved = await ediSettingsApi.save(draft, view.revision, confirmed)
      setView(saved)
      setDraft(saved.saved)
      return {
        title: "保存成功",
        description: "EDI 设置已保存；需要重启应用才能生效。",
      }
    })
  }
  function change<K extends keyof EdiSettings>(key: K, value: EdiSettings[K]) {
    setDraft((current) => ({ ...current, [key]: value }))
  }
  const numeric = (key: keyof EdiSettings, min: number, max?: number) => (
    <Field label={fields[key].label}>
      <Input
        className="h-9"
        type="number"
        required
        min={min}
        max={max}
        step={1}
        value={
          typeof draft[key] === "number" && !Number.isFinite(draft[key])
            ? ""
            : draft[key]
        }
        disabled={busy || managed(key)}
        onChange={(e) =>
          change(
            key,
            e.target.value === "" ? Number.NaN : Number(e.target.value)
          )
        }
      />
    </Field>
  )
  return (
    <>
      <form
        noValidate
        className="space-y-5"
        onSubmit={(e) => {
          e.preventDefault()
          const invalid = Array.from(
            e.currentTarget.querySelectorAll("input")
          ).find((input) => !input.checkValidity())
          if (invalid) {
            setPopup({
              title: "输入有误",
              description: `请检查“${invalid.labels?.[0]?.textContent ?? "配置"}”的输入值。`,
            })
            return
          }
          if (storageChanged)
            setPopup({
              title: "确认修改存储目录",
              description:
                "新目录将在重启后生效。请在重启前暂停业务，将旧目录中的历史文件、AS2 身份、策略和回执完整迁移，并核对权限与校验和。确认保存即表示你已了解切换影响，并会完成迁移。",
              confirm: true,
            })
          else save(false)
        }}
      >
        <section className="surface space-y-4 p-5">
          <div className="flex flex-wrap items-center justify-between gap-3">
            <h2 className="font-semibold">文件存储</h2>
            <Button
              type="button"
              className="h-9"
              variant="outline"
              disabled={busy}
              onClick={() =>
                void run(async () => ({
                  title: "存储检查通过",
                  description:
                    "两个目录的读写、文件锁、原子重命名与刷盘检查已通过。",
                  checks: await ediSettingsApi.check(draft),
                }))
              }
            >
              {busy ? "处理中…" : "检查存储目录"}
            </Button>
          </div>
          <div className="grid gap-4 lg:grid-cols-2">
            {(["as2DataDir", "storageRoot"] as const).map((key) => (
              <Field key={key} label={fields[key].label}>
                <Input
                  className="h-9"
                  required
                  value={draft[key]}
                  disabled={busy || managed(key)}
                  onChange={(e) => change(key, e.target.value)}
                  placeholder={
                    key === "as2DataDir" ? "/storage/as2" : "/storage/edi"
                  }
                />
              </Field>
            ))}
          </div>
        </section>
        <section className="surface space-y-4 p-5">
          <h2 className="font-semibold">AS2 接收</h2>
          <div className="grid gap-4 md:grid-cols-2">
            {numeric("receiveConcurrency", 1, 64)}
          </div>
        </section>
        <section className="surface space-y-4 p-5">
          <h2 className="font-semibold">850 订单处理</h2>
          <div className="grid gap-x-6 gap-y-4 md:grid-cols-2 xl:grid-cols-3">
            {numeric("orderGlobalConcurrency", 1, 64)}
            {numeric(
              "orderPerPartnerConcurrency",
              1,
              draft.orderGlobalConcurrency
            )}
            {numeric("orderQueueCapacity", 1, 10000)}
            {numeric("orderLeaseMs", 90000)}
            {numeric("orderPollMs", 100, 60000)}
          </div>
        </section>
        <footer className="flex flex-wrap items-center justify-between gap-3">
          <Button
            type="button"
            className="h-9"
            variant="outline"
            disabled={busy}
            onClick={() =>
              setPopup({
                title: "配置说明",
                description: view.restartRequired
                  ? "已保存的配置等待应用重启后生效。"
                  : "保存配置后，在下次启动时生效。",
                info: true,
              })
            }
          >
            配置说明
          </Button>
          <div className="flex gap-3">
            <Button
              type="button"
              className="h-9"
              variant="outline"
              disabled={busy}
              onClick={() =>
                void run(async () => {
                  const latest = await ediSettingsApi.get()
                  setView(latest)
                  setDraft(latest.saved)
                  return { title: "加载成功", description: "已重新加载配置。" }
                })
              }
            >
              重新加载
            </Button>
            <Button type="submit" className="h-9" disabled={busy || !dirty}>
              {busy ? "处理中…" : "保存配置"}
            </Button>
          </div>
        </footer>
      </form>
      {popup && (
        <SettingsDialog
          title={popup.title}
          description={popup.description}
          busy={busy}
          close={() => setPopup(null)}
          confirm={popup.confirm ? () => save(true) : undefined}
        >
          {popup.checks && (
            <div className="space-y-3">
              {[popup.checks.as2, popup.checks.edi].map((check, i) => (
                <div key={i} className="rounded-md border p-3 text-sm">
                  <strong>{i === 0 ? "AS2 存储" : "业务存储"}</strong>
                  <p className="mt-1 font-mono text-xs break-all">
                    {check.path}
                  </p>
                  <p className="mt-2">
                    文件系统 {check.type} · 总量 {bytes(check.totalBytes)} ·
                    可用 {bytes(check.usableBytes)}
                  </p>
                </div>
              ))}
              <p className="text-xs text-muted-foreground">
                同一 NAS
                的容量不要相加。目录检查不代替跨服务器文件锁、性能和断电恢复验证。
              </p>
            </div>
          )}
          {popup.info && (
            <div className="space-y-4 text-sm">
              <p>
                存储目录需提前挂载并创建，使用应用可见的绝对路径。新端口原文共享存储在
                AS2
                根目录，数据库保存预览和引用；不支持直接填写对象存储或网页网盘地址。
              </p>
              <p>
                AS2 和订单全局并发为
                1–64，单伙伴并发不能超过全局并发；排队容量为 1–10000，租约至少
                90000 毫秒，轮询间隔为 100–60000 毫秒。
              </p>
              <p>
                存储检查会创建并清除少量临时文件。提高并发前，应评估服务器和 NAS
                性能。
              </p>
              {view.externallyManaged.length > 0 && (
                <p>
                  以下字段由环境变量或启动参数管理，需在部署环境移除覆盖后才能通过页面修改：
                  {(Object.keys(fields) as (keyof EdiSettings)[])
                    .filter(managed)
                    .map((key) => fields[key].label)
                    .join("、")}
                  。
                </p>
              )}
              <div>
                <h3 className="mb-2 font-semibold">当前生效值</h3>
                <dl className="space-y-2">
                  {(Object.keys(fields) as (keyof EdiSettings)[]).map((key) => (
                    <div key={key} className="grid gap-1 sm:grid-cols-2">
                      <dt className="text-muted-foreground">
                        {fields[key].label}
                      </dt>
                      <dd className="font-mono break-all">
                        {view.active[key]}
                      </dd>
                    </div>
                  ))}
                </dl>
              </div>
              <p className="text-xs break-all text-muted-foreground">
                设置文件：{view.configFile}。部署时需持久化挂载。
              </p>
            </div>
          )}
        </SettingsDialog>
      )}
    </>
  )
}
