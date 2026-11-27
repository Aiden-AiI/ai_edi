import {
  useFunctionalAcks,
  FunctionalAckLabel,
} from "@/components/edi/FunctionalAck"
import { PartnerProtocolForm } from "./PartnerProtocolForm"
import { PartnerResources } from "./PartnerResources"
import { useState } from "react"
import { Button } from "@workspace/ui/components/button"
import { Input } from "@workspace/ui/components/input"
import { Textarea } from "@workspace/ui/components/textarea"
import {
  Field,
  Feedback,
  Confirmation,
  JsonViewer,
  formData,
  formatTime,
} from "@/components/common/Controls"
import { NativeChoice } from "@/pages/OrderSync/OrderSyncPage"
import { DataTable } from "@/components/common/DataTable"
import { EdiStatusBadge } from "@/components/edi/EdiStatusBadge"
import { useRemote, useAction } from "@/hooks/useRemote"
import { hasPermission, usePrincipal } from "@/hooks/usePrincipal"
import { as2Api, partnersApi } from "@/services/edi"
import { downloadCertificate, downloadBlob } from "@/services/api"
import type { Policy, TestMessage, As2Event } from "@/types/edi"
import type { ColumnDef } from "@tanstack/react-table"
export function As2Panel({
  code,
  onSaved,
}: {
  code: string
  onSaved?: () => void
}) {
  const principal = usePrincipal()
  const canConfig = hasPermission(principal, "PARTNER_CONFIG")
  const canHandle = hasPermission(principal, "EXCEPTION_HANDLE")
  const self = useRemote("self", as2Api.self),
    policy = useRemote(code, () =>
      code ? as2Api.policy(code) : Promise.resolve(null)
    ),
    certs = useRemote(code, () =>
      code ? partnersApi.certificates(code) : Promise.resolve([])
    ),
    ready = useRemote(code, () =>
      code ? as2Api.readiness(code) : Promise.resolve(null)
    ),
    events = useRemote(code, () =>
      code ? as2Api.events(code) : Promise.resolve([])
    )
  const action = useAction(),
    [sample, setSample] = useState<TestMessage | null>(null),
    [page, setPage] = useState(1),
    [size, setSize] = useState(10)
  const refresh = () => {
    self.refresh()
    policy.refresh()
    certs.refresh()
    ready.refresh()
    events.refresh()
    acks.refresh()
  }
  const acks = useFunctionalAcks(
    (events.data || [])
      .slice((page - 1) * size, page * size)
      .filter((e) => e.direction === "OUT")
      .map((e) => e.id)
  )
  const columns: ColumnDef<As2Event>[] = [
    {
      accessorKey: "timestamp",
      header: "时间",
      cell: ({ row }) => formatTime(row.original.timestamp),
    },
    {
      accessorKey: "direction",
      header: "方向",
      cell: ({ row }) => (row.original.direction === "IN" ? "接收" : "发送"),
    },
    {
      accessorKey: "status",
      header: "传输状态",
      cell: ({ row }) => <EdiStatusBadge status={row.original.status} />,
    },
    {
      accessorKey: "messageId",
      header: "AS2 Message-ID",
      cell: ({ row }) => (
        <code className="text-xs break-all">
          {row.original.messageId || row.original.id}
        </code>
      ),
    },
    {
      id: "functionalAck",
      header: "997功能回执",
      cell: ({ row }) =>
        row.original.direction === "OUT" ? (
          <FunctionalAckLabel
            eventId={row.original.id}
            view={acks.data?.[row.original.id]}
            pending={acks.loading}
          />
        ) : (
          "—"
        ),
    },
    { accessorKey: "detail", header: "处理结果" },
    { accessorKey: "bytes", header: "字节" },
  ]
  return (
    <section className="surface space-y-4">
      {code && (
        <>
          <PartnerProtocolForm
            code={code}
            scope="as2"
            onSaved={() => {
              refresh()
              onSaved?.()
            }}
          />
          <PartnerResources
            code={code}
            kind="certs"
            onResourceChanged={refresh}
          />
        </>
      )}
      <div className="section-head">
        <div>
          <h2>AS2 通信联调</h2>
        </div>
        <Button variant="outline" onClick={refresh} disabled={action.busy}>
          刷新通信状态
        </Button>
      </div>
      <Feedback
        error={
          action.error ||
          self.error ||
          policy.error ||
          certs.error ||
          ready.error ||
          events.error
        }
        notice={action.notice}
      />
      <div className="two-cols">
        <section>
          <h3>本方 · 提供给知行之桥</h3>
          {self.data?.configured ? (
            <>
              <dl className="identity-list">
                {[
                  ["AS2 ID", self.data.as2Id],
                  ["对外访问地址", self.data.publicBaseUrl],
                  ["接收 URL", self.data.receiveUrl],
                  [
                    "异步 MDN 回调 URL",
                    self.data.publicBaseUrl
                      ? self.data.publicBaseUrl.replace(/\/$/, "") + "/api/as2/mdn"
                      : "/api/as2/mdn",
                  ],
                  ["公钥指纹", self.data.fingerprint],
                  ["到期时间", self.data.expiresAt],
                ].map(([label, v]) => (
                  <div key={label}>
                    <dt>{label}</dt>
                    <dd>{v}</dd>
                  </div>
                ))}
              </dl>
              <div className="flex flex-wrap gap-2">
                <Button
                  variant="outline"
                  onClick={() =>
                    void action.run(downloadCertificate, "本方公钥已下载")
                  }
                >
                  下载本方公钥证书
                </Button>
                <Button
                  variant="outline"
                  disabled={action.busy}
                  onClick={() =>
                    void action.run(async () => {
                      await as2Api.restartTunnel()
                      self.refresh()
                    }, "已重启 Cloudflare 并写回对外访问地址。请把下方接收 URL 更新到知行之桥，公钥不用更换。")
                  }
                >
                  重启 Cloudflare 并更新对外地址
                </Button>
                <Button
                  variant="outline"
                  disabled={!self.data.receiveUrl}
                  onClick={() =>
                    void navigator.clipboard.writeText(self.data?.receiveUrl || "")
                  }
                >
                  复制接收 URL
                </Button>
              </div>
              <p className="muted mt-3">
                会停止当前指向本机 18092 的临时隧道并重新启动。新的
                trycloudflare.com 地址会写入上面的对外访问地址；知行之桥里的接收
                URL 需要手动粘贴。
              </p>
              <details className="mt-4">
                <summary>修改对外访问地址</summary>
                <AddressForm
                  key={self.data.publicBaseUrl}
                  initial={self.data.publicBaseUrl || ""}
                  busy={action.busy}
                  submit={(d) =>
                    void action.run(
                      async () => {
                        await as2Api.address(String(d.get("publicBaseUrl")))
                        self.refresh()
                      },
                      "地址已保存，请同步更新知行之桥接收 URL，无需重新交换公钥",
                      { toast: true }
                    )
                  }
                />
              </details>
            </>
          ) : self.loading ? (
            <p>读取本方身份…</p>
          ) : (
            <>
              <p className="muted">
                {self.data?.keyStorePasswordConfigured
                  ? "生成测试证书或导入PKCS12。"
                  : "先配置至少16位 EDI_AS2_KEYSTORE_PASSWORD 并重启后端。"}
              </p>
              <AddressForm
                create
                initial=""
                busy={action.busy}
                submit={(d) =>
                  void action.run(async () => {
                    const f = d.get("file")
                    if (f instanceof File && !f.size) d.delete("file")
                    await as2Api.create(d)
                    self.refresh()
                  }, "本方身份已创建，请下载公钥并配置到知行之桥")
                }
              />
            </>
          )}
        </section>
        <section>
          <h3>伙伴 · 配置知行之桥</h3>
          <p className="mt-3">
            AS2 ID：<code>PremiumPartsYT</code>
          </p>
          <p className="break-all">
            接收 URL：<code>http://edi.cht-group.net/pub/Receive.rsb</code>
          </p>
          <p className="muted mt-3">
            公网地址仅用于双方交换，不会自动开通隧道；私钥保留在本方。
          </p>
        </section>
      </div>
      {code && (
        <>
          <h3 className="section-title">{code} · 通信策略</h3>
          <form
            key={JSON.stringify(policy.data) + JSON.stringify(certs.data)}
            onSubmit={(e) => {
              const d = formData(e),
                p = Object.fromEntries(d) as unknown as Policy
              for (const k of [
                "compressBeforeSigning",
                "sendSigned",
                "sendEncrypted",
                "requireSigned",
                "requireEncrypted",
              ] as const)
                p[k] = d.get(k) === "true"
              p.allowedCidrs = String(d.get("allowedCidrs"))
                .split(/\r?\n/)
                .map((s) => s.trim())
                .filter(Boolean)
              p.allowedAsyncMdnUrls = String(d.get("allowedAsyncMdnUrls") || "")
                .split(/\r?\n/)
                .map((s) => s.trim())
                .filter(Boolean)
              const maxMiB = Number(d.get("maxInboundMiB") || "")
              p.maxInboundBytes =
                Number.isFinite(maxMiB) && maxMiB > 0
                  ? Math.round(maxMiB * 1024 * 1024)
                  : null
              p.outboundHttpAuth = {
                type: (String(d.get("outboundAuthType") || "NONE") as "NONE" | "BASIC" | "BEARER"),
                username: String(d.get("outboundAuthUser") || "").trim(),
                secret: String(d.get("outboundAuthSecret") || ""),
              }
              p.inboundHttpAuth = {
                type: (String(d.get("inboundAuthType") || "NONE") as "NONE" | "BASIC" | "BEARER"),
                username: String(d.get("inboundAuthUser") || "").trim(),
                secret: String(d.get("inboundAuthSecret") || ""),
              }
              void action.run(
                async () => {
                  await as2Api.savePolicy(code, p)
                  refresh()
                },
                "通信策略已保存",
                { toast: true }
              )
            }}
          >
            <div className="form-grid">
              <NativeChoice
                label="伙伴公钥（ACTIVE）"
                name="certificateFingerprint"
                value={policy.data?.certificateFingerprint}
                options={[
                  ["", "请选择已上传证书"],
                  ...(certs.data || [])
                    .filter((c) => c.status === "ACTIVE")
                    .map(
                      (c) =>
                        [
                          c.fingerprintSha256,
                          c.subjectDn +
                            " · " +
                            c.fingerprintSha256.slice(0, 12),
                        ] as [string, string]
                    ),
                ]}
              />
              <NativeChoice
                label="压缩顺序"
                name="compressBeforeSigning"
                value={
                  policy.data ? String(policy.data.compressBeforeSigning) : ""
                }
                options={[
                  ["", "请选择"],
                  ["true", "先压缩，再签名加密"],
                  ["false", "先签名，再压缩加密"],
                ]}
              />
              {[
                ["sendSigned", "发送时签名"],
                ["sendEncrypted", "发送时加密"],
                ["requireSigned", "接收必须验签"],
                ["requireEncrypted", "接收必须加密"],
              ].map(([k, l]) => (
                <NativeChoice
                  key={k}
                  label={l}
                  name={k}
                  value={
                    policy.data ? String(policy.data[k as keyof Policy]) : ""
                  }
                  options={[
                    ["", "请选择"],
                    ["true", "是"],
                    ["false", "否"],
                  ]}
                />
              ))}
            </div>
            <Field
              label="接收 IP 白名单（每行一个 IP / CIDR）"
              hint="必须填写伙伴来源 IP 或 CIDR，生产默认拒绝空名单。只检查直接连接 IP；反向代理时应在代理层限制来源，此处填写代理 IP。接收必须验签和加密，保存关闭将被拒绝。"
            >
              <Textarea
                name="allowedCidrs"
                defaultValue={policy.data?.allowedCidrs.join("\n")}
              />
            </Field>
            <div className="form-grid mt-3">
              <Field
                label="异步 MDN 回调 URL 白名单（每行一个 HTTPS 前缀）"
                hint="防 SSRF 拦截：接收方请求异步 MDN 时，Receipt-Delivery-Option 必须命中此处白名单（留空默认仅允许伙伴 AS2 URL 同源）。"
              >
                <Textarea
                  name="allowedAsyncMdnUrls"
                  defaultValue={(policy.data?.allowedAsyncMdnUrls || []).join(
                    "\n"
                  )}
                />
              </Field>
              <Field
                label="单报文流式入站上限（MiB）"
                hint="留空采用全局默认（256 MiB），同时受 512 MiB ZLIB 解压炸弹上限保护。"
              >
                <Input
                  name="maxInboundMiB"
                  type="number"
                  min={1}
                  max={512}
                  defaultValue={
                    policy.data?.maxInboundBytes
                      ? String(
                          Math.round(
                            policy.data.maxInboundBytes / (1024 * 1024)
                          )
                        )
                      : ""
                  }
                  placeholder="256"
                />
              </Field>
              <NativeChoice
                label="出站 HTTP 鉴权"
                name="outboundAuthType"
                value={policy.data?.outboundHttpAuth?.type || "NONE"}
                options={[
                  ["NONE", "无"],
                  ["BASIC", "HTTP Basic"],
                  ["BEARER", "Bearer Token"],
                ]}
              />
              <Field label="出站 HTTP 用户名（Basic 可选）">
                <Input
                  name="outboundAuthUser"
                  defaultValue={policy.data?.outboundHttpAuth?.username || ""}
                />
              </Field>
              <Field label="出站 HTTP 凭据（留空或 [REDACTED] 保留原值）">
                <Input
                  name="outboundAuthSecret"
                  type="password"
                  defaultValue={policy.data?.outboundHttpAuth?.secret || ""}
                />
              </Field>
              <NativeChoice
                label="入站 HTTP 鉴权"
                name="inboundAuthType"
                value={policy.data?.inboundHttpAuth?.type || "NONE"}
                options={[
                  ["NONE", "无"],
                  ["BASIC", "HTTP Basic"],
                  ["BEARER", "Bearer Token"],
                ]}
              />
              <Field label="入站 HTTP 用户名（Basic 可选）">
                <Input
                  name="inboundAuthUser"
                  defaultValue={policy.data?.inboundHttpAuth?.username || ""}
                />
              </Field>
              <Field label="入站 HTTP 凭据（留空或 [REDACTED] 保留原值）">
                <Input
                  name="inboundAuthSecret"
                  type="password"
                  defaultValue={policy.data?.inboundHttpAuth?.secret || ""}
                />
              </Field>
            </div>
            <Button type="submit" className="mt-3" disabled={!canConfig || action.busy}>
              保存通信策略
            </Button>
          </form>
          <h3 className="section-title">生成与发送测试报文</h3>
          <form
            className="toolbar"
            onSubmit={(e) => {
              const d = formData(e)
              void action.run(
                async () =>
                  setSample(
                    await as2Api.sample(code, String(d.get("direction")))
                  ),
                "测试850已生成，尚未发送"
              )
            }}
          >
            <NativeChoice
              name="direction"
              label="850 测试方向"
              options={[
                ["OUTBOUND", "本方 → 伙伴"],
                ["INBOUND", "伙伴 → 本方（下载后由知行之桥发送）"],
              ]}
            />
            <Button type="submit" variant="outline" disabled={action.busy}>
              根据配置生成测试报文
            </Button>
          </form>
          <p className="muted">虚构测试订单，环境标识 T；不能替代伙伴实施指南。</p>
          {sample && (
            <>
              <p>
                {sample.senderId} → {sample.receiverId} · 控制号{" "}
                {sample.controlNumber}
              </p>
              <details>
                <summary>报文预览</summary>
                <JsonViewer value={sample.content} />
              </details>
              <Button
                variant="outline"
                onClick={() =>
                  downloadBlob(
                    new Blob([sample.content], { type: "application/edi-x12" }),
                    sample.filename
                  )
                }
              >
                下载测试文件
              </Button>
            </>
          )}
          <p className="muted">
            {ready.data?.message || "尚未完成本地配置检查"}
          </p>
          <form
            className="space-y-3"
            onSubmit={(e) => {
              const d = formData(e)
              d.set("confirmed", "true")
              if (sample?.direction === "OUTBOUND")
                d.set(
                  "file",
                  new File([sample.content], sample.filename, {
                    type: "application/edi-x12",
                  })
                )
              void action.run(async () => {
                const result = await as2Api.send(code, d)
                events.refresh()
                if (!["MDN_VERIFIED", "WAITING_MDN", "SENT_NO_MDN"].includes(result.status))
                  throw new Error(
                    "未取得有效成功 MDN，请核对知行之桥记录，避免重复发送"
                  )
              }, "测试报文已发送（异步 MDN 伙伴请等待对方回调确认）")
            }}
          >
            {sample?.direction === "OUTBOUND" ? (
              <p>直接发送已生成报文 {sample.filename}</p>
            ) : (
              <Field label="测试文件（最大8MiB）">
                <Input type="file" name="file" required />
              </Field>
            )}
            <Confirmation text="已在知行之桥配置本方 ID、公钥，确认向当前伙伴 URL 发送此文件" />
            <Button type="submit" disabled={!canHandle || action.busy || !ready.data?.ready}>
              {sample?.direction === "OUTBOUND"
                ? "发送生成的测试报文并验证 MDN"
                : "发送并验证同步 MDN"}
            </Button>
          </form>
          <p className="muted">MDN 仅为传输确认；997 与订单状态见对应模块。</p>
          <h3 className="section-title">最近收发记录</h3>
          <DataTable
            label="AS2收发记录"
            rows={(events.data || []).slice((page - 1) * size, page * size)}
            columns={columns}
            total={events.data?.length || 0}
            loading={events.loading}
            page={page}
            size={size}
            onPage={setPage}
            onSize={(s) => {
              setSize(s)
              setPage(1)
            }}
          />
        </>
      )}
    </section>
  )
}
function AddressForm({
  initial,
  create = false,
  busy,
  submit,
}: {
  initial: string
  create?: boolean
  busy: boolean
  submit: (d: FormData) => void
}) {
  const [base, setBase] = useState(initial)
  let receive = "",
    hint = "系统自动追加 /api/as2/receive"
  try {
    const u = new URL(base)
    if (
      !/^https?:\/\/[^/?#]+\/?$/i.test(base) ||
      u.username ||
      u.password ||
      u.port === "0"
    )
      throw new Error()
    receive = u.origin + "/api/as2/receive"
    if (["localhost", "127.0.0.1", "[::1]"].includes(u.hostname))
      hint = "此地址仅供本机访问，远端知行之桥无法连接。"
  } catch {
    if (base)
      hint = "只填写 http(s)://域名或IP及可选端口，不包含接口路径或查询参数。"
  }
  return (
    <form className="mt-3 space-y-3" onSubmit={(e) => submit(formData(e))}>
      {create && (
        <Field label="本方 AS2 ID">
          <Input
            name="as2Id"
            placeholder="AI_EDI_TEST"
            maxLength={128}
            required
          />
        </Field>
      )}
      <Field label="实际对外访问地址">
        <Input
          name="publicBaseUrl"
          type="url"
          required
          value={base}
          onChange={(e) => setBase(e.target.value)}
          placeholder="https://edi.example.com"
        />
      </Field>
      <Field label="自动生成的接收 URL" hint={hint}>
        <Input
          readOnly
          value={receive}
          placeholder="填写对外访问地址后自动生成"
        />
      </Field>
      {create && (
        <>
          <Field label="PKCS12（选填，留空生成测试证书）">
            <Input type="file" name="file" accept=".p12,.pfx" />
          </Field>
          <Field label="导入文件密码">
            <Input
              type="password"
              name="importPassword"
              autoComplete="new-password"
            />
          </Field>
        </>
      )}
      <Button type="submit" disabled={busy || !receive}>
        {create ? "创建本方身份与证书" : "保存对外访问地址"}
      </Button>
      <p className="muted">
        {create ? "身份创建后不可覆盖。" : "保存后同步更新知行之桥接收 URL。"}
      </p>
    </form>
  )
}
