import { Button } from "@workspace/ui/components/button"
import { useRemote, useAction } from "@/hooks/useRemote"
import { incidentAiApi } from "@/services/ai"
import { Feedback, formatTime } from "@/components/common/Controls"
const categories:Record<string,string> = {UNCERTAIN_RESULT:"结果待核对", NETWORK:"网络连接", CERTIFICATE:"签名与证书", X12_VALIDATION:"X12 校验", MAPPING:"字段映射", BUSINESS_REJECTION:"业务接口", UNKNOWN:"未分类异常"}
export function IncidentInsights({settings=false}:{settings?:boolean}) {
 // 复用统一轮询：页面隐藏时停止请求，恢复可见后再取最新结果，避免后台无效刷新。
 const remote=useRemote("ai-incidents",incidentAiApi.get,{pollIntervalMs:15000}), action=useAction()
 const data=remote.data
 return <aside className={settings?"surface incident-settings":"surface insight-panel"}>
  <div className="panel-heading"><h2>AI 异常分析</h2><span className="rule-label">{data?.running?"分析中":"脱敏摘要分析"}</span></div>
  <Feedback error={remote.error||action.error||data?.error} notice={action.notice}/>
  <div className="incident-controls"><label><input type="checkbox" checked={data?.automatic??false} disabled={!data||action.busy} onChange={e=>void action.run(async()=>{await incidentAiApi.configure(e.target.checked);remote.refresh()},"自动分析设置已保存", { toast: true })}/>自动分析</label><Button variant="outline" disabled={action.busy||remote.loading||data?.running} onClick={()=>void action.run(async()=>{await incidentAiApi.scan();remote.refresh()},"已触发扫描")}>立即扫描</Button></div>
  <p className="incident-scope">每分钟扫描，向当前配置的模型发送脱敏错误摘要，相同异常复用结果。</p>
  {data?.lastScan&&<div className="panel-footnote">最近扫描 {formatTime(data.lastScan)}</div>}
  {!settings&&<div className="incident-findings">{remote.loading&&!data?<p>加载中…</p>:!data?.findings.length?<div className="insight-summary"><span className="insight-dot"/>{data?.lastScan?"本次扫描未发现异常":"等待首次扫描"}</div>:data.findings.map(f=><article key={f.incident.key}>
   <div className="panel-heading"><h3>{categories[f.incident.category]||f.incident.category}</h3><span className="panel-meta">{f.incident.status}</span></div>
   <a href={(f.incident.stage==="AS2 通信"?"#/messages":"#/order-sync")+"?partner="+encodeURIComponent(f.incident.partner)}>{f.incident.reference}</a>
   <p className="panel-meta">{f.incident.partner} · {f.incident.stage}</p>
   {f.playbook?<><details className="incident-summary"><summary>查看脱敏摘要</summary><p>{f.incident.summary}</p></details><AnalysisText text={f.playbook.analysis}/><div className="panel-footnote">{f.playbook.model} · {formatTime(f.playbook.analyzedAt)} · AI 建议，需核对</div></>:<p>等待模型生成建议；可先查看本地链路日志。</p>}
  </article>)}</div>}
  {!settings&&<section className="ai-workbench"><a href="#/ai-analysis">查看完整收发分析 →</a></section>}
 </aside>
}

function AnalysisText({text}:{text:string}) {
 return <div className="incident-analysis">{text.split(/\n+/).map((line,index)=>{
  const clean=line.replace(/^#{1,6}\s*/, "").replace(/\*\*/g, "").trim()
  if(!clean)return null
  return /^#{1,6}\s|^\*\*[^*]+\*\*$/.test(line.trim()) ? <h4 key={index}>{clean}</h4> : <p key={index}>{clean}</p>
 })}</div>
}
