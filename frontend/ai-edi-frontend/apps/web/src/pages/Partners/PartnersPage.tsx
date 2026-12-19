import { useState } from "react"
import { Button } from "@workspace/ui/components/button"
import {
  Dialog,
  DialogContent,
  DialogHeader,
  DialogTitle,
  DialogDescription,
} from "@workspace/ui/components/dialog"
import { Input } from "@workspace/ui/components/input"
import { Field, Choice, Feedback } from "@/components/common/Controls"
import { EdiStatusBadge } from "@/components/edi/EdiStatusBadge"
import { useRemote } from "@/hooks/useRemote"
import { partnersApi } from "@/services/edi"
import { goPartner } from "@/hooks/useRoute"
import type { Partner } from "@/types/edi"
import type { ColumnDef } from "@tanstack/react-table"
import { DataTable } from "@/components/common/DataTable"
import { PartnerForm } from "./PartnerForm"
import { PartnerConfigurationTabs } from "./PartnerConfiguration"
import { PartnerOnboardingWizard } from "./PartnerOnboardingWizard"
import { As2Panel } from "./As2Panel"
import { PageHeader } from "@/components/layout/PageHeader"
const initial: Partner = {
  partnerCode: "",
  partnerName: "",
  status: "DISABLED",
  mode: "LIVE",
  as2Id: "",
  selfAs2Id: "",
  as2Url: "",
  signAlgorithm: "SHA-256",
  encryptAlgorithm: "AES256_CBC",
  compress: false,
  mdnMode: "SYNC",
  mdnSigned: true,
  connectTimeoutMs: 30000,
  readTimeoutMs: 120000,
  x12Version: "00401",
  gsVersion: "004010",
  usageIndicator: "T",
  elementSeparator: "*",
  segmentTerminator: "~",
  componentSeparator: ">",
}
export function PartnersPage({ partner }: { partner: string }) {
  const list = useRemote("partners", partnersApi.list),
    [search, setSearch] = useState(""),
    [status, setStatus] = useState(""),
    [page, setPage] = useState(1),
    [size, setSize] = useState(10),
    [draft, setDraft] = useState(false),
    [wizardOpen, setWizardOpen] = useState(false),
    [selfOpen, setSelfOpen] = useState(false),
    [notice, setNotice] = useState("")
  const selected = draft
    ? null
    : list.data?.find((p) => p.partnerCode === partner)
  const filtered = list.error
    ? []
    : (list.data || []).filter(
        (p) =>
          (!status || p.status === status) &&
          [p.partnerCode, p.partnerName, p.as2Id]
            .join(" ")
            .toLowerCase()
            .includes(search.trim().toLowerCase())
      )
  const currentPage = Math.min(
    page,
    Math.max(1, Math.ceil(filtered.length / size))
  )
  const openPartner = (code: string) => {
    setDraft(false)
    setWizardOpen(false)
    setSelfOpen(false)
    goPartner("partners", code)
  }
  const columns: ColumnDef<Partner>[] = [
    {
      accessorKey: "partnerName",
      header: "伙伴名称",
      enableHiding: false,
      cell: ({ row }) => (
        <div className="space-y-1">
          <button
            className="text-left font-medium text-primary hover:underline"
            onClick={() => openPartner(row.original.partnerCode)}
          >
            {row.original.partnerName || row.original.partnerCode}
          </button>
          {row.original.partnerCode === partner && !draft && (
            <p className="text-xs text-muted-foreground">当前查看</p>
          )}
        </div>
      ),
    },
    {
      accessorKey: "partnerCode",
      header: "伙伴编码",
      cell: ({ getValue }) => (
        <span className="font-mono text-xs">{String(getValue())}</span>
      ),
    },
    {
      accessorKey: "status",
      header: "状态",
      cell: ({ row }) => <EdiStatusBadge status={row.original.status} />,
    },
    {
      accessorKey: "as2Id",
      header: "对方 AS2 ID",
      cell: ({ getValue }) => (
        <span className="font-mono text-xs">{String(getValue() || "—")}</span>
      ),
    },
    {
      accessorKey: "as2Url",
      header: "对方接收地址",
      cell: ({ getValue }) => (
        <span
          className="block max-w-72 truncate"
          title={String(getValue() || "")}
        >
          {String(getValue() || "—")}
        </span>
      ),
    },
    {
      accessorKey: "mdnMode",
      header: "MDN 模式",
      cell: ({ getValue }) =>
        ({ SYNC: "同步", ASYNC: "异步" })[String(getValue())] ||
        String(getValue() || "—"),
    },
    {
      id: "actions",
      header: "操作",
      enableSorting: false,
      enableHiding: false,
      cell: ({ row }) => (
        <Button
          variant="ghost"
          size="sm"
          onClick={() => openPartner(row.original.partnerCode)}
        >
          查看配置
        </Button>
      ),
    },
  ]
  return (
    <div className="partner-workspace space-y-4">
      <PageHeader
        eyebrow="PARTNER NETWORK · AS2 & X12"
        title="交易伙伴"
        description="统一管理交易伙伴档案、AS2 加密签名证书、X12 信封参数及伙伴级实施指南规则。"
      />
      <Feedback error={list.error} notice={notice} />
      <section className="surface">
        <div className="section-head">
          <h2>伙伴目录（{filtered.length}）</h2>
        </div>
        <div className="filter-bar partner-filter-bar">
          <Field label="查找伙伴">
            <Input
              type="search"
              aria-label="查找伙伴"
              placeholder="名称 / 编码 / AS2 ID"
              value={search}
              onChange={(e) => {
                setSearch(e.target.value)
                setPage(1)
              }}
            />
          </Field>
          <Choice
            label="伙伴状态"
            value={status}
            options={[
              ["", "全部状态"],
              ["ENABLED", "已启用"],
              ["DISABLED", "已停用"],
            ]}
            onChange={(v) => {
              setStatus(v)
              setPage(1)
            }}
          />
          <Button
            variant="outline"
            onClick={() => {
              setSearch("")
              setStatus("")
              setPage(1)
            }}
          >
            重置
          </Button>
        </div>
        <div className="partner-action-bar">
          <div className="partner-secondary-actions">
            <Button
              variant="outline"
              onClick={() => {
                setDraft(false)
                setSelfOpen(true)
              }}
            >
              本方 AS2 配置
            </Button>
            <Button variant="outline" onClick={list.refresh}>
              刷新伙伴
            </Button>
          </div>
          <div className="flex gap-2">
            <Button
              variant="outline"
              onClick={() => {
                setSelfOpen(false)
                setDraft(false)
                setWizardOpen(true)
              }}
            >
              一键接入向导
            </Button>
            <Button
              onClick={() => {
                setSelfOpen(false)
                setWizardOpen(false)
                setDraft(true)
              }}
            >
              新建伙伴
            </Button>
          </div>
        </div>
        <DataTable
          rows={filtered.slice((currentPage - 1) * size, currentPage * size)}
          columns={columns}
          loading={list.loading}
          total={filtered.length}
          page={currentPage}
          size={size}
          onPage={setPage}
          onSize={(v) => {
            setSize(v)
            setPage(1)
          }}
          label="交易伙伴列表"
          showLabel={false}
        />
      </section>
      <Dialog
        open={!!selected || draft || wizardOpen || selfOpen}
        onOpenChange={(open) => {
          if (!open) {
            setDraft(false)
            setWizardOpen(false)
            setSelfOpen(false)
            goPartner("partners", "")
          }
        }}
      >
        <DialogContent
          showCloseButton={false}
          className="flex max-h-[90dvh] w-[calc(100%-2rem)] max-w-[1440px] flex-col gap-0 rounded-md p-0 text-sm sm:max-w-[1440px]"
        >
          <DialogHeader className="shrink-0 border-b px-6 py-4">
            <div className="flex items-center justify-between gap-4">
              <DialogTitle className="text-lg font-semibold">
                {selfOpen
                  ? "本方 AS2 身份与接收地址"
                  : wizardOpen
                    ? "伙伴一键接入向导"
                    : draft
                      ? "新建交易伙伴"
                      : "交易伙伴配置 · " + (selected?.partnerName || partner)}
              </DialogTitle>
              <Button
                variant="ghost"
                size="sm"
                aria-label="关闭配置弹窗"
                onClick={() => {
                  setDraft(false)
                  setWizardOpen(false)
                  setSelfOpen(false)
                  goPartner("partners", "")
                }}
              >
                关闭
              </Button>
            </div>
            <DialogDescription>
              {selfOpen
                ? "管理本方身份、公钥与对外接收地址"
                : wizardOpen
                  ? "四步完成伙伴档案、公钥证书解析、就绪度校验与 AS2 测试发送"
                  : "伙伴档案与工作流节点配置"}
            </DialogDescription>
          </DialogHeader>
          <div className="min-h-0 overflow-y-auto overscroll-contain px-6 py-5">
            {selfOpen ? (
              <As2Panel code="" />
            ) : wizardOpen ? (
              <PartnerOnboardingWizard
                initialPartner={selected ?? null}
                emptyDraft={initial}
                onPartnerChanged={() => list.refresh()}
                onFinished={(code) => {
                  setWizardOpen(false)
                  list.refresh()
                  goPartner("partners", code)
                }}
              />
            ) : draft ? (
              <PartnerForm
                partner={initial}
                editing={false}
                onResourceChanged={() => list.refresh()}
                onSave={(code) => {
                  setDraft(false)
                  setNotice("伙伴配置已保存到数据库")
                  list.refresh()
                  goPartner("partners", code)
                }}
              />
            ) : (
              selected && (
                <PartnerConfigurationTabs
                  key={selected.partnerCode}
                  code={selected.partnerCode}
                  onSaved={() => {
                    list.refresh()
                  }}
                  profile={
                    <PartnerForm
                      key={selected.partnerCode + JSON.stringify(selected)}
                      partner={selected}
                      editing
                      onResourceChanged={() => list.refresh()}
                      onSave={(code) => {
                        setNotice("伙伴配置已保存到数据库")
                        list.refresh()
                        goPartner("partners", code)
                      }}
                    />
                  }
                />
              )
            )}
          </div>
        </DialogContent>
      </Dialog>
    </div>
  )
}
