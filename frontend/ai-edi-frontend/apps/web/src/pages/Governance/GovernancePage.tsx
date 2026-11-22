import { useState } from "react"
import type { ColumnDef } from "@tanstack/react-table"
import { Button } from "@workspace/ui/components/button"
import { Input } from "@workspace/ui/components/input"
import {
  Choice,
  Feedback,
  Field,
  formatTime,
} from "@/components/common/Controls"
import { DataTable } from "@/components/common/DataTable"
import { useAction, useRemote } from "@/hooks/useRemote"
import {
  governanceApi,
  type AuditLogEntry,
  type RbacRole,
  type UserRoleBinding,
} from "@/services/governance"
import { DataGovernanceSection } from "./DataGovernanceSection"

const ROLE_OPTIONS: [RbacRole, string][] = [
  ["VIEWER", "VIEWER（只读查看）"],
  ["OPERATOR", "OPERATOR（订单/846/异常处置）"],
  ["IMPLEMENTER", "IMPLEMENTER（伙伴与映射实施）"],
  ["ADMIN", "ADMIN（系统治理与全量权限）"],
]

const ROLE_LABELS: Record<string, string> = {
  VIEWER: "只读查看",
  OPERATOR: "运营处置",
  IMPLEMENTER: "实施配置",
  ADMIN: "系统管理员",
}

function formatScopes(raw: string): string[] {
  const parts = raw
    .split(/[,，\s]+/)
    .map((s) => s.trim())
    .filter(Boolean)
  if (!parts.length || parts.includes("*")) return ["*"]
  return Array.from(new Set(parts))
}

function formatEpoch(ms: number): string {
  if (!ms || Number.isNaN(ms)) return "—"
  return formatTime(new Date(ms).toISOString())
}

