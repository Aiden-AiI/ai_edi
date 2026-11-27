import { describe, it, expect, vi, beforeEach } from "vitest"
import { render, screen, fireEvent } from "@testing-library/react"
import { InvoicesPage } from "../src/pages/Invoices/InvoicesPage"
import { InventoryImapPanel } from "../src/pages/Inventory/InventoryImapPanel"
import { ReconcilePanel } from "../src/pages/Exceptions/ReconcilePanel"
import { invoicesApi } from "../src/services/invoice810"
import { inventoryImapApi } from "../src/services/inventory846"
import { reconcileApi } from "../src/services/ops"
import { partnersApi } from "../src/services/edi"

describe("P0 UI modules", () => {
  beforeEach(() => {
    vi.restoreAllMocks()
    vi.spyOn(partnersApi, "list").mockResolvedValue([
      {
        partnerCode: "ACME",
        partnerName: "Acme Corp",
        status: "ACTIVE",
        mode: "LIVE",
        as2Id: "ACME",
        selfAs2Id: "SELF",
        as2Url: "https://acme.example/as2",
        signAlgorithm: "SHA-256",
        encryptAlgorithm: "AES256_CBC",
        compress: true,
        mdnMode: "ASYNC",
        mdnSigned: true,
        connectTimeoutMs: 10000,
        readTimeoutMs: 30000,
        x12Version: "00401",
        gsVersion: "004010",
        usageIndicator: "P",
        elementSeparator: "*",
        segmentTerminator: "~",
        componentSeparator: ">",
      },
    ])
  })

  it("renders InvoicesPage with 810 invoice list", async () => {
    vi.spyOn(invoicesApi, "list").mockResolvedValue({
      items: [
        {
          id: "inv-1",
          partnerCode: "ACME",
          invoiceNo: "INV-2026-001",
          poNumber: "PO-9001",
          asnNumber: "ASN-9001",
          idempotencyKey: "k-1",
          environment: "P",
          status: "READY",
          eventId: null,
          totalAmount: "250.00",
          currencyCode: "USD",
          lineCount: 2,
          mappingProfile: "",
          detail: "",
          createdAt: Date.now(),
          updatedAt: Date.now(),
          functionalAck: null,
        },
      ],
      total: 1,
      page: 1,
      pageSize: 20,
    })

    render(<InvoicesPage />)
    expect(await screen.findByText("INV-2026-001")).toBeTruthy()
    expect(screen.getByText("USD 250.00")).toBeTruthy()
  })

  it("renders InventoryImapPanel channels and quarantine", async () => {
    vi.spyOn(inventoryImapApi, "channels").mockResolvedValue([
      {
        id: "ch-1",
        orgId: "default",
        name: "仓库库存邮箱",
        host: "imap.example.com",
        port: 993,
        sslMode: "IMAPS",
        username: "edi@example.com",
        passwordConfigured: true,
        folder: "INBOX",
        allowedSenders: ["@example.com"],
        subjectRules: [{ partnerCode: "ACME", subjectRegex: ".*846.*" }],
        pollIntervalSeconds: 300,
        enabled: true,
        updatedBy: "admin",
        updatedAt: Date.now(),
      },
    ])
    vi.spyOn(inventoryImapApi, "quarantine").mockResolvedValue({
      items: [
        {
          id: "q-1",
          orgId: "default",
          channelId: "ch-1",
          folder: "INBOX",
          uidValidity: 1,
          mailUid: 42,
          sender: "unknown@vendor.com",
          subject: "Unmatched Stock CSV",
          attachmentName: "stock.csv",
          attachmentBytes: 128,
          reasonCode: "ZERO_MATCH",
          detail: "未命中任何规则",
          status: "OPEN",
          assignedPartner: "",
          inventoryJobId: "",
          createdAt: Date.now(),
          updatedAt: Date.now(),
        },
      ],
      total: 1,
      page: 1,
      size: 20,
    })

    render(<InventoryImapPanel />)
    expect(await screen.findByText("仓库库存邮箱")).toBeTruthy()
    expect(await screen.findByText("Unmatched Stock CSV")).toBeTruthy()
  })

  it("renders ReconcilePanel summary and triggers manual scan", async () => {
    vi.spyOn(reconcileApi, "summary").mockResolvedValue({
      openTotal: 2,
      overdueCount: 1,
      mismatchCount: 1,
      byRule: { ACK855_OVERDUE: 1, INV810_AMOUNT_MISMATCH: 1 },
      latestReport: null,
    })
    vi.spyOn(reconcileApi, "issues").mockResolvedValue({
      items: [
        {
          id: "rec-1",
          orgId: "default",
          partnerCode: "ACME",
          poNumber: "PO-9001",
          environment: "P",
          ruleCode: "INV810_AMOUNT_MISMATCH",
          severity: "ERROR",
          status: "OPEN",
          sourceDocType: "810",
          sourceRefId: "job-1",
          relatedRefId: "INV-9001",
          expectedSummary: "300.00",
          actualSummary: "500.00",
          detail: "金额偏差超容差",
          exceptionCaseId: "",
          detectedAt: Date.now(),
          updatedAt: Date.now(),
          resolvedAt: null,
        },
      ],
      total: 1,
      page: 1,
      size: 20,
      ruleCounts: { INV810_AMOUNT_MISMATCH: 1 },
    })
    vi.spyOn(reconcileApi, "reports").mockResolvedValue([])
    const scanSpy = vi.spyOn(reconcileApi, "scan").mockResolvedValue({
      scannedOrders: 5,
      scanned997: 1,
      openedIssues: 0,
      refreshedIssues: 1,
      autoResolvedIssues: 0,
      finishedAt: Date.now(),
    })

    render(<ReconcilePanel />)
    expect(await screen.findByText("PO-9001")).toBeTruthy()
    fireEvent.click(screen.getByRole("button", { name: "立即执行对账扫描" }))
    expect(scanSpy).toHaveBeenCalledTimes(1)
  })
})
