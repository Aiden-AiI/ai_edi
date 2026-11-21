import { it, expect, vi } from "vitest"
import { render, screen, fireEvent } from "@testing-library/react"
import { SearchChoice } from "../src/components/common/SearchChoice"
it("searches all partners beyond the visible list and supports keyboard selection",()=>{const onChange=vi.fn();const options=Array.from({length:300},(_,i)=>["P"+i,"伙伴 "+i] as [string,string]);render(<SearchChoice label="交易伙伴" value="P0" options={options} onChange={onChange}/>);fireEvent.click(screen.getByRole("combobox"));const input=screen.getByRole("textbox",{name:"搜索交易伙伴名称或编码"});fireEvent.change(input,{target:{value:"P299"}});expect(screen.getAllByRole("option")).toHaveLength(1);fireEvent.keyDown(input,{key:"Enter"});expect(onChange).toHaveBeenCalledWith("P299");expect(screen.queryByRole("listbox")).toBeNull()})
