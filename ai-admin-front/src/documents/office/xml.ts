import { W_NS, XMLNS_NS, XML_NS } from './constants'

const XML_PROLOG = '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'

function isInvalidTagStartChar(ch: string): boolean {
  return (
    ch === '' ||
    ch === ' ' ||
    ch === '\t' ||
    ch === '\r' ||
    ch === '\n' ||
    ch === '/' ||
    ch === '>' ||
    ch === '<' ||
    ch === '?' ||
    ch === '!' ||
    ch === '=' ||
    ch === '"' ||
    ch === "'"
  )
}

function isTagNameDelimiter(ch: string): boolean {
  return (
    ch === ' ' ||
    ch === '\t' ||
    ch === '\r' ||
    ch === '\n' ||
    ch === '/' ||
    ch === '>' ||
    ch === '<' ||
    ch === '=' ||
    ch === '"' ||
    ch === "'"
  )
}

export function verifyWellFormedXml(rawXml: string, label = 'XML'): void {
  const xml = rawXml.charCodeAt(0) === 0xfeff ? rawXml.slice(1) : rawXml
  if (xml.trim().length === 0) {
    throw new Error(`${label} 内容为空`)
  }
  if (/<!\s*(doctype|entity)\b/i.test(xml)) {
    throw new Error(`${label} 包含禁止的 DOCTYPE 或外部实体声明`)
  }

  const stack: string[] = []
  let rootCount = 0
  let i = 0
  const len = xml.length

  while (i < len) {
    const ch = xml[i]
    if (ch !== '<') {
      if (stack.length === 0 && ch !== ' ' && ch !== '\t' && ch !== '\r' && ch !== '\n') {
        throw new Error(`${label} 在根节点之外存在非法字符`)
      }
      i += 1
      continue
    }

    if (xml.startsWith('<!--', i)) {
      const closeIdx = xml.indexOf('-->', i + 4)
      if (closeIdx < 0) {
        throw new Error(`${label} 注释未闭合`)
      }
      i = closeIdx + 3
      continue
    }

    if (xml.startsWith('<![CDATA[', i)) {
      if (stack.length === 0) {
        throw new Error(`${label} CDATA 位于根节点之外`)
      }
      const closeIdx = xml.indexOf(']]>', i + 9)
      if (closeIdx < 0) {
        throw new Error(`${label} CDATA 未闭合`)
      }
      i = closeIdx + 3
      continue
    }

    if (xml.startsWith('<!', i)) {
      throw new Error(`${label} 包含禁止的 XML 声明结构`)
    }

    if (xml.startsWith('<?', i)) {
      const closeIdx = xml.indexOf('?>', i + 2)
      if (closeIdx < 0) {
        throw new Error(`${label} 处理指令未闭合`)
      }
      const target = xml.slice(i + 2, closeIdx).trim().split(/\s+/)[0]?.toLowerCase() ?? ''
      if (target !== 'xml' && target !== 'mso-application') {
        throw new Error(`${label} 包含不支持的 XML 处理指令: ${target}`)
      }
      i = closeIdx + 2
      continue
    }

    if (xml[i + 1] === '/') {
      let j = i + 2
      if (j >= len || isInvalidTagStartChar(xml[j])) {
        throw new Error(`${label} 闭合标签名无效`)
      }
      while (j < len && !isTagNameDelimiter(xml[j])) {
        j += 1
      }
      const closeName = xml.slice(i + 2, j)
      while (j < len && (xml[j] === ' ' || xml[j] === '\t' || xml[j] === '\r' || xml[j] === '\n')) {
        j += 1
      }
      if (j >= len || xml[j] !== '>') {
        throw new Error(`${label} 闭合标签格式错误: </${closeName}>`)
      }
      const openName = stack.pop()
      if (!openName || openName !== closeName) {
        throw new Error(`${label} 标签不匹配: 期望 </${openName ?? 'none'}>，实际 </${closeName}>`)
      }
      i = j + 1
      continue
    }

    let j = i + 1
    if (j >= len || isInvalidTagStartChar(xml[j])) {
      throw new Error(`${label} 起始标签名无效`)
    }
    while (j < len && !isTagNameDelimiter(xml[j])) {
      j += 1
    }
    const tagName = xml.slice(i + 1, j)

    let quote: '"' | "'" | null = null
    let selfClosing = false
    let closed = false

    while (j < len) {
      const c = xml[j]
      if (quote !== null) {
        if (c === '<') {
          throw new Error(`${label} 属性值中包含未转义的 <`)
        }
        if (c === quote) {
          quote = null
        }
        j += 1
        continue
      }
      if (c === '"' || c === "'") {
        quote = c
        j += 1
        continue
      }
      if (c === '<') {
        throw new Error(`${label} 标签内部存在嵌套的 <`)
      }
      if (c === '/' && xml[j + 1] === '>') {
        selfClosing = true
        closed = true
        j += 2
        break
      }
      if (c === '>') {
        closed = true
        j += 1
        break
      }
      j += 1
    }

    if (!closed || quote !== null) {
      throw new Error(`${label} 标签未闭合: <${tagName}>`)
    }

    if (stack.length === 0) {
      if (rootCount > 0) {
        throw new Error(`${label} 存在多个根节点`)
      }
      rootCount += 1
    }
    if (!selfClosing) {
      stack.push(tagName)
    }
    i = j
  }

  if (rootCount !== 1 || stack.length > 0) {
    throw new Error(`${label} 结构不完整，未闭合标签: ${stack.join(', ')}`)
  }
}

