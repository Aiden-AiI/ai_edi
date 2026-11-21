import { useEffect, useState, useSyncExternalStore } from "react"
import { createPortal } from "react-dom"
import { saveFeedback } from "@/services/saveFeedback"
export function SaveFeedbackToast() {
  const feedback = useSyncExternalStore(
    saveFeedback.subscribe,
    saveFeedback.snapshot
  )
  const [paused, setPaused] = useState(false)
  useEffect(() => {
    if (!feedback || paused) return
    const timer = setTimeout(
      () => saveFeedback.dismiss(),
      feedback.failed ? 8000 : 4000
    )
    return () => clearTimeout(timer)
  }, [feedback, paused])
  if (!feedback) return null
  return createPortal(
    <div
      className="save-feedback-toast"
      onMouseEnter={() => setPaused(true)}
      onMouseLeave={() => setPaused(false)}
      onFocus={() => setPaused(true)}
      onBlur={() => setPaused(false)}
    >
      <div
        role={feedback.failed ? "alert" : "status"}
        aria-atomic="true"
        className="min-w-0 flex-1"
      >
        <p
          className={
            feedback.failed
              ? "font-semibold text-destructive"
              : "font-semibold text-emerald-700"
          }
        >
          {feedback.title}
        </p>
        <p className="mt-1 max-h-48 overflow-auto text-sm break-words whitespace-pre-wrap text-muted-foreground">
          {feedback.message}
        </p>
      </div>
      <button
        type="button"
        aria-label="关闭保存提示"
        className="shrink-0 rounded px-2 py-1 text-lg text-muted-foreground hover:bg-muted"
        onClick={() => {
          setPaused(false)
          saveFeedback.dismiss()
        }}
      >
        ×
      </button>
    </div>,
    document.body
  )
}
