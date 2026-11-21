import type { MappingConfig, MappingRule } from "@/types/mapping"
export type MappingNode = {
  id: string
  label: string
  path: string
  scope: MappingRule["scope"]
  kind: "object" | "array" | "string" | "number" | "boolean" | "null"
  value: string
  itemKind?: string
  fullPath?: string
  children: MappingNode[]
}
function xmlDocument(text: string) {
  if (text.length > 262144 || /<!DOCTYPE|<!ENTITY/i.test(text))
    throw new Error("XML 模板过大或包含不支持的实体声明")
  const doc = new DOMParser().parseFromString(text, "application/xml")
  if (doc.querySelector("parsererror")) throw new Error("XML 模板格式无效")
  return doc
}
export function sourceTree(
  text: string,
  sourceLoop?: string,
  loops: MappingConfig["loops"] = []
): MappingNode[] {
  if (!text) return []
  const loopPaths = new Map<string, MappingRule["scope"]>()
  const paths = new Map<string, string>()
  for (const loop of loops || []) {
    const path = loop.parent
      ? (paths.get(loop.parent) || "") + "/" + loop.source
      : loop.source
    paths.set(loop.id, path)
    loopPaths.set(path, loop.id)
  }
  const doc = xmlDocument(text),
    root = doc.documentElement,
    legacy =
      root.localName === "Transactions" &&
      Array.from(root.children).some((e) => e.localName === "Transaction"),
    tx = legacy
      ? Array.from(root.children).find((e) => e.localName === "Transaction")!
      : root
  function step(e: Element) {
    return e.namespaceURI
      ? `*[local-name()='${e.localName}' and namespace-uri()='${e.namespaceURI}']`
      : e.tagName
  }
  function node(
    e: Element,
    parent: string,
    fullParent: string,
    scope: MappingRule["scope"],
    depth: number
  ): MappingNode {
    if (depth > 20) throw new Error("来源XML最多20层")
    const name = e.localName
    let part = legacy ? name : step(e)
    if (legacy && name === "N1Loop") {
      const q = e.querySelector("N101")?.textContent
      if (q && /^[A-Za-z0-9_-]+$/.test(q)) part += `[N1/N101='${q}']`
    }
    if (legacy && ["DTM", "REF"].includes(name)) {
      const q = e.querySelector(name + "01")?.textContent
      if (q && /^[A-Za-z0-9_-]+$/.test(q)) part += `[${name}01='${q}']`
    }
    const fullPath = fullParent ? fullParent + "/" + part : part,
      loopScope = loopPaths.get(fullPath),
      detail =
        !!loopScope ||
        (sourceLoop ? fullPath === sourceLoop : legacy && name === "PO1Loop"),
      s = loopScope || (detail ? "DETAIL" : scope),
      path = detail ? "" : parent ? parent + "/" + part : part
    const children = Array.from(e.children).map((c) =>
      node(c, path, fullPath, s, depth + 1)
    )
    for (const attr of Array.from(e.attributes).filter(
      (a) => a.namespaceURI !== "http://www.w3.org/2000/xmlns/"
    )) {
      const part = attr.namespaceURI
        ? `@*[local-name()='${attr.localName}' and namespace-uri()='${attr.namespaceURI}']`
        : "@" + attr.name
      const attrPath = path ? path + "/" + part : part
      children.push({
        id: s + ":" + attrPath,
        label: "@" + attr.name,
        path: attrPath,
        fullPath: fullPath + "/" + part,
        scope: s,
        kind: "string",
        value: attr.value,
        children: [],
      })
    }
    if (e.children.length === 0 && children.length) {
      const textPath = path ? path + "/text()" : "text()"
      children.push({
        id: s + ":" + textPath,
        label: "文本",
        path: textPath,
        scope: s,
        kind: "string",
        value: e.textContent || "",
        children: [],
      })
    }
    return {
      id: detail ? s + ":" + fullPath : s + ":" + path,
      label: e.tagName,
      path,
      fullPath,
      scope: s,
      kind: children.length ? "object" : "string",
      value: children.length ? "" : (e.textContent || "").trim(),
      children: unique(children),
    }
  }
  if (!tx.children.length && !tx.attributes.length)
    return [
      {
        id: "ORDER:.",
        label: tx.tagName,
        path: ".",
        scope: "ORDER",
        kind: "string",
        value: tx.textContent || "",
        children: [],
      },
    ]
  return unique(
    Array.from(tx.children)
      .map((e) => node(e, "", "", "ORDER", 0))
      .concat(
        Array.from(tx.attributes)
          .filter((a) => a.namespaceURI !== "http://www.w3.org/2000/xmlns/")
          .map((a) => ({
            id: "ORDER:@" + a.name,
            label: "@" + a.name,
            path: a.namespaceURI
              ? `@*[local-name()='${a.localName}' and namespace-uri()='${a.namespaceURI}']`
              : "@" + a.name,
            scope: "ORDER" as const,
            kind: "string" as const,
            value: a.value,
            children: [],
          }))
      )
  )
}