export function parseXml(rawXml: string, label = 'XML'): Document {
  verifyWellFormedXml(rawXml, label)
  const xml = rawXml.charCodeAt(0) === 0xfeff ? rawXml.slice(1) : rawXml
  const doc = new DOMParser().parseFromString(xml, 'application/xml')
  const root = doc.documentElement
  if (
    !root ||
    root.localName === 'parsererror' ||
    root.tagName === 'parsererror' ||
    doc.getElementsByTagName('parsererror').length > 0
  ) {
    throw new Error(`${label} 解析失败`)
  }
  return doc
}

export function serializeXml(doc: Document): string {
  const serialized = new XMLSerializer().serializeToString(doc)
  const stripped = serialized.replace(/^\s*<\?xml[^>]*\?>\s*/i, '')
  return `${XML_PROLOG}\n${stripped}`
}

export function isEl(node: Element, ns: string, prefix: string, local: string): boolean
export function isEl(node: Node | null | undefined, ns: string, prefix: string, local: string): node is Element
export function isEl(
  node: Node | null | undefined,
  ns: string,
  prefix: string,
  local: string,
): node is Element {
  if (!node || node.nodeType !== 1) {
    return false
  }
  const el = node as Element
  if (el.namespaceURI && el.namespaceURI !== 'http://www.w3.org/1999/xhtml') {
    return el.namespaceURI === ns && el.localName === local
  }
  return el.tagName === `${prefix}:${local}` || el.nodeName === `${prefix}:${local}`
}

export function isLocalEl(node: Node | null | undefined, local: string): node is Element {
  if (!node || node.nodeType !== 1) {
    return false
  }
  const el = node as Element
  return el.localName === local || el.tagName === local
}

export function isW(node: Element, local: string): boolean
export function isW(node: Node | null | undefined, local: string): node is Element
export function isW(node: Node | null | undefined, local: string): node is Element {
  return isEl(node, W_NS, 'w', local)
}

export function childElements(parent: ParentNode): Element[] {
  const result: Element[] = []
  const nodes = parent.childNodes
  for (let i = 0; i < nodes.length; i += 1) {
    const child = nodes[i]
    if (child && child.nodeType === 1) {
      result.push(child as Element)
    }
  }
  return result
}

export function findChildW(parent: ParentNode, local: string): Element | undefined {
  const nodes = parent.childNodes
  for (let i = 0; i < nodes.length; i += 1) {
    const child = nodes[i]
    if (isW(child, local)) {
      return child
    }
  }
  return undefined
}

export function findChildrenW(parent: ParentNode, local: string): Element[] {
  const result: Element[] = []
  const nodes = parent.childNodes
  for (let i = 0; i < nodes.length; i += 1) {
    const child = nodes[i]
    if (isW(child, local)) {
      result.push(child)
    }
  }
  return result
}

export function findDescendants(
  root: ParentNode,
  predicate: (el: Element) => boolean,
): Element[] {
  const out: Element[] = []
  const visit = (parent: ParentNode) => {
    const nodes = parent.childNodes
    for (let i = 0; i < nodes.length; i += 1) {
      const child = nodes[i]
      if (child && child.nodeType === 1) {
        const el = child as Element
        if (predicate(el)) {
          out.push(el)
        }
        visit(el)
      }
    }
  }
  visit(root)
  return out
}

export function getAttr(
  el: Element,
  ns: string,
  prefix: string,
  local: string,
): string | null {
  const prefixed = el.getAttribute(`${prefix}:${local}`)
  if (prefixed !== null) {
    return prefixed
  }
  const byNs = el.getAttributeNS(ns, local)
  if (byNs !== null && byNs !== '') {
    return byNs
  }
  if (el.hasAttributeNS(ns, local)) {
    return el.getAttributeNS(ns, local)
  }
  return el.getAttribute(local)
}

export function getWAttr(el: Element, local: string): string | null {
  return getAttr(el, W_NS, 'w', local)
}

export function setAttr(
  el: Element,
  ns: string,
  prefix: string,
  local: string,
  value: string,
): void {
  el.removeAttribute(`${prefix}:${local}`)
  el.removeAttributeNS(ns, local)
  el.setAttribute(`${prefix}:${local}`, value)
}

export function setWAttr(el: Element, local: string, value: string): void {
  setAttr(el, W_NS, 'w', local, value)
}

export function removeWAttr(el: Element, local: string): void {
  el.removeAttribute(`w:${local}`)
  el.removeAttributeNS(W_NS, local)
  el.removeAttribute(local)
}

export function setXmlSpacePreserve(el: Element): void {
  el.removeAttribute('xml:space')
  el.setAttributeNS(XML_NS, 'xml:space', 'preserve')
}

export function createXmlEl(
  doc: Document,
  ns: string,
  prefix: string,
  local: string,
): Element {
  return doc.createElementNS(ns, `${prefix}:${local}`)
}

export function createW(doc: Document, local: string): Element {
  return doc.createElementNS(W_NS, `w:${local}`)
}

export function ensureRootNamespaces(
  root: Element,
  entries: ReadonlyArray<readonly [string, string]>,
): void {
  for (const [prefix, uri] of entries) {
    const qName = `xmlns:${prefix}`
    if (!root.getAttribute(qName) && !root.getAttributeNS(XMLNS_NS, prefix)) {
      root.setAttributeNS(XMLNS_NS, qName, uri)
    }
  }
}
