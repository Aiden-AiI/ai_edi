import { useAction } from "@/hooks/useRemote"
import { Button } from "@workspace/ui/components/button"
import { Feedback } from "./Controls"
export function CopyText({
  value,
  label = "复制信息",
}: {
  value: string
  label?: string
}) {
  const action = useAction()
  return (
    <div className="space-y-2">
      <Button
        size="sm"
        variant="outline"
        disabled={action.busy || !value}
        onClick={() =>
          action.run(async () => {
            if (!navigator.clipboard)
              throw new Error("浏览器不支持自动复制，请选择文本复制。")
            await navigator.clipboard.writeText(value)
          }, "已复制到剪贴板")
        }
      >
        {label}
      </Button>
      <Feedback error={action.error} notice={action.notice} />
    </div>
  )
}
