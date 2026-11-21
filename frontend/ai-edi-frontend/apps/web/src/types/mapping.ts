export type MappingBranch = {
  source?: string
  value?: string
  sourceScope?: "ROOT" | "LOOP"
}
export type MappingCondition = {
  source: string
  operator:
    | "EQ"
    | "NE"
    | "GT"
    | "GTE"
    | "LT"
    | "LTE"
    | "EMPTY"
    | "NOT_EMPTY"
    | "CONTAINS"
    | "STARTS_WITH"
    | "ENDS_WITH"
    | "IN"
  operand: string
  thenBranch: MappingBranch
  elseBranch: MappingBranch
  sourceScope?: "ROOT" | "LOOP"
}
export type MappingRule = {
  scope: "ORDER" | "DETAIL" | "PACKAGE" | "ITEM"
  source: string
  target: string
  transform:
    | "COPY"
    | "DATE"
    | "DATE_PLUS_ONE"
    | "NUMBER"
    | "CONSTANT"
    | "BOOLEAN"
    | "LITERAL"
    | "ARRAY_TEXT"
    | "ARRAY_NUMBER"
    | "ARRAY_BOOLEAN"
  value: string
  required: boolean
  sourceScope?: "ROOT" | "LOOP"
  condition?: MappingCondition
}
export type MappingConfig = {
  loops?: {
    id: "PACKAGE" | "ITEM"
    parent?: string | null
    source: string
    target: string
  }[]
  revision: number
  rules: MappingRule[]
  template?: unknown
  detailPath?: string
  sourceTemplate?: string
  sourceName?: string
  targetName?: string
  sourceLoop?: string
  outputFormat?: "XML" | "JSON" | "X12"
  targetXmlTemplate?: string
}
export type MappingPreview = {
  sourceXml: string
  targetXml: string
  orders: { orderId: string; json: unknown }[]
  outputFormat?: "XML" | "JSON" | "X12"
  output?: string
}

export type AiSampleResult = {
  draft: MappingConfig
  preview: MappingPreview
  differences: string[]
  notes: string[]
  matchesTarget: boolean
}
