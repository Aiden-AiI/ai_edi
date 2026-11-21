import { StrictMode } from "react"
import { createRoot } from "react-dom/client"

import "@workspace/ui/globals.css"
import { App } from "./App.tsx"
import { bootstrapAdminToken } from "./services/api.ts"
import "./styles.css"
import "./enterprise.css"
import "./workspace-refinements.css"

// 必须在首个请求发出前完成，否则首屏会先吃一次 403。
bootstrapAdminToken()

createRoot(document.getElementById("root")!).render(
  <StrictMode>
    <App />
  </StrictMode>
)