function unique(nodes: MappingNode[]): MappingNode[] {
  const out = new Map<string, MappingNode>()
  for (const n of nodes) {
    const old = out.get(n.id)
    if (old) old.children = unique([...old.children, ...n.children])
    else out.set(n.id, n)
  }
  return [...out.values()]
}
export function targetTree(
  value: unknown,
  detailPath?: string,
  loops: MappingConfig["loops"] = []
): MappingNode[] {
  const loopPaths = new Map<string, MappingRule["scope"]>(),
    paths = new Map<string, string>()
  for (const loop of loops || []) {
    const path = loop.parent
      ? (paths.get(loop.parent) || "") + "." + loop.target
      : loop.target
    paths.set(loop.id, path)
    loopPaths.set(path, loop.id)
  }
  function nodes(
    value: unknown,
    parent: string,
    fullParent: string,
    scope: MappingRule["scope"]
  ): MappingNode[] {
    if (value == null || typeof value !== "object" || Array.isArray(value))
      return []
    return Object.entries(value).map(([label, v]) => {
      const full = fullParent ? fullParent + "." + label : label,
        relative = parent ? parent + "." + label : label,
        loopScope = loopPaths.get(full),
        isLoop = !!loopScope || full === detailPath,
        s = loopScope || (isLoop ? "DETAIL" : scope),
        path = isLoop ? "" : relative
      const kind =
        v === null
          ? "null"
          : Array.isArray(v)
            ? "array"
            : typeof v === "object"
              ? "object"
              : typeof v === "number"
                ? "number"
                : typeof v === "boolean"
                  ? "boolean"
                  : "string"
      const prototype = Array.isArray(v) ? v[0] : v,
        children = nodes(prototype, isLoop ? "" : relative, full, s)
      return {
        id: (isLoop ? "LOOP:" : s + ":") + (isLoop ? full : path),
        label,
        path: isLoop ? full : path,
        scope: s,
        kind,
        itemKind: Array.isArray(v) ? typeof v[0] : undefined,
        value: kind === "object" || kind === "array" ? "" : String(v ?? "null"),
        children,
      }
    })
  }
  return nodes(value, "", "", "ORDER")
}
export function flattenTree(nodes: MappingNode[]): MappingNode[] {
  return nodes.flatMap((n) => [n, ...flattenTree(n.children)])
}
export function neutralTemplate(v: unknown): unknown {
  if (Array.isArray(v)) return v.length ? [neutralTemplate(v[0])] : []
  if (v && typeof v === "object")
    return Object.fromEntries(
      Object.entries(v).map(([k, x]) => [k, neutralTemplate(x)])
    )
  return typeof v === "number"
    ? 0
    : typeof v === "boolean"
      ? false
      : v === null
        ? null
        : ""
}
export function parseTarget(text: string): Record<string, unknown> {
  let value: unknown
  if (text.trim().startsWith("<")) {
    const root = xmlDocument(text).documentElement
    function read(e: Element): unknown {
      const type = e.getAttribute("type"),
        children = Array.from(e.children)
      if (type === "array") return children.map(read)
      if (type === "null") return null
      if (
        (!children.length && e.attributes.length === 0) ||
        (!children.length &&
          Array.from(e.attributes).every(
            (a) =>
              a.name === "type" ||
              a.namespaceURI === "http://www.w3.org/2000/xmlns/"
          ))
      ) {
        if (type === "number") {
          const n = Number(e.textContent)
          if (!Number.isFinite(n)) throw new Error("目标 XML 数字类型无效")
          return n
        }
        if (type === "boolean") {
          if (!["true", "false"].includes(e.textContent || ""))
            throw new Error("目标 XML 布尔类型无效")
          return e.textContent === "true"
        }
        return e.textContent || ""
      }
      const result: Record<string, unknown> = {}
      const attrs = Array.from(e.attributes).filter(
        (a) =>
          a.name !== "type" &&
          a.namespaceURI !== "http://www.w3.org/2000/xmlns/"
      )
      if (attrs.length)
        result._attributes = Object.fromEntries(
          attrs.map((a) => [a.name, a.value])
        )
      if (!children.length && attrs.length) result._text = e.textContent || ""
      for (const c of children) {
        const v = read(c),
          key = c.tagName
        if (key in result) {
          const old = result[key]
          result[key] = Array.isArray(old) ? [...old, v] : [old, v]
        } else result[key] = v
      }
      return result
    }
    const parsed = read(root)
    value =
      root.getAttribute("type") === "array" ||
      root.getAttribute("type") === "object" ||
      ["Items", "Orders"].includes(root.localName)
        ? parsed
        : { [root.tagName]: parsed }
  } else value = JSON.parse(text)
  if (Array.isArray(value)) value = value[0]
  if (!value || typeof value !== "object" || Array.isArray(value))
    throw new Error("目标模板需为对象或非空对象数组")
  function check(v: unknown, depth: number) {
    if (depth > 10) throw new Error("目标模板最多10层")
    if (Array.isArray(v)) {
      if (v.length > 100) throw new Error("模板数组最多100项")
      v.forEach((x) => check(x, depth + 1))
    } else if (v && typeof v === "object")
      for (const [k, x] of Object.entries(v)) {
        if (!/^[A-Za-z_][A-Za-z0-9_:]*$/.test(k))
          throw new Error("目标字段名需兼容 XML：" + k)
        check(x, depth + 1)
      }
  }
  check(value, 0)
  if (JSON.stringify(value).length > 65536) throw new Error("目标模板最大64KiB")
  return value as Record<string, unknown>
}
export function inferredLoop(template: unknown): string | undefined {
  const nodes = flattenTree(targetTree(template))
  return (
    nodes.find((n) => n.label === "yt_order_detail" && n.children.length)
      ?.path || nodes.find((n) => n.kind === "array" && n.children.length)?.path
  )
}
export function adoptTarget(
  c: MappingConfig,
  template: Record<string, unknown>,
  name: string
): MappingConfig {
  const detailPath = c.loops?.length ? undefined : inferredLoop(template),
    target = neutralTemplate(template),
    leaves = flattenTree(targetTree(target, detailPath, c.loops)),
    rules = c.rules
      .map((r) => ({
        ...r,
        target:
          r.scope === "ORDER" && !c.template
            ? "yt_order." + r.target
            : r.target,
      }))
      .filter((r) =>
        leaves.some(
          (n) =>
            !n.children.length && n.scope === r.scope && n.path === r.target
        )
      )
  return { ...c, template: target, detailPath, targetName: name, rules }
}
export function buildRule(
  source: MappingNode,
  target: MappingNode
): MappingRule {
  if (
    target.kind === "object" ||
    (target.kind === "array" && target.children.length)
  )
    throw new Error("请选择容器下面的字段；对象数组请先配置循环")
  if (
    target.scope !== "ORDER" &&
    source.scope !== "ORDER" &&
    source.scope !== target.scope
  )
    throw new Error("当前循环字段只能引用当前循环或报文根字段")
  const rootSource = source.scope === "ORDER",
    sourcePath =
      target.scope === "ORDER" && source.scope !== "ORDER"
        ? source.fullPath || source.path
        : source.path
  return {
    scope: target.scope,
    source: sourcePath,
    target: target.path,
    sourceScope:
      target.scope !== "ORDER" ? (rootSource ? "ROOT" : "LOOP") : "ROOT",
    transform:
      target.kind === "array"
        ? target.itemKind === "number"
          ? "ARRAY_NUMBER"
          : target.itemKind === "boolean"
            ? "ARRAY_BOOLEAN"
            : "ARRAY_TEXT"
        : target.kind === "number"
          ? "NUMBER"
          : target.kind === "boolean"
            ? "BOOLEAN"
            : /date|ship_no_later/i.test(target.label) &&
                /^\d{8}$/.test(source.value)
              ? "DATE"
              : "COPY",
    value: "",
    required: false,
  }
}
