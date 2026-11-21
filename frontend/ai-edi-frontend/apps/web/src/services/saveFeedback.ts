export type SaveFeedback = { title: string; message: string; failed: boolean }
let queue: SaveFeedback[] = []
const listeners = new Set<() => void>()
const emit = () => listeners.forEach((listener) => listener())
export const saveFeedback = {
  subscribe(listener: () => void) {
    listeners.add(listener)
    return () => {
      listeners.delete(listener)
    }
  },
  snapshot: () => queue[0] ?? null,
  show(
    message: string,
    failed = false,
    title = failed ? "保存失败" : "保存成功"
  ) {
    queue = [...queue, { title, message, failed }]
    emit()
  },
  dismiss() {
    queue = queue.slice(1)
    emit()
  },
}
