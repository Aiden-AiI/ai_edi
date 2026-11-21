import { saveFeedback } from "@/services/saveFeedback"
import {
  useEffect,
  useEffectEvent,
  useState,
  useSyncExternalStore,
} from "react"
import { authStore, errorMessage } from "@/services/api"
export function useRemote<T>(key: string, load: () => Promise<T>, options: { pollIntervalMs?: number; shouldPoll?: (value: T) => boolean } = {}) {
  const interval = options.pollIntervalMs ?? 0
  const auth = useSyncExternalStore(authStore.subscribe, authStore.snapshot)
  const [data, setData] = useState<T>()
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState("")
  const [revision, reload] = useState(0)
  const latest = useEffectEvent(load)
  const shouldPoll = useEffectEvent((value: T) => options.shouldPoll?.(value) ?? true)
  useEffect(() => {
    let active = true
    let pending = false
    let lastValue: T | undefined
    let timer: ReturnType<typeof setTimeout> | undefined
    const clearTimer = () => { if (timer !== undefined) clearTimeout(timer); timer = undefined }
    const schedule = () => {
      clearTimer()
      if (active && interval > 0 && document.visibilityState !== "hidden" && (lastValue === undefined || shouldPoll(lastValue)))
        timer = setTimeout(() => { void fetchData(false) }, interval)
    }
    async function fetchData(foreground: boolean) {
      if (!active || pending) return
      pending = true
      clearTimer()
      if (foreground) { setLoading(true); setError("") }
      try {
        const value = await latest()
        lastValue = value
        if (active) { setData(value); setError("") }
      } catch (e) {
        if (active) setError(errorMessage(e))
      } finally {
        pending = false
        if (active) { setLoading(false); schedule() }
      }
    }
    const visibilityChanged = () => {
      if (document.visibilityState === "hidden") clearTimer()
      else void fetchData(false)
    }
    void Promise.resolve().then(() => fetchData(true))
    if (interval > 0) document.addEventListener("visibilitychange", visibilityChanged)
    return () => {
      active = false
      clearTimer()
      document.removeEventListener("visibilitychange", visibilityChanged)
    }
  }, [key, revision, auth, interval])
  return { data, loading, error, refresh: () => reload((n) => n + 1) }
}
export function useAction() {
  const [busy, setBusy] = useState(false),
    [error, setError] = useState(""),
    [notice, setNotice] = useState("")
  async function run(action: () => Promise<unknown>, message: string, options: { toast?: boolean } = {}) {
    setBusy(true)
    setError("")
    setNotice("")
    try {
      await action()
      setNotice(options.toast ? "" : message)
      if (options.toast) saveFeedback.show(message)
    } catch (e) {
      setError(errorMessage(e))
      if (options.toast) saveFeedback.show(errorMessage(e), true)
    } finally {
      setBusy(false)
    }
  }
  return { busy, error, notice, run }
}