export function GovernancePage() {
  const principal = useRemote("gov-principal", governanceApi.principal)
  const roles = useRemote("gov-roles", governanceApi.roles)
  const roleAction = useAction()

  const [account, setAccount] = useState("")
  const [role, setRole] = useState<RbacRole>("OPERATOR")
  const [scopesInput, setScopesInput] = useState("*")
  const [notice, setNotice] = useState("")

  const [actorFilter, setActorFilter] = useState("")
  const [partnerFilter, setPartnerFilter] = useState("")
  const [actionFilter, setActionFilter] = useState("")
  const [appliedFilter, setAppliedFilter] = useState({
    actor: "",
    partner: "",
    action: "",
  })
  const [page, setPage] = useState(1)
  const [size, setSize] = useState(20)

  const auditLogs = useRemote(
    `gov-audit-${appliedFilter.actor}-${appliedFilter.partner}-${appliedFilter.action}-${page}-${size}`,
    () =>
      governanceApi.auditLogs({
        actor: appliedFilter.actor,
        partner: appliedFilter.partner,
        action: appliedFilter.action,
        page,
        size,
      })
  )

  const submitRole = () =>
    void roleAction.run(async () => {
      setNotice("")
      const cleanAccount = account.trim()
      if (!cleanAccount) {
        throw new Error("请填写需要授权的员工账号")
      }
      const saved = await governanceApi.saveRole(
        cleanAccount,
        role,
        formatScopes(scopesInput)
      )
      setAccount("")
      setScopesInput("*")
      setNotice(
        `已保存 ${saved.account} 的角色 ${saved.role}（伙伴范围：${saved.partnerScopes.join(", ")}）`
      )
      roles.refresh()
      auditLogs.refresh()
    }, "角色授权已保存")

  const removeRole = (targetAccount: string) =>
    void roleAction.run(async () => {
      setNotice("")
      await governanceApi.deleteRole(targetAccount)
      setNotice(`已移除 ${targetAccount} 的单独角色绑定，将回退默认角色`)
      roles.refresh()
      auditLogs.refresh()
    }, "角色绑定已移除")

  const roleColumns: ColumnDef<UserRoleBinding>[] = [
    {
      accessorKey: "account",
      header: "账号",
      cell: ({ getValue }) => (
        <span className="font-mono text-xs">{String(getValue())}</span>
      ),
    },
    {
      accessorKey: "role",
      header: "角色",
      cell: ({ row }) => {
        const code = String(row.original.role)
        return (
          <span>
            <strong>{code}</strong>
            <span className="ml-1.5 text-xs text-muted-foreground">
              {ROLE_LABELS[code] || ""}
            </span>
          </span>
        )
      },
    },
    {
      id: "partnerScopes",
      header: "伙伴范围",
      cell: ({ row }) => (
        <span className="font-mono text-xs">
          {(row.original.partnerScopes || ["*"]).join(", ")}
        </span>
      ),
    },
    {
      accessorKey: "updatedBy",
      header: "授权操作人",
    },
    {
      accessorKey: "updatedAt",
      header: "更新时间",
      cell: ({ getValue }) => formatEpoch(Number(getValue() || 0)),
    },
    {
      id: "actions",
      header: "操作",
      enableSorting: false,
      enableHiding: false,
      cell: ({ row }) => (
        <div className="flex gap-1.5">
          <Button
            type="button"
            variant="outline"
            size="sm"
            onClick={() => {
              setAccount(row.original.account)
              setRole((row.original.role as RbacRole) || "VIEWER")
              setScopesInput((row.original.partnerScopes || ["*"]).join(","))
            }}
          >
            编辑
          </Button>
          <Button
            type="button"
            variant="ghost"
            size="sm"
            disabled={roleAction.busy}
            onClick={() => removeRole(row.original.account)}
          >
            移除
          </Button>
        </div>
      ),
    },
  ]

  const auditColumns: ColumnDef<AuditLogEntry>[] = [
    {
      accessorKey: "createdAt",
      header: "时间",
      cell: ({ getValue }) => formatEpoch(Number(getValue() || 0)),
    },
    {
      id: "actor",
      header: "操作人",
      cell: ({ row }) => (
        <div>
          <div className="font-mono text-xs">{row.original.actorAccount}</div>
          <div className="text-[11px] text-muted-foreground">
            {row.original.actorRole}
          </div>
        </div>
      ),
    },
    {
      accessorKey: "action",
      header: "动作",
      cell: ({ getValue }) => (
        <span className="font-mono text-xs">{String(getValue())}</span>
      ),
    },
    {
      id: "resource",
      header: "资源对象",
      cell: ({ row }) => (
        <div className="text-xs">
          <span>{row.original.resourceType}</span>
          {row.original.resourceId ? (
            <span className="ml-1 font-mono text-muted-foreground">
              {row.original.resourceId}
            </span>
          ) : null}
        </div>
      ),
    },
    {
      accessorKey: "partnerCode",
      header: "伙伴",
      cell: ({ getValue }) => String(getValue() || "—"),
    },
    {
      id: "summary",
      header: "变更 / 详情",
      cell: ({ row }) => (
        <div className="max-w-md space-y-0.5 text-xs">
          {row.original.beforeSummary ? (
            <div className="truncate text-muted-foreground" title={row.original.beforeSummary}>
              前: {row.original.beforeSummary}
            </div>
          ) : null}
          {row.original.afterSummary ? (
            <div className="truncate" title={row.original.afterSummary}>
              后: {row.original.afterSummary}
            </div>
          ) : null}
        </div>
      ),
    },
    {
      accessorKey: "result",
      header: "结果",
      cell: ({ getValue }) => {
        const res = String(getValue() || "SUCCESS")
        const cls =
          res === "SUCCESS"
            ? "bg-emerald-50 text-emerald-700 border-emerald-200"
            : res === "DENIED"
              ? "bg-amber-50 text-amber-800 border-amber-200"
              : "bg-rose-50 text-rose-700 border-rose-200"
        return (
          <span
            className={`inline-block rounded border px-1.5 py-0.5 text-[11px] font-medium ${cls}`}
          >
            {res}
          </span>
        )
      },
    },
  ]

  const activeError =
    principal.error || roles.error || auditLogs.error || roleAction.error

  return (
    <div className="space-y-6">
      <div className="workspace-heading flex flex-wrap items-start justify-between gap-4">
        <div>
          <span className="eyebrow">SYSTEM GOVERNANCE · RBAC & AUDIT</span>
          <h1>权限与审计</h1>
          <p className="workspace-description">
            管理管理台用户角色与交易伙伴访问范围，并追溯所有写操作与越权拦截审计记录。
          </p>
        </div>
        <div className="heading-actions flex items-center gap-2">
          <Button
            type="button"
            variant="outline"
            onClick={() => {
              principal.refresh()
              roles.refresh()
              auditLogs.refresh()
            }}
          >
            刷新
          </Button>
        </div>
      </div>

      <Feedback error={activeError} notice={notice} />

      {principal.data ? (
        <section className="surface space-y-2">
          <div className="section-head">
            <h2>当前登录主体</h2>
          </div>
          <div className="grid gap-3 text-sm sm:grid-cols-4">
            <div>
              <span className="muted block text-xs">账号 / 姓名</span>
              <strong>
                {principal.data.displayName} ({principal.data.account})
              </strong>
            </div>
            <div>
              <span className="muted block text-xs">角色</span>
              <strong>
                {principal.data.role} · {principal.data.roleLabel}
              </strong>
            </div>
            <div>
              <span className="muted block text-xs">伙伴范围</span>
              <strong className="font-mono text-xs">
                {(principal.data.partnerScopes || ["*"]).join(", ")}
              </strong>
            </div>
            <div>
              <span className="muted block text-xs">认证通道</span>
              <strong>{principal.data.authChannel}</strong>
            </div>
          </div>
        </section>
      ) : null}

      <section className="surface space-y-4">
        <div className="section-head">
          <h2>角色与伙伴范围授权</h2>
        </div>
        <div className="grid gap-3 sm:grid-cols-4">
          <Field label="员工账号">
            <Input
              aria-label="员工账号"
              value={account}
              placeholder="例如 E1002"
              onChange={(e) => setAccount(e.target.value)}
            />
          </Field>
          <Choice
            label="授权角色"
            value={role}
            options={ROLE_OPTIONS}
            onChange={(v) => setRole(v as RbacRole)}
          />
          <Field label="伙伴范围（* 或逗号分隔）">
            <Input
              aria-label="伙伴范围"
              value={scopesInput}
              placeholder="* 或 PARTNER_A,PARTNER_B"
              onChange={(e) => setScopesInput(e.target.value)}
            />
          </Field>
          <div className="flex items-end">
            <Button
              type="button"
              disabled={roleAction.busy}
              onClick={submitRole}
            >
              保存授权
            </Button>
          </div>
        </div>
        <DataTable
          label="已配置账号角色"
          rows={roles.data || []}
          columns={roleColumns}
          loading={roles.loading}
          total={(roles.data || []).length}
        />
      </section>

      <section className="surface space-y-4">
        <div className="section-head">
          <h2>操作与安全审计日志</h2>
        </div>
        <div className="filter-bar">
          <Field label="操作账号">
            <Input
              aria-label="操作账号"
              value={actorFilter}
              placeholder="精确匹配账号"
              onChange={(e) => setActorFilter(e.target.value)}
            />
          </Field>
          <Field label="伙伴编码">
            <Input
              aria-label="审计伙伴编码"
              value={partnerFilter}
              placeholder="如 TARGET"
              onChange={(e) => setPartnerFilter(e.target.value)}
            />
          </Field>
          <Field label="动作标识">
            <Input
              aria-label="动作标识"
              value={actionFilter}
              placeholder="如 RBAC_UPSERT"
              onChange={(e) => setActionFilter(e.target.value)}
            />
          </Field>
          <div className="flex items-end gap-2">
            <Button
              type="button"
              onClick={() => {
                setPage(1)
                setAppliedFilter({
                  actor: actorFilter,
                  partner: partnerFilter,
                  action: actionFilter,
                })
              }}
            >
              查询日志
            </Button>
            <Button
              type="button"
              variant="outline"
              onClick={() => {
                setActorFilter("")
                setPartnerFilter("")
                setActionFilter("")
                setPage(1)
                setAppliedFilter({ actor: "", partner: "", action: "" })
              }}
            >
              重置
            </Button>
          </div>
        </div>
        <DataTable
          label="管理台操作审计记录"
          rows={auditLogs.data?.items || []}
          columns={auditColumns}
          loading={auditLogs.loading}
          total={auditLogs.data?.total ?? 0}
          page={page}
          size={size}
          onPage={setPage}
          onSize={(nextSize) => {
            setSize(nextSize)
            setPage(1)
          }}
          sortable={false}
        />
      </section>

      <DataGovernanceSection
        canEdit={principal.data?.role === "ADMIN"}
        onSaved={() => auditLogs.refresh()}
      />
    </div>
  )
}
