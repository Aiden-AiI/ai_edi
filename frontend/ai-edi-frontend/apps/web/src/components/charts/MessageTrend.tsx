import { useEffect, useRef } from "react"
import { init, use as registerCharts } from "echarts/core"
import { BarChart } from "echarts/charts"
import {
  GridComponent,
  TooltipComponent,
  LegendComponent,
} from "echarts/components"
import { CanvasRenderer } from "echarts/renderers"
import { demo } from "@/data/demo"
registerCharts([
  BarChart,
  GridComponent,
  TooltipComponent,
  LegendComponent,
  CanvasRenderer,
])
export function MessageTrend() {
  const ref = useRef<HTMLDivElement>(null)
  useEffect(() => {
    const chart = init(ref.current!)
    chart.setOption({
      animation: false,
      color: ["#254c7a", "#7da8e8"],
      tooltip: { trigger: "axis" },
      legend: { right: 0, top: 0 },
      grid: { left: 45, right: 15, top: 40, bottom: 30 },
      xAxis: {
        type: "category",
        data: demo.hourly.map((_, i) => String(i).padStart(2, "0")),
        axisTick: { show: false },
      },
      yAxis: { type: "value" },
      series: ["接收", "发送"].map((name, i) => ({
        name,
        type: "bar",
        stack: "messages",
        data: demo.hourly.map((h) => h[i]),
        barMaxWidth: 22,
      })),
    })
    let frame = 0
    const observer = new ResizeObserver(() => {
      cancelAnimationFrame(frame)
      frame = requestAnimationFrame(() => chart.resize())
    })
    observer.observe(ref.current!)
    return () => {
      cancelAnimationFrame(frame)
      observer.disconnect()
      chart.dispose()
    }
  }, [])
  return (
    <div
      ref={ref}
      className="chart"
      role="img"
      aria-label="演示日24小时接收和发送报文趋势"
    />
  )
}
