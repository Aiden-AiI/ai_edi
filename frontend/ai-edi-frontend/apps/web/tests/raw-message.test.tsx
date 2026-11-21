import { expect, it, vi } from "vitest"
import { render, screen, fireEvent } from "@testing-library/react"
import {
  RawMessageDialog,
  formatMessage,
} from "../src/components/edi/RawMessageDialog"
const { downloadBlob } = vi.hoisted(() => ({ downloadBlob: vi.fn() }))
vi.mock("../src/services/api", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../src/services/api")>()),
  downloadBlob,
}))

it("formats JSON without changing large numeric IDs or strings; preserves invalid payloads", () => {
  const source = String.raw`{"id":9007199254740993,"items":[{"text":"a, [b] \"quoted\""}],"empty":{}}`
  const formatted = formatMessage(source, "JSON")
  expect(formatted).toContain('\n  "id": 9007199254740993,')
  expect(formatted).toContain('"empty": {}')
  expect(JSON.parse(formatted)).toEqual(JSON.parse(source))
  expect(formatMessage("{bad}", "JSON")).toBe("{bad}")
  expect(formatMessage('{"ok":true}', "HTTP")).toBe('{\n  "ok": true\n}')
})
it("formats XML/X12 safely while preserving mixed content and refusing DTD parsing", () => {
  const xml = "<Items><ASN><Package><Qty>1</Qty></Package></ASN></Items>"
  expect(formatMessage(xml, "XML")).toContain(
    "\n    <Package>\n      <Qty>1</Qty>"
  )
  expect(formatMessage("<p>a<b>b</b>c</p>", "XML")).toBe("<p>a<b>b</b>c</p>")
  const namespaced = formatMessage(
    '<Root xmlns="urn:edi"><Line><Qty>1</Qty></Line></Root>',
    "XML"
  )
  expect(namespaced.match(/xmlns=/g)).toHaveLength(1)
  const declared = formatMessage(
    '<?xml version="1.0" encoding="UTF-8"?><Root><Qty>1</Qty></Root>',
    "XML"
  )
  expect(declared.match(/<\?xml/g)).toHaveLength(1)
  const dtd = '<!DOCTYPE a [<!ENTITY e "x">]><a>&e;</a>'
  expect(formatMessage(dtd, "XML")).toBe(dtd)
  expect(formatMessage("ST*856*1~BSN*00*ASN~SE*3*1~", "X12")).toBe(
    "ST*856*1~\nBSN*00*ASN~\nSE*3*1~"
  )
})
it("opens independently, toggles original text and downloads original bytes", async () => {
  downloadBlob.mockClear()
  const source = "<Items><ASN><Qty>1</Qty></ASN></Items>"
  const bytes = new TextEncoder().encode(source)
  render(
    <RawMessageDialog
      id="xml"
      title="MAP输出原文"
      format="XML"
      filename="message.xml"
      onClose={() => {}}
      load={async () => ({
        body: source,
        base64: btoa(source),
        sha256: "hash",
        bytes: bytes.length,
      })}
    />
  )
  const formatted = await screen.findByLabelText("格式化报文")
  expect(formatted.textContent).toContain("\n  <ASN>")
  expect(screen.getByRole("dialog", { name: "MAP输出原文" })).toBeTruthy()
  fireEvent.click(screen.getByRole("button", { name: "原始文本" }))
  expect(screen.getByLabelText("原始报文").textContent).toBe(source)
  fireEvent.click(screen.getByRole("button", { name: "下载原消息文件" }))
  await screen.findByText("已下载原消息文件")
  const [blob, filename] = downloadBlob.mock.calls[0]!
  const reader = new FileReader()
  const downloaded = await new Promise<ArrayBuffer>((resolve) => {
    reader.onload = () => resolve(reader.result as ArrayBuffer)
    reader.readAsArrayBuffer(blob)
  })
  expect(Array.from(new Uint8Array(downloaded))).toEqual(Array.from(bytes))
  expect(filename).toBe("message.xml")
})
it("keeps read errors inside the popup and can retry", async () => {
  const load = vi
    .fn()
    .mockRejectedValueOnce(new Error("原文读取失败"))
    .mockResolvedValue({ body: "{}", base64: "e30=", sha256: "h", bytes: 2 })
  render(
    <RawMessageDialog
      id="retry"
      title="JSON原文"
      format="JSON"
      filename="message.json"
      onClose={() => {}}
      load={load}
    />
  )
  await screen.findByRole("alert")
  expect(screen.getByRole("dialog", { name: "JSON原文" })).toBeTruthy()
  fireEvent.click(screen.getByRole("button", { name: "重新加载原文" }))
  await screen.findByLabelText("格式化报文")
  expect(load).toHaveBeenCalledTimes(2)
})
it("downloads a large original file with a fresh ticket instead of preview bytes", async () => {
  downloadBlob.mockClear()
  const load = vi.fn().mockResolvedValueOnce({body:"partial-preview",base64:null,bytes:150000000,sha256:"full-hash",downloadUrl:"/api/inventory-files/download/expired"}).mockResolvedValue({body:"partial-preview",base64:null,bytes:150000000,sha256:"full-hash",downloadUrl:"/api/inventory-files/download/fresh"})
  let href=""
  const click=vi.spyOn(HTMLAnchorElement.prototype,"click").mockImplementation(function(){href=this.getAttribute("href")||""})
  render(<RawMessageDialog id="large" title="完整846" format="X12" filename="inventory.x12" load={load} onClose={()=>{}}/>)
  await screen.findByLabelText("格式化报文")
  expect(screen.getByRole("button",{name:"复制预览文本"})).toBeTruthy()
  fireEvent.click(screen.getByRole("button",{name:"下载原消息文件"}))
  await screen.findByText("已下载原消息文件")
  expect(href).toBe("/api/inventory-files/download/fresh")
  expect(load).toHaveBeenCalledTimes(2)
  expect(downloadBlob).not.toHaveBeenCalled()
  click.mockRestore()
})
