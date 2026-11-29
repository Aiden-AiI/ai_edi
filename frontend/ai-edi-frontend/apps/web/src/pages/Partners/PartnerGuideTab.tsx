import { useState } from "react"
import { useAction, useRemote } from "@/hooks/useRemote"
import {
  partnerGuidesApi,
  type PartnerGuideDiffView,
  type PartnerGuideElementRule,
  type PartnerGuideSpec,
  type X12ReadableDocument,
} from "@/services/edi"
import { Choice, Feedback, Loading } from "@/components/common/Controls"
import { ReadableX12View } from "@/pages/Messages/ReadableX12View"
import { Badge } from "@workspace/ui/components/badge"
import { Button } from "@workspace/ui/components/button"
import { Input } from "@workspace/ui/components/input"
import { Textarea } from "@workspace/ui/components/textarea"

const SAMPLE_X12_BY_DOC: Record<string, string> = {
  "850": `ISA*00*          *00*          *ZZ*PARTNER        *ZZ*SELF           *261122*0900*U*00401*000000001*0*T*>~
GS*PO*PARTNER*SELF*20261122*0900*1*X*004010~
ST*850*0001~
BEG*00*SA*PO-2026-001**20261122~
N1*ST*Northwind DC*92*0007~
PO1*1*24*EA*19.50**VP*SKU-100~
CTT*1~
SE*6*0001~
GE*1*1~
IEA*1*000000001~`,
  "855": `ISA*00*          *00*          *ZZ*SELF           *ZZ*PARTNER        *261122*0900*U*00401*000000002*0*T*>~
GS*PR*SELF*PARTNER*20261122*0900*2*X*004010~
ST*855*0001~
BAK*00*AD*PO-2026-001*20261122~
PO1*1*24*EA*19.50**VP*SKU-100~
SE*4*0001~
GE*1*2~
IEA*1*000000002~`,
  "856": `ISA*00*          *00*          *ZZ*SELF           *ZZ*PARTNER        *261122*0900*U*00401*000000003*0*T*>~
GS*SH*SELF*PARTNER*20261122*0900*3*X*004010~
ST*856*0001~
BSN*00*ASN-2026-001*20261122*0900~
HL*1**S~
SE*4*0001~
GE*1*3~
IEA*1*000000003~`,
  "846": `ISA*00*          *00*          *ZZ*SELF           *ZZ*PARTNER        *261122*0900*U*00401*000000004*0*T*>~
GS*IB*SELF*PARTNER*20261122*0900*4*X*004010~
ST*846*0001~
BIA*00*MB*INV-001*20261122~
LIN*1*VP*SKU-100~
QTY*33*120*EA~
SE*5*0001~
GE*1*4~
IEA*1*000000004~`,
}

