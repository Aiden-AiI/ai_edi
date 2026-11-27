import { SaveFeedbackToast } from "@/components/common/SaveFeedbackToast"
import { ThemeProvider } from "@/components/theme-provider"
import { Suspense, lazy } from "react"
import { useRoute } from "@/hooks/useRoute"
import { useAdminGate } from "@/hooks/useAdminGate"
import { Loading } from "@/components/common/Controls"
import { LoginPage } from "@/pages/Login/LoginPage"
import { logout } from "@/services/adminAuth"
import { pageModules } from "@/services/pageModules"
import { AppShell } from "@/components/layout/AppShell"
const PartnersPage = lazy(pageModules["partners"])
const OrderSyncPage = lazy(pageModules["order-sync"])
const ConfirmationsPage = lazy(pageModules["confirmations"])
const ShipmentsPage = lazy(pageModules["shipments"])
const InvoicesPage = lazy(pageModules["invoices"])
const InventoryPage = lazy(pageModules["inventory"])
const WorkflowPage = lazy(pageModules["flows"])
const MessagesPage = lazy(pageModules["messages"])
const MonitoringPage = lazy(pageModules["monitoring"])
const ExceptionsPage = lazy(pageModules["exceptions"])
const AlertsPage = lazy(pageModules["alerts"])
const AiSettingsPage = lazy(pageModules["ai-settings"])
const AiAnalysisPage = lazy(pageModules["ai-analysis"])
const AiChatPage = lazy(pageModules["ai-chat"])
const EdiSettingsPage = lazy(pageModules["edi-settings"])
const GovernancePage = lazy(pageModules["governance"])
export function App() {
  const route = useRoute()
  const gate = useAdminGate()
  const path = route.path === "orders" ? "order-sync" : route.path
  if (gate.state.status === "checking")
    return (
      <ThemeProvider defaultTheme="light" storageKey="edi-ui-theme">
        <div className="route-loading">
          <Loading />
        </div>
      </ThemeProvider>
    )
  if (gate.state.status === "login")
    return (
      <ThemeProvider defaultTheme="light" storageKey="edi-ui-theme">
        <LoginPage onSuccess={gate.signedIn} />
      </ThemeProvider>
    )
  const session = gate.state.session
  const handleLogout = async () => {
    await logout()
    gate.requireLogin()
  }
  return (
    <ThemeProvider defaultTheme="light" storageKey="edi-ui-theme">
      <AppShell
        path={path}
        tab={route.tab}
        session={session}
        onLogout={session ? handleLogout : undefined}
      >
      <SaveFeedbackToast />
      <Suspense fallback={<div className="route-loading"><Loading /></div>}>
        {path === "ai-analysis" ? (
          <AiAnalysisPage key={route.partner} partner={route.partner} />
        ) : path === "ai-chat" ? (
          <AiChatPage key={route.partner} partner={route.partner} />
        ) : path === "edi-settings" ? (
          <EdiSettingsPage tab={route.tab} />
        ) : path === "governance" ? (
          <GovernancePage />
        ) : path === "exceptions" ? (
          <ExceptionsPage
            key={route.id + ":" + route.partner}
            initialId={route.id}
            initialPartner={route.partner}
            tab={route.tab}
          />
        ) : path === "alerts" ? (
          <AlertsPage />
        ) : path === "ai-settings" ? (
          <AiSettingsPage tab={route.tab} />
        ) : path === "dashboard" ? (
          <MonitoringPage dashboard />
        ) : path === "monitoring" ? (
          <MonitoringPage />
        ) : path === "messages" ? (
          <MessagesPage key={route.partner} partner={route.partner} />
        ) : path === "partners" ? (
          <PartnersPage key={route.partner} partner={route.partner} />
        ) : path === "confirmations" ? (
          <ConfirmationsPage
            key={route.partner + ":" + route.purchaseOrder}
            partner={route.partner}
          />
        ) : path === "inventory" ? (
          <InventoryPage key={route.partner} partner={route.partner} tab={route.tab} />
        ) : path === "shipments" ? (
          <ShipmentsPage
            key={route.partner + ":" + route.purchaseOrder}
            partner={route.partner}
          />
        ) : path === "invoices" ? (
          <InvoicesPage
            key={route.partner + ":" + route.purchaseOrder}
            partner={route.partner}
            initialPoNumber={route.purchaseOrder}
          />
        ) : path === "order-sync" ? (
          <OrderSyncPage
            key={route.partner + ":" + route.query}
            partner={route.partner}
            initialQuery={route.query}
            view={route.view}
            onView={(view) => {
              const params = new URLSearchParams({ view })
              if (route.partner) params.set("partner", route.partner)
              if (route.query) params.set("query", route.query)
              location.hash = "/order-sync?" + params.toString()
            }}
          />
        ) : path === "flows" ? (
          <WorkflowPage
            key={route.partner + route.workflow}
            partner={route.partner}
            initialWorkflow={route.workflow}
          />
        ) : (
          <section className="surface">
            <h2>此模块尚未开放</h2>
            <p className="muted">
              当前后端尚未提供对应的库存、发货、AI分析、权限或对话接入接口。正式管理台仅展示可用业务能力。
            </p>
            <a href="#/dashboard">返回运行概览 →</a>
          </section>
        )}
      </Suspense>
    </AppShell>
    </ThemeProvider>
  )
}
