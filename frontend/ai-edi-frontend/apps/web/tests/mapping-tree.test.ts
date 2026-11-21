import { describe,it,expect } from "vitest"
import { adoptTarget,buildRule,flattenTree,parseTarget,sourceTree,targetTree } from "../src/pages/Workflow/mappingTree"
const xml=`<Transactions><Transaction><BEG><BEG03>ONE</BEG03></BEG><N1Loop><N1><N101>ST</N101><N102>Buyer</N102></N1></N1Loop><PO1Loop><PO1><PO102>2</PO102></PO1><Products><VP>ACES1</VP></Products></PO1Loop><PO1Loop><PO1><PO102>3</PO102></PO1><Products><VP>ACES2</VP></Products></PO1Loop></Transaction></Transactions>`
describe("visual mapping contracts",()=>{
 it("uses qualified source paths and merges item samples into one loop",()=>{const tree=flattenTree(sourceTree(xml));expect(tree.filter(n=>n.id==="DETAIL:Products/VP")).toHaveLength(1);expect(tree.find(n=>n.label==="N102")?.path).toBe("N1Loop[N1/N101='ST']/N1/N102")})
 it("connects numeric fields using DETAIL scope and supports cross-scope sources",()=>{const source=flattenTree(sourceTree(xml)).find(n=>n.path==="PO1/PO102")!;const targets=flattenTree(targetTree({order:{id:"",items:[{qty:0}]}},"order.items"));const rule=buildRule(source,targets.find(n=>n.label==="qty")!);expect(rule).toMatchObject({scope:"DETAIL",source:"PO1/PO102",target:"qty",transform:"NUMBER"});expect(buildRule(source,targets.find(n=>n.label==="id")!)).toMatchObject({scope:"ORDER",source:"PO1Loop/PO1/PO102",sourceScope:"ROOT"})})
 it("reads typed and simple XML target templates",()=>{expect(parseTarget('<Orders type="array"><item type="object"><order type="object"><qty type="number">2</qty></order></item></Orders>')).toEqual({order:{qty:2}});expect(parseTarget('<Items><yt_order><order_id>ONE</order_id></yt_order></Items>')).toEqual({yt_order:{order_id:"ONE"}})})
 it("neutralizes sample values and migrates old ORDER paths when adopting a template",()=>{const c=adoptTarget({revision:0,rules:[{scope:"ORDER",source:"BEG/BEG05",target:"order_date",transform:"DATE",value:"",required:false}]},{yt_order:{order_date:"2026-01-01",yt_order_detail:[{qty:5}]}},"target.json");expect(c.rules[0].target).toBe("yt_order.order_date");expect(c.detailPath).toBe("yt_order.yt_order_detail");expect(c.template).toEqual({yt_order:{order_date:"",yt_order_detail:[{qty:0}]}})})
 it("rejects entities and incompatible target names",()=>{expect(()=>parseTarget('<!DOCTYPE foo><foo/>')).toThrow();expect(()=>parseTarget('{"bad-key":"value"}')).toThrow()})
})

 it("recognizes arbitrary namespaced XML and configurable repeated-node loops",()=>{
  const xml="<Invoice xmlns='urn:invoice' id='42'><Date>20261004</Date><Lines><Line sku='A'><Qty>2</Qty></Line><Line sku='B'><Qty>3</Qty></Line></Lines></Invoice>"
  const first=flattenTree(sourceTree(xml)),line=first.find(n=>n.label==="Line")!
  expect(first.some(n=>n.label==="@id")).toBe(true)
  expect(line.fullPath).toContain("namespace-uri()='urn:invoice'")
  const looped=flattenTree(sourceTree(xml,line.fullPath))
  expect(looped.find(n=>n.label==="Qty")?.scope).toBe("DETAIL")
  expect(looped.find(n=>n.label==="@sku")?.path).toBe("@sku")
  expect(parseTarget("<t:Out xmlns:t='urn:out'><t:Value unit='EA'>1</t:Value></t:Out>")).toEqual({"t:Out":{"t:Value":{_attributes:{unit:"EA"},_text:"1"}}})
 })

it("allows root fields inside a loop and primitive-array targets",()=>{
 const source=flattenTree(sourceTree(xml)).find(n=>n.path==="BEG/BEG03")!
 const target=flattenTree(targetTree({items:[{orderId:""}],ids:[""]},"items"))
 expect(buildRule(source,target.find(n=>n.label==="orderId")!)).toMatchObject({scope:"DETAIL",sourceScope:"ROOT",source:"BEG/BEG03"})
 expect(buildRule(source,target.find(n=>n.label==="ids")!)).toMatchObject({transform:"ARRAY_TEXT"})
})