export function PartnerGuideTab({ code }: { code: string }) {
  const [docType, setDocType] = useState("850")
  const [direction, setDirection] = useState("INBOUND")
  const remote = useRemote(
    `partner-guide:${code}:${docType}:${direction}`,
    () => partnerGuidesApi.get(code, docType, direction)
  )
  const saveAction = useAction()
  const dryRunAction = useAction()
  const diffAction = useAction()

  const [draftKey, setDraftKey] = useState("")
  const [draft, setDraft] = useState<PartnerGuideSpec | null>(null)
  const [newReqSeg, setNewReqSeg] = useState("")
  const [sampleX12, setSampleX12] = useState(SAMPLE_X12_BY_DOC["850"] || "")
  const [dryRunResult, setDryRunResult] = useState<X12ReadableDocument | null>(null)
  const [diffResult, setDiffResult] = useState<PartnerGuideDiffView | null>(null)

  const currentKey = `${code}:${docType}:${direction}`
  const effective =
    draft && draftKey === currentKey ? draft : remote.data ?? null

  const updateDraft = (patch: Partial<PartnerGuideSpec>) => {
    if (!effective) return
    setDraftKey(currentKey)
    setDraft({ ...effective, ...patch })
  }

  const switchScope = (nextDoc: string, nextDir: string) => {
    setDocType(nextDoc)
    setDirection(nextDir)
    setDraft(null)
    setDryRunResult(null)
    setDiffResult(null)
    if (SAMPLE_X12_BY_DOC[nextDoc]) {
      setSampleX12(SAMPLE_X12_BY_DOC[nextDoc])
    }
  }

  const addRequiredSegment = () => {
    if (!effective) return
    const tag = newReqSeg.trim().toUpperCase()
    if (!tag || effective.requiredSegments.includes(tag)) return
    updateDraft({ requiredSegments: [...effective.requiredSegments, tag] })
    setNewReqSeg("")
  }

  const removeRequiredSegment = (tag: string) => {
    if (!effective) return
    updateDraft({
      requiredSegments: effective.requiredSegments.filter((t) => t !== tag),
    })
  }

  const addRule = () => {
    if (!effective) return
    const nextRule: PartnerGuideElementRule = {
      segmentTag: "BEG",
      position: 1,
      required: true,
      allowedValues: [],
      minLength: null,
      maxLength: null,
      description: "",
    }
    updateDraft({ elementRules: [...effective.elementRules, nextRule] })
  }

  const updateRule = (idx: number, patch: Partial<PartnerGuideElementRule>) => {
    if (!effective) return
    updateDraft({
      elementRules: effective.elementRules.map((rule, i) =>
        i === idx ? { ...rule, ...patch } : rule
      ),
    })
  }

  const removeRule = (idx: number) => {
    if (!effective) return
    updateDraft({
      elementRules: effective.elementRules.filter((_, i) => i !== idx),
    })
  }

  const saveGuide = async () => {
    if (!effective) return
    await saveAction.run(async () => {
      const saved = await partnerGuidesApi.save(code, docType, {
        version: effective.version,
        locked: effective.locked,
        onViolation: effective.onViolation,
        requiredSegments: effective.requiredSegments,
        elementRules: effective.elementRules,
        direction,
      })
      setDraftKey(currentKey)
      setDraft(saved)
      remote.refresh()
    }, "伙伴实施指南已保存")
  }

  const runDryRun = async () => {
    if (!effective) return
    await dryRunAction.run(async () => {
      const res = await partnerGuidesApi.dryRun(code, docType, {
        x12Text: sampleX12,
        direction,
        guide: {
          version: effective.version,
          locked: effective.locked,
          onViolation: effective.onViolation,
          requiredSegments: effective.requiredSegments,
          elementRules: effective.elementRules,
          direction,
        },
        maxSegments: 500,
      })
      setDryRunResult(res)
    }, "干跑校验已完成")
  }

  const runDiff = () => {
    if (!effective) return
    void diffAction.run(async () => {
      const res = await partnerGuidesApi.diff(code, docType, {
        direction,
        candidateGuide: {
          version: effective.version,
          locked: effective.locked,
          onViolation: effective.onViolation,
          requiredSegments: effective.requiredSegments,
          elementRules: effective.elementRules,
          direction,
        },
        sampleX12,
      })
      setDiffResult(res)
    }, "实施指南差异比对已完成")
  }

  if (remote.loading && !effective) return <Loading />

  return (
    <section className="space-y-5">
      <div className="flex flex-wrap items-end justify-between gap-3 rounded border p-4">
        <div className="flex flex-wrap gap-3">
          <Choice
            label="单据类型"
            value={docType}
            options={[
              ["850", "850 采购订单"],
              ["855", "855 订单确认"],
              ["856", "856 发货通知"],
              ["846", "846 库存报告"],
              ["810", "810 商业发票"],
              ["997", "997 功能回执"],
            ]}
            onChange={(val) => switchScope(val, direction)}
          />
          <Choice
            label="方向"
            value={direction}
            options={[
              ["INBOUND", "入站 (INBOUND)"],
              ["OUTBOUND", "出站 (OUTBOUND)"],
            ]}
            onChange={(val) => switchScope(docType, val)}
          />
          {effective && (
            <Choice
              label="违规策略"
              value={effective.onViolation}
              options={[
                ["REJECT", "拒收并回传 AK5=R 997 (REJECT)"],
                ["WARN", "放行但记录异常告警 (WARN)"],
              ]}
              onChange={(val) =>
                updateDraft({ onViolation: val as "REJECT" | "WARN" })
              }
            />
          )}
        </div>

        {effective && (
          <div className="flex flex-wrap items-center gap-2">
            <Badge variant={effective.persisted ? "secondary" : "outline"}>
              {effective.persisted ? `已保存 v${effective.version}` : "未保存默认草案"}
            </Badge>
            {effective.locked && <Badge variant="destructive">已锁定</Badge>}
            <label className="flex cursor-pointer items-center gap-1.5 text-sm">
              <input
                type="checkbox"
                checked={effective.locked}
                onChange={(e) => updateDraft({ locked: e.target.checked })}
              />
              锁定指南（防误修改）
            </label>
          </div>
        )}
      </div>

      <Feedback
        error={remote.error || saveAction.error || dryRunAction.error}
        notice={saveAction.notice}
      />

      {effective && (
        <>
          <div className="space-y-3 rounded border p-4">
            <h4 className="font-medium">必填段列表（ST..SE 内必须出现）</h4>
            <div className="flex flex-wrap items-center gap-2">
              {effective.requiredSegments.length === 0 ? (
                <span className="text-xs text-muted-foreground">未限定必填段</span>
              ) : (
                effective.requiredSegments.map((tag) => (
                  <Badge key={tag} variant="outline" className="gap-1.5 px-2.5 py-1">
                    <span className="font-mono">{tag}</span>
                    <button
                      type="button"
                      aria-label={`移除必填段 ${tag}`}
                      className="text-muted-foreground hover:text-destructive"
                      onClick={() => removeRequiredSegment(tag)}
                    >
                      ×
                    </button>
                  </Badge>
                ))
              )}
            </div>
            <div className="flex max-w-xs gap-2">
              <Input
                placeholder="新增段标识（如 BEG / N1）"
                value={newReqSeg}
                onChange={(e) => setNewReqSeg(e.target.value)}
              />
              <Button type="button" variant="outline" onClick={addRequiredSegment}>
                添加段
              </Button>
            </div>
          </div>

          <div className="space-y-3 rounded border p-4">
            <div className="flex items-center justify-between gap-2">
              <h4 className="font-medium">
                段元素码表与长度规则（{effective.elementRules.length}）
              </h4>
              <Button type="button" variant="outline" size="sm" onClick={addRule}>
                新增元素规则
              </Button>
            </div>
            <div className="overflow-x-auto">
              <table className="w-full text-left text-xs">
                <thead>
                  <tr className="border-b text-muted-foreground">
                    <th className="py-1.5 pr-2">段</th>
                    <th className="py-1.5 pr-2">元素序号</th>
                    <th className="py-1.5 pr-2">必填</th>
                    <th className="py-1.5 pr-2">允许码表（逗号分隔）</th>
                    <th className="py-1.5 pr-2">最小长度</th>
                    <th className="py-1.5 pr-2">最大长度</th>
                    <th className="py-1.5 pr-2">说明</th>
                    <th className="py-1.5">操作</th>
                  </tr>
                </thead>
                <tbody>
                  {effective.elementRules.map((rule, idx) => (
                    <tr key={idx} className="border-b last:border-b-0">
                      <td className="py-1.5 pr-2">
                        <Input
                          className="h-8 w-20 font-mono"
                          aria-label={`规则 ${idx + 1} 段标识`}
                          value={rule.segmentTag}
                          onChange={(e) =>
                            updateRule(idx, { segmentTag: e.target.value.toUpperCase() })
                          }
                        />
                      </td>
                      <td className="py-1.5 pr-2">
                        <Input
                          className="h-8 w-16"
                          type="number"
                          min={1}
                          max={99}
                          aria-label={`规则 ${idx + 1} 元素序号`}
                          value={rule.position}
                          onChange={(e) =>
                            updateRule(idx, { position: Number(e.target.value) || 1 })
                          }
                        />
                      </td>
                      <td className="py-1.5 pr-2">
                        <input
                          type="checkbox"
                          aria-label={`规则 ${idx + 1} 必填`}
                          checked={rule.required}
                          onChange={(e) => updateRule(idx, { required: e.target.checked })}
                        />
                      </td>
                      <td className="py-1.5 pr-2">
                        <Input
                          className="h-8 min-w-[160px] font-mono"
                          aria-label={`规则 ${idx + 1} 允许码表`}
                          placeholder="留空不限枚举"
                          value={rule.allowedValues.join(",")}
                          onChange={(e) =>
                            updateRule(idx, {
                              allowedValues: e.target.value
                                .split(",")
                                .map((s) => s.trim())
                                .filter(Boolean),
                            })
                          }
                        />
                      </td>
                      <td className="py-1.5 pr-2">
                        <Input
                          className="h-8 w-16"
                          type="number"
                          min={0}
                          aria-label={`规则 ${idx + 1} 最小长度`}
                          value={rule.minLength ?? ""}
                          onChange={(e) =>
                            updateRule(idx, {
                              minLength: e.target.value === "" ? null : Number(e.target.value),
                            })
                          }
                        />
                      </td>
                      <td className="py-1.5 pr-2">
                        <Input
                          className="h-8 w-16"
                          type="number"
                          min={1}
                          aria-label={`规则 ${idx + 1} 最大长度`}
                          value={rule.maxLength ?? ""}
                          onChange={(e) =>
                            updateRule(idx, {
                              maxLength: e.target.value === "" ? null : Number(e.target.value),
                            })
                          }
                        />
                      </td>
                      <td className="py-1.5 pr-2">
                        <Input
                          className="h-8 min-w-[140px]"
                          aria-label={`规则 ${idx + 1} 说明`}
                          value={rule.description || ""}
                          onChange={(e) =>
                            updateRule(idx, { description: e.target.value })
                          }
                        />
                      </td>
                      <td className="py-1.5">
                        <Button
                          type="button"
                          variant="ghost"
                          size="sm"
                          onClick={() => removeRule(idx)}
                        >
                          删除
                        </Button>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
            <div className="flex justify-end">
              <Button
                type="button"
                disabled={saveAction.busy}
                onClick={saveGuide}
              >
                {saveAction.busy ? "保存中..." : "保存实施指南"}
              </Button>
            </div>
          </div>

          <div className="space-y-3 rounded border p-4">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div>
                <h4 className="font-medium">X12 实施指南干跑校验与字典预览 (Dry-run)</h4>
                <p className="text-xs text-muted-foreground">
                  使用上方当前草稿规则即时验证样例 X12（无任何落库或发送副作用）
                </p>
              </div>
              <div className="flex gap-2">
                <Button
                  type="button"
                  variant="outline"
                  disabled={dryRunAction.busy}
                  onClick={runDryRun}
                >
                  {dryRunAction.busy ? "校验中..." : "执行干跑校验"}
                </Button>
                <Button
                  type="button"
                  variant="outline"
                  disabled={diffAction.busy}
                  onClick={runDiff}
                >
                  {diffAction.busy ? "比对中..." : "版本/样本差异分析 & MAP 辅助"}
                </Button>
              </div>
            </div>
            <Feedback error={diffAction.error || dryRunAction.error} notice={diffAction.notice} />
            <Textarea
              rows={7}
              className="font-mono text-xs"
              aria-label="干跑测试 X12 报文"
              value={sampleX12}
              onChange={(e) => setSampleX12(e.target.value)}
            />
            {diffResult && (
              <div className="rounded border bg-muted/20 p-3 text-xs space-y-1">
                <strong>
                  差异分析结果（基线 v{diffResult.baselineVersion} · {diffResult.aiAssisted ? "AI MAP 辅助草稿" : "确定性规则差异"}）
                </strong>
                {diffResult.diff.addedRequiredSegments.length > 0 && (
                  <div>新增必填段：{diffResult.diff.addedRequiredSegments.join("、")}</div>
                )}
                {diffResult.diff.observedNewSegmentsInSample.length > 0 && (
                  <div>样本新发现段：{diffResult.diff.observedNewSegmentsInSample.join("、")}</div>
                )}
                {diffResult.diff.missingRequiredInSample.length > 0 && (
                  <div>样本缺失必填段：{diffResult.diff.missingRequiredInSample.join("、")}</div>
                )}
                <pre className="whitespace-pre-wrap font-sans pt-1">{diffResult.mappingDraftAdvice}</pre>
              </div>
            )}
            {dryRunResult && <ReadableX12View document={dryRunResult} />}
          </div>
        </>
      )}
    </section>
  )
}
