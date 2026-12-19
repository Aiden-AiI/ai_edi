import { useEffect, useSyncExternalStore } from "react"
const memoryKey = "edi.selected-partner"
const scopedPages = new Set([
  "orders",
  "order-sync",
  "messages",
  "flows",
  "ai-analysis",
  "ai-chat",
])
export function rememberedPartner() {
  try {
    return localStorage.getItem(memoryKey) || ""
  } catch {
    return ""
  }
}
export function rememberPartner(partner: string) {
  try {
    if (partner) localStorage.setItem(memoryKey, partner)
    else localStorage.removeItem(memoryKey)
  } catch {
    /* URL navigation remains available. */
  }
}
export function clearRememberedPartner() {
  try {
    localStorage.removeItem(memoryKey)
  } catch {
    /* ignore */
  }
  try {
    const [rawPath, query = ""] = location.hash.replace(/^#\//, "").split("?")
    if (query) {
      const params = new URLSearchParams(query)
      if (params.has("partner")) {
        params.delete("partner")
        const qs = params.toString()
        window.location.replace("#/" + rawPath + (qs ? "?" + qs : ""))
      }
    }
  } catch {
    /* ignore */
  }
}
const subscribe = (fn: () => void) => {
  window.addEventListener("hashchange", fn)
  return () => window.removeEventListener("hashchange", fn)
}
export function useRoute() {
  const hash = useSyncExternalStore(subscribe, () => location.hash)
  const [rawPath, query = ""] = hash.replace(/^#\//, "").split("?")
  const originalPath = rawPath || "dashboard",
    params = new URLSearchParams(query)
  const view =
    params.get("view") || (originalPath === "work-items" ? "all" : "orders")
  const legacyRecords =
    ["order-sync", "orders"].includes(originalPath) &&
    ["confirmations", "shipments"].includes(view)
  const path = legacyRecords ? view : originalPath
  const explicit = params.get("partner")
  const partner =
    explicit ?? (scopedPages.has(originalPath) ? rememberedPartner() : "")
  useEffect(() => {
    if (!legacyRecords) return
    const next = new URLSearchParams(hash.split("?")[1])
    next.delete("view")
    next.set("partner", partner)
    window.location.replace("#/" + path + "?" + next.toString())
  }, [hash, legacyRecords, partner, path])
  useEffect(() => {
    if (explicit !== null) rememberPartner(explicit)
  }, [explicit])
  const id = params.get("id") || ""
  return {
    path,
    query: params.get("query") || "",
    id,
    workItemId: id,
    attemptId: params.get("attemptId") || "",
    workflow: params.get("workflow") || "850",
    view,
    sourceType: params.get("sourceType") || "",
    status: params.get("status") || "",
    purchaseOrder: params.get("purchaseOrder") || "",
    tab: params.get("tab") || "",
    // Partner page uses its URL parameter to open a dialog, so only filters inherit memory.
    partner,
  }
}
export const goPartner = (path: string, partner: string) => {
  if (path !== "partners" || partner) rememberPartner(partner)
  location.hash =
    "#/" +
    path +
    (partner || scopedPages.has(path)
      ? "?partner=" + encodeURIComponent(partner)
      : "")
}
