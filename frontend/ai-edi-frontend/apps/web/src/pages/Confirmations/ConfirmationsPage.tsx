import { Choice, Feedback } from "@/components/common/Controls"
import { useRemote } from "@/hooks/useRemote"
import { partnersApi } from "@/services/edi"
import { Order855Panel } from "@/pages/Partners/Order855Panel"

export function ConfirmationsPage({ partner }: { partner: string }) {
  const partners = useRemote("confirmation-partners", partnersApi.list)
  return (
    <section className="surface" aria-label="订单确认">
      <div className="section-head">
        <div>
          <h2>订单确认</h2>
        </div>
      </div>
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
  )
}
