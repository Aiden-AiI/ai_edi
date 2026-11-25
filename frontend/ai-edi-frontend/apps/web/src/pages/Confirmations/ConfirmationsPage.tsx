import { Choice, Feedback } from "@/components/common/Controls"
import { PageHeader } from "@/components/layout/PageHeader"
import { useRemote } from "@/hooks/useRemote"
import { partnersApi } from "@/services/edi"
import { Order855Panel } from "@/pages/Partners/Order855Panel"

export function ConfirmationsPage({ partner }: { partner: string }) {
  const partners = useRemote("confirmation-partners", partnersApi.list)
  return (
    <div className="space-y-4">
      <PageHeader
        eyebrow="X12 855 · ACKNOWLEDGEMENT"
        title="订单确认"
        description="跟踪发往交易伙伴的 855 订单确认报文、MDN 传输回执与 997 功能确认状态。"
      />
      <section className="surface" aria-label="订单确认">
        <Feedback error={partners.error} />
      <Order855Panel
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
                "/confirmations?" +
                new URLSearchParams({ partner: value }).toString()
            }}
          />
        }
      />
      </section>
    </div>
  )
}
