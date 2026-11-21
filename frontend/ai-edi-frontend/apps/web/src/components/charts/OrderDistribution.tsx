import { memo, useEffect, useRef } from "react"
import { init, use as register } from "echarts/core"
import { BarChart } from "echarts/charts"
import { GridComponent, TooltipComponent } from "echarts/components"
import { CanvasRenderer } from "echarts/renderers"
register([BarChart, GridComponent, TooltipComponent, CanvasRenderer])

const statusColors: Record<string, string> = {
  待推送: "#3b82f6",
  暂停: "#8b5cf6",
  推送中: "#06b6d4",
  已同步: "#10b981",
  失败: "#f43f5e",
  待核对: "#f59e0b",
}

export const OrderDistribution = memo(function OrderDistribution({
  entries,
}: {
  entries: { label: string; count: number }[]
}) {
  const containerRef = useRef<HTMLDivElement>(null)
  const chartRef = useRef<ReturnType<typeof init> | undefined>(undefined)
  const entriesRef = useRef(entries)
  entriesRef.current = entries

  useEffect(() => {
    const chart = init(containerRef.current!)
    chartRef.current = chart
    chart.setOption({
      animation: false,
      tooltip: {
        trigger: "axis",
        axisPointer: { type: "shadow" },
        valueFormatter: (value: unknown) => `${Number(value).toLocaleString("zh-CN")} 笔`,
      },
      grid: { left: 64, right: 20, top: 12, bottom: 28, containLabel: false },
      xAxis: {
        type: "value",
        minInterval: 1,
        axisLabel: { color: "#69788d" },
        splitLine: { lineStyle: { color: "#edf1f6" } },
      },
      yAxis: {
        type: "category",
        data: entriesRef.current.map((entry) => entry.label),
        axisTick: { show: false },
        axisLine: { show: false },
        axisLabel: { color: "#43536a", fontSize: 12 },
      },
      series: [{ type: "bar", barMaxWidth: 14 }],
    })
    let frame = 0
    const observer = new ResizeObserver(() => {
      // 合并一次布局周期内的连续 resize，避免拖拽窗口时反复重绘 Canvas。
      cancelAnimationFrame(frame)
      frame = requestAnimationFrame(() => chart.resize())
    })
    observer.observe(containerRef.current!)
    return () => {
      cancelAnimationFrame(frame)
      observer.disconnect()
      chart.dispose()
      chartRef.current = undefined
    }
  }, [])

  useEffect(() => {
    chartRef.current?.setOption({
      yAxis: { data: entries.map((entry) => entry.label) },
      series: [
        {
          data: entries.map((entry) => ({
            value: entry.count,
            itemStyle: {
              color: statusColors[entry.label] ?? "#7395c9",
              borderRadius: [0, 2, 2, 0],
            },
          })),
        },
      ],
    })
  }, [entries])

  return (
    <div className="distribution-chart">
      <div
        className="chart"
        ref={containerRef}
        role="img"
        aria-label={
          "当前订单状态分布：" +
          entries.map((entry) => `${entry.label} ${entry.count}`).join("，")
        }
      />
      <ul className="chart-data-summary" aria-label="订单状态数据">
        {entries.map((entry) => (
          <li key={entry.label}>
            <span>{entry.label}</span>
            <strong>{entry.count.toLocaleString("zh-CN")}</strong>
          </li>
        ))}
      </ul>
    </div>
  )
}, (previous, next) =>
  previous.entries.length === next.entries.length &&
  previous.entries.every((entry, index) =>
    entry.label === next.entries[index].label && entry.count === next.entries[index].count
  )
)
