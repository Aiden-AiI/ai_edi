import { Choice, Feedback } from "@/components/common/Controls"
import { PageHeader } from "@/components/layout/PageHeader"
import { useRemote } from "@/hooks/useRemote"
import { partnersApi } from "@/services/edi"
import { Order856Panel } from "@/pages/Partners/Order856Panel"

export function ShipmentsPage({ partner }: { partner: string }) {
  const partners = useRemote("shipment-partners", partnersApi.list)
  return (
    <div className="space-y-4">
      <PageHeader
        eyebrow="X12 856 · ADVANCE SHIP NOTICE"
        title="发货记录"
        description="查看 856 预先发货通知（ASN）生成批次、箱唛包裹结构及伙伴 MDN / 997 签收状态。"
      />
      <section className="surface" aria-label="发货记录">
        <Feedback error={partners.error} />
      <Order856Panel
        key={partner}
        code={partner}
        mode="records"
        standalone
        filters={
          <Choice
            label="交易伙伴"
            value={partner}
            options={[
              ["", "全部交易伙伴"],
              ...(partners.data || []).map(
                (p) =>
                  [p.partnerCode, p.partnerName + " · " + p.partnerCode] as [
                    string,
                    string,
                  ]
              ),
            ]}
            onChange={(value) => {
              location.hash =
                "/shipments?" +
                new URLSearchParams({ partner: value }).toString()
            }}
          />
        }
      />
      </section>
    </div>
  )
}
