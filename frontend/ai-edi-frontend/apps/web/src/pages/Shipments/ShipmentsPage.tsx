import { Choice, Feedback } from "@/components/common/Controls"
import { useRemote } from "@/hooks/useRemote"
import { partnersApi } from "@/services/edi"
import { Order856Panel } from "@/pages/Partners/Order856Panel"

export function ShipmentsPage({ partner }: { partner: string }) {
  const partners = useRemote("shipment-partners", partnersApi.list)
  return (
    <section className="surface" aria-label="发货记录">
      <div className="section-head">
        <div>
          <h2>发货记录</h2>
        </div>
      </div>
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
  )
}
