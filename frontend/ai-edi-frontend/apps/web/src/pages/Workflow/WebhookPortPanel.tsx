import { useState } from "react"
import { Button } from "@workspace/ui/components/button"
import { Input } from "@workspace/ui/components/input"
import { Feedback, Loading } from "@/components/common/Controls"
import { useAction, useRemote } from "@/hooks/useRemote"
import { webhookApi } from "@/services/webhook"
import type { WebhookConfig } from "@/services/webhook"
import { order855Example } from "@/services/order855"
import { order856Example } from "@/services/order856"
const quote = (value: string) => "'" + value.replaceAll("'", "'\\''") + "'"
export function WebhookPortPanel({
  partner,
  workflow,
  node,
  onSaved,
}: {
  partner: string
  workflow: string
  node: string
  onSaved: () => void
}) {
  const remote = useRemote(`${partner}:${workflow}:${node}:webhook`, () =>
    webhookApi.get(partner, workflow, node)
  )
  const [draft, setDraft] = useState<WebhookConfig | null>(null)
  const [token, setToken] = useState("")
  const [ips, setIps] = useState<string | null>(null)
  const action = useAction()
  const value = draft || remote.data
  if (remote.loading && !value) return <Loading />
  if (!value) return <Feedback error={remote.error || "Webhook配置无法加载"} />
  const url =
    (value.publicBaseUrl.trim().replace(/\/+$/, "") || window.location.origin) +
    value.webhookPath
  const source = workflow === "855" ? order855Example : order856Example
  const curl = [
    "curl --request POST " + quote(url),
    "  --header 'Content-Type: " +
      (workflow === "846" ? "text/csv" : "application/json") +
      "'",
    ...(workflow === "846"
      ? [
          "  --header 'X-File-Name: inventory.csv'",
          "  --header 'Idempotency-Key: inventory-20261007-001'",
        ]
      : []),
    ...(value.authenticationRequired
      ? ["  --header 'Authorization: Bearer <WEBHOOK_TOKEN>'"]
      : []),
    "  --data-binary @" +
      (workflow === "846"
        ? "inventory.csv"
        : workflow === "855"
          ? "order-confirmation.json"
          : workflow === "810"
            ? "invoice-810.json"
            : "asn.json"),
  ].join(" \\\n")
  const copy = (text: string, notice: string) =>
    void action.run(() => navigator.clipboard.writeText(text), notice)
  return (
    <section className="space-y-4" aria-label="Webhook端口配置">
      <Feedback error={action.error || remote.error} notice={action.notice} />
      <div className="grid gap-4 lg:grid-cols-2">
        <div className="space-y-3 rounded border p-4">
          <h3 className="font-medium">接收与执行</h3>
          <p className="muted">
            工作流 {workflow} · 节点 {node} ·{" "}
            {value.workflowEnabled
              ? "工作流已启用"
              : "工作流已暂停，暂不接收通知"}
          </p>
          <label className="flex gap-2">
            <input
              type="checkbox"
              checked={value.enabled}
              onChange={(e) =>
                setDraft({ ...value, enabled: e.target.checked })
              }
            />
            启用此Webhook接收与发送
          </label>
          <label className="flex gap-2">
            <input
              type="checkbox"
              checked={value.autoSend}
              onChange={(e) =>
                setDraft({ ...value, autoSend: e.target.checked })
              }
            />
            收到有效报文并完成转换后自动发送EDI给伙伴
          </label>
          <p className="muted">
            自动发送关闭时仍保存通知，发送需在对应业务记录中确认。202表示已接收，846在库存同步页面查看异步转换、MDN与997结果。
          </p>
          <label className="block space-y-1">
            <span className="text-sm">内部系统可访问的EDI地址</span>
            <Input
              value={value.publicBaseUrl}
              onChange={(e) =>
                setDraft({ ...value, publicBaseUrl: e.target.value })
              }
              placeholder={window.location.origin}
            />
          </label>
          <p className="muted">
            可填写服务器IP或HTTPS域名及代理路径前缀；留空使用当前访问地址。内部系统在另一台机器时不能填写127.0.0.1。
          </p>
        </div>
        <div className="space-y-3 rounded border p-4">
          <h3 className="font-medium">鉴权与来源限制</h3>
          <label className="flex gap-2">
            <input
              type="checkbox"
              checked={value.authenticationRequired}
              onChange={(e) =>
                setDraft({ ...value, authenticationRequired: e.target.checked })
              }
            />
            请求必须携带Bearer令牌（生产不能关闭）
          </label>
          <label className="block space-y-1">
            <span className="text-sm">
              Webhook令牌{" "}
              {value.tokenConfigured ? "（已配置，留空保留）" : "（未配置）"}
            </span>
            <Input
              type="password"
              autoComplete="new-password"
              value={token}
              onChange={(e) => setToken(e.target.value)}
              placeholder="生成新令牌后复制到内部系统，并保存配置"
            />
          </label>
          <div className="flex gap-2">
            <Button
              variant="outline"
              onClick={() =>
                setToken(
                  Array.from(crypto.getRandomValues(new Uint8Array(32)), (n) =>
                    n.toString(16).padStart(2, "0")
                  ).join("")
                )
              }
            >
              生成令牌
            </Button>
            <Button
              variant="outline"
              disabled={!token}
              onClick={() =>
                copy(token, "令牌已复制，请保存配置并更新内部系统请求头")
              }
            >
              复制令牌
            </Button>
          </div>
          <p className="muted">
            令牌只保存哈希，保存后不回显。生成本身不会替换旧令牌；保存新令牌后旧令牌失效。关闭鉴权后请求不需要Authorization头。
          </p>
          <label className="flex gap-2">
            <input
              type="checkbox"
              checked={value.ipRestricted}
              onChange={(e) =>
                setDraft({ ...value, ipRestricted: e.target.checked })
              }
            />
            限制来源IP
          </label>
          {value.ipRestricted && (
            <label className="block space-y-1">
              <span className="text-sm">允许的IP或CIDR网段（每行一条）</span>
              <textarea
                className="min-h-24 w-full rounded border bg-background p-2 font-mono text-sm"
                value={ips ?? value.allowedIps.join("\n")}
                onChange={(e) => setIps(e.target.value)}
                placeholder={"192.168.1.20\n192.168.1.0/24\n2001:db8::/64"}
              />
            </label>
          )}
          <p className="muted">
            IP限制与令牌可同时启用；IP不匹配返回403，令牌缺失或错误返回401。代理部署需配置可信代理，默认不信任客户端提交的转发IP头。
          </p>
        </div>
      </div>
      <Button
        disabled={action.busy}
        onClick={() =>
          void action.run(
            async () => {
              const saved = await webhookApi.save(partner, workflow, node, {
                enabled: value.enabled,
                autoSend: value.autoSend,
                authenticationRequired: value.authenticationRequired,
                ipRestricted: value.ipRestricted,
                allowedIps:
                  ips === null
                    ? value.allowedIps
                    : ips
                        .split(/[\n,]+/)
                        .map((s) => s.trim())
                        .filter(Boolean),
                webhookToken: token,
                publicBaseUrl: value.publicBaseUrl,
              })
              setDraft(saved)
              setToken("")
              setIps(null)
              remote.refresh()
              onSaved()
            },
            "Webhook配置已保存",
            { toast: true }
          )
        }
      >
        保存Webhook配置
      </Button>
      <div className="space-y-3 rounded border p-4">
        <h3 className="font-medium">内部系统调用方式</h3>
        <p className="muted">
          以下示例随配置更新，修改后需保存才生效。
          {workflow === "846" ? "CSV文件最大" : "JSON最大"}{" "}
          {workflow === "846"
            ? value.maxBodyBytes / 1048576
            : value.maxBodyBytes / 1024}{" "}
          {workflow === "846" ? "MiB" : "KiB"}。
        </p>
        <div className="flex flex-wrap items-center gap-2">
          <code className="text-sm break-all">POST {url}</code>
          <Button
            variant="outline"
            size="sm"
            onClick={() => copy(url, "Webhook URL已复制")}
          >
            复制URL
          </Button>
        </div>
        <p className="text-sm">
          Content-Type: <code>{value.contentType}</code>
          {value.authenticationRequired && (
            <>
              {" "}
              · <code>{value.authorizationHeader}</code>
            </>
          )}
        </p>
        <pre className="overflow-auto rounded bg-muted p-3 text-xs">{curl}</pre>
        <Button
          variant="outline"
          size="sm"
          onClick={() => copy(curl, "调用示例已复制，请替换令牌并准备请求文件")}
        >
          复制调用示例
        </Button>
        {workflow !== "846" && (
          <details>
            <summary className="cursor-pointer text-sm">
              {workflow === "855"
                ? "订单确认"
                : workflow === "810"
                  ? "810发票"
                  : "ASN发货"}{" "}
              JSON 请求体示例
            </summary>
            <pre className="mt-2 max-h-80 overflow-auto rounded bg-muted p-3 text-xs">
              {source}
            </pre>
            <Button
              variant="outline"
              size="sm"
              onClick={() => copy(source, "JSON示例已复制")}
            >
              复制JSON示例
            </Button>
          </details>
        )}
        <p className="muted">
          原兼容路径：{value.legacyPath}，同样执行此节点的鉴权和IP限制。
        </p>
      </div>
    </section>
  )
}
