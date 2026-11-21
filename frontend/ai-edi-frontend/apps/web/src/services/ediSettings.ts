import { api, jsonRequest } from "./api"
export type EdiSettings = {
  as2DataDir: string
  storageRoot: string
  receiveConcurrency: number
  orderGlobalConcurrency: number
  orderPerPartnerConcurrency: number
  orderQueueCapacity: number
  orderLeaseMs: number
  orderPollMs: number
}
export type EdiSettingsView = {
  active: EdiSettings
  saved: EdiSettings
  revision: string
  restartRequired: boolean
  configFile: string
  externallyManaged: string[]
}
export type DirectoryCheck = {
  path: string
  type: string
  totalBytes: number
  usableBytes: number
}
export type StorageChecks = { as2: DirectoryCheck; edi: DirectoryCheck }
export const ediSettingsApi = {
  get: () => api<EdiSettingsView>("/edi/settings"),
  save: (
    values: EdiSettings,
    revision: string,
    storageMigrationConfirmed: boolean
  ) =>
    api<EdiSettingsView>(
      "/edi/settings",
      jsonRequest("PUT", { values, revision, storageMigrationConfirmed })
    ),
  check: (values: EdiSettings) =>
    api<StorageChecks>(
      "/edi/settings/storage-check",
      jsonRequest("POST", values)
    ),
}
