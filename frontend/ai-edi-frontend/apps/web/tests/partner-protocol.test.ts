import { describe, it, expect } from "vitest"
import { mergeProtocol } from "../src/pages/Partners/PartnerProtocolForm"
import type { Partner } from "@/types/edi"
const original = {
  partnerCode: "TEST",
  partnerName: "Partner",
  status: "ENABLED",
  mode: "LIVE",
  as2Id: "PEER",
  selfAs2Id: "SELF",
  as2Url: "https://example.com/as2",
  signAlgorithm: "SHA-256",
  encryptAlgorithm: "AES256_CBC",
  compress: true,
  mdnSigned: true,
  mdnMode: "SYNC",
  connectTimeoutMs: 15000,
  readTimeoutMs: 60000,
  isaId: "OLD",
  selfIsaId: "SELF-X12",
  x12Version: "00401",
  gsVersion: "004010",
  usageIndicator: "T",
  elementSeparator: "*",
  segmentTerminator: "~",
  componentSeparator: ">",
} as Partner
describe("protocol config scope", () => {
  it("AS2 changes preserve X12 and parse booleans/timeouts", () => {
    const d = new FormData()
    d.set("as2Id", "NEW")
    d.set("compress", "false")
    d.set("readTimeoutMs", "90000")
    d.set("isaId", "SHOULD-NOT-CHANGE")
    const next = mergeProtocol(original, d, "as2")
    expect(next.as2Id).toBe("NEW")
    expect(next.compress).toBe(false)
    expect(next.readTimeoutMs).toBe(90000)
    expect(next.isaId).toBe("OLD")
    expect(next.mdnSigned).toBe(true)
  })
  it("X12 changes preserve AS2 and basic identity", () => {
    const d = new FormData()
    d.set("isaId", "NEW-X12")
    d.set("as2Id", "SHOULD-NOT-CHANGE")
    d.set("partnerName", "SHOULD-NOT-CHANGE")
    const next = mergeProtocol(original, d, "x12")
    expect(next.isaId).toBe("NEW-X12")
    expect(next.as2Id).toBe("PEER")
    expect(next.partnerName).toBe("Partner")
    expect(next.compress).toBe(true)
  })
})
