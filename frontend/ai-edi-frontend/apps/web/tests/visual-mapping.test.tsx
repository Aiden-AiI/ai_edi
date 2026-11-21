import { beforeEach,it,expect,vi } from "vitest"
import { render,screen,fireEvent } from "@testing-library/react"
import { useState } from "react"
import type { MappingConfig } from "../src/types/mapping"
import { VisualMappingEditor } from "../src/pages/Workflow/VisualMappingEditor"
beforeEach(()=>vi.stubGlobal("ResizeObserver",class{observe(){} disconnect(){}}))
const draft={revision:0,rules:[],template:{order:{items:[{qty:0}]}},detailPath:"order.items",sourceTemplate:"<Transactions><Transaction><PO1Loop><PO1><PO102>2</PO102></PO1></PO1Loop></Transaction></Transactions>"}
it("supports click selection as an alternative to dragging",()=>{const changed=vi.fn();render(<VisualMappingEditor partner="TEST" draft={draft} onChange={changed} onSample={()=>{}} onTest={()=>{}} busy={false}/>);fireEvent.click(screen.getByRole("button",{name:"选择来源 PO1/PO102"}));fireEvent.click(screen.getByRole("button",{name:"映射目标 qty"}));expect(changed.mock.calls[0][0].rules).toHaveLength(1)})

it("allows mapping default order IDs and root fields into default item fields",()=>{
 const changed=vi.fn(),config={revision:0,rules:[],sourceTemplate:"<Transactions><Transaction><BEG><BEG03>O-1</BEG03></BEG><PO1Loop><PO1><PO102>2</PO102></PO1></PO1Loop></Transaction></Transactions>"}
 render(<VisualMappingEditor partner="TEST" draft={config} onChange={changed} onSample={()=>{}} onTest={()=>{}} busy={false}/>);
 fireEvent.click(screen.getByRole("button",{name:"选择来源 BEG/BEG03"}));
 const ids=screen.getAllByRole("button",{name:"映射目标 order_id",exact:true});fireEvent.click(ids[0]);
 expect(changed.mock.calls[0][0].rules[0]).toMatchObject({scope:"ORDER",target:"order_id"});
 fireEvent.click(screen.getByRole("button",{name:"选择来源 BEG/BEG03"}));fireEvent.click(ids[1]);
 expect(changed.mock.calls[1][0].rules[0]).toMatchObject({scope:"DETAIL",target:"order_id",sourceScope:"ROOT"});
})

it("configures per-item conditions with constants and root field branches",()=>{
 function Editor(){const [config,setConfig]=useState<MappingConfig>({...draft,rules:[{scope:"DETAIL",source:"PO1/PO102",target:"qty",transform:"NUMBER",value:"",required:false}]});return <><VisualMappingEditor partner="TEST" draft={config} onChange={setConfig} onSample={()=>{}} onTest={()=>{}} busy={false}/><output data-testid="rules">{JSON.stringify(config.rules)}</output></>}
 render(<Editor/>);fireEvent.click(screen.getByRole("button",{name:"映射目标 qty"}));fireEvent.click(screen.getByLabelText("启用条件映射"));fireEvent.change(screen.getByLabelText("条件比较方式"),{target:{value:"GT"}});fireEvent.change(screen.getByLabelText("条件比较值"),{target:{value:"10"}});fireEvent.change(screen.getByLabelText("命中时固定值"),{target:{value:"1"}});fireEvent.change(screen.getByLabelText("否则输出方式"),{target:{value:"FIELD"}});fireEvent.change(screen.getByLabelText("否则来源字段"),{target:{value:JSON.stringify({path:"PO1/PO102",scope:"LOOP"})}});
 const rule=JSON.parse(screen.getByTestId("rules").textContent!)[0];expect(rule.condition).toMatchObject({operator:"GT",operand:"10",thenBranch:{value:"1"},elseBranch:{source:"PO1/PO102",sourceScope:"LOOP"}})
})

it("reloads serialized fixed-value conditions without turning null sources into field selectors",()=>{
 const condition={source:"PO1/PO102",sourceScope:"LOOP" as const,operator:"GT" as const,operand:"10",thenBranch:{source:null,value:"1"},elseBranch:{source:null,value:"0"}};
 render(<VisualMappingEditor partner="TEST" draft={{...draft,rules:[{scope:"DETAIL",source:"PO1/PO102",target:"qty",transform:"NUMBER",value:"",required:false,condition} as unknown as import("../src/types/mapping").MappingRule]}} onChange={()=>{}} onSample={()=>{}} onTest={()=>{}} busy={false}/>);
 fireEvent.click(screen.getByRole("button",{name:"映射目标 qty"}));expect((screen.getByLabelText("命中时固定值") as HTMLInputElement).value).toBe("1");expect((screen.getByLabelText("否则固定值") as HTMLInputElement).value).toBe("0")
})
