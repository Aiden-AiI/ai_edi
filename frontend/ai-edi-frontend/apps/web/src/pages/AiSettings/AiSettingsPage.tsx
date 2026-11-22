import { AgentSettingsPanel, ExternalMcpPanel } from "../AI/AgentSettingsPanel"
import { McpConnectorPanel } from "../AI/McpConnectorPanel"
import { currentTab, subNavigation } from "@/components/layout/navigation"
import { LogConnectorPanel } from "../AI/LogConnectorPanel"
import { IncidentInsights } from "../Monitoring/IncidentInsights"
import { AiGatewayPanel } from "./AiGatewayPanel"
import { ModelProvidersPanel } from "./ModelProvidersPanel"
export function AiSettingsPage({ tab = "" }: { tab?: string }) {
  const section = currentTab("ai-settings", tab)
  const label = subNavigation["ai-settings"]!.find(([id]) => id === section)![1]
  return (
    <div className="ai-settings-workspace space-y-5">
      <header
        className={section === "model" ? "model-page-heading" : undefined}
      >
        <h1 className="text-xl font-semibold">
          {section === "model" ? "模型" : "AI 配置"}
        </h1>
        <p className="mt-1 text-sm text-muted-foreground">
          {section === "model"
            ? "配置模型供应商、可用模型以及各类 AI 任务使用的模型。"
            : label}
        </p>
      </header>
      {section === "model" && (
        <div className="model-workspace space-y-5">
          <AiGatewayPanel />
          <ModelProvidersPanel />
        </div>
      )}
      {section === "agent" && <AgentSettingsPanel />}
      {section === "mcp" && (
        <>
          <ExternalMcpPanel />
          <McpConnectorPanel />
          <section className="surface ai-config-panel">
            <h2 className="mb-4 text-base font-semibold">内置 EDI 工具</h2>
            <div className="divide-y">
              {[
                [
                  "订单全链路",
                  "按订单号查询明细、855确认、856发货、MDN与997回执",
                ],
                ["订单排查", "按订单号查询推送记录、HTTP状态和OpenObserve日志"],
                ["订单列表", "按接收时间、伙伴和状态查询订单"],
                ["伙伴与本方配置", "列出伙伴，查询本方或伙伴的AS2配置"],
                ["伙伴连通测试", "检查就绪度；测试发送需在对话中确认"],
                ["伙伴与850工作流草稿", "生成草稿，核对后保存为停用配置"],
              ].map(([name, description]) => (
                <div key={name} className="py-4">
                  <h3 className="font-medium">{name}</h3>
                  <p className="mt-1 text-sm text-muted-foreground">
                    {description}
                  </p>
                </div>
              ))}
            </div>
            <a href="#/ai-chat">打开 AI 对话 →</a>
          </section>
        </>
      )}
      {section === "logs" && <LogConnectorPanel />}
      {section === "analysis" && (
        <>
          <IncidentInsights settings />
          <a className="block text-sm" href="#/ai-analysis">
            查看近期收发分析 →
          </a>
        </>
      )}
    </div>
  )
}
