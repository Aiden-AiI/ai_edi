/** Preload only page code; data requests still start when the page is opened. */
export function once<T>(load: () => Promise<T>): () => Promise<T> {
  let pending: Promise<T> | undefined
  return () => {
    if (!pending)
      pending = load().catch((error) => {
        pending = undefined
        throw error
      })
    return pending
  }
}
export const pageModules = {
  partners: once(() =>
    import("@/pages/Partners/PartnersPage").then((m) => ({
      default: m.PartnersPage,
    }))
  ),
  "order-sync": once(() =>
    import("@/pages/OrderSync/OrderSyncPage").then((m) => ({
      default: m.OrderSyncPage,
    }))
  ),
  confirmations: once(() =>
    import("@/pages/Confirmations/ConfirmationsPage").then((m) => ({
      default: m.ConfirmationsPage,
    }))
  ),
  shipments: once(() =>
    import("@/pages/Shipments/ShipmentsPage").then((m) => ({
      default: m.ShipmentsPage,
    }))
  ),
  invoices: once(() =>
    import("@/pages/Invoices/InvoicesPage").then((m) => ({
      default: m.InvoicesPage,
    }))
  ),
  inventory: once(() =>
    import("@/pages/Inventory/InventoryPage").then((m) => ({
      default: m.InventoryPage,
    }))
  ),
  flows: once(() =>
    import("@/pages/Workflow/WorkflowPage").then((m) => ({
      default: m.WorkflowPage,
    }))
  ),
  messages: once(() =>
    import("@/pages/Messages/MessagesPage").then((m) => ({
      default: m.MessagesPage,
    }))
  ),
  monitoring: once(() =>
    import("@/pages/Monitoring/MonitoringPage").then((m) => ({
      default: m.MonitoringPage,
    }))
  ),
  exceptions: once(() =>
    import("@/pages/Exceptions/ExceptionsPage").then((m) => ({
      default: m.ExceptionsPage,
    }))
  ),
  "work-items": once(() =>
    import("@/pages/WorkItems/WorkItemsPage").then((m) => ({
      default: m.WorkItemsPage,
    }))
  ),
  "custom-reconcile": once(() =>
    import("@/pages/CustomReconcile/CustomReconcilePage").then((m) => ({
      default: m.CustomReconcilePage,
    }))
  ),
  alerts: once(() =>
    import("@/pages/Alerts/AlertsPage").then((m) => ({
      default: m.AlertsPage,
    }))
  ),
  "ai-settings": once(() =>
    import("@/pages/AiSettings/AiSettingsPage").then((m) => ({
      default: m.AiSettingsPage,
    }))
  ),
  "ai-analysis": once(() =>
    import("@/pages/AI/AiAnalysisPage").then((m) => ({
      default: m.AiAnalysisPage,
    }))
  ),
  "ai-chat": once(() =>
    import("@/pages/AI/AiChatPage").then((m) => ({ default: m.AiChatPage }))
  ),
  "edi-settings": once(() =>
    import("@/pages/EdiSettings/EdiSettingsPage").then((m) => ({
      default: m.EdiSettingsPage,
    }))
  ),
  governance: once(() =>
    import("@/pages/Governance/GovernancePage").then((m) => ({
      default: m.GovernancePage,
    }))
  ),
}
export function preloadPage(route: string) {
  const name =
    route === "dashboard"
      ? "monitoring"
      : route === "orders"
        ? "order-sync"
        : route
  if (Object.hasOwn(pageModules, name))
    void pageModules[name as keyof typeof pageModules]().catch(() => {})
}
