export type BlockKind = 'title' | 'heading' | 'paragraph' | 'table' | 'pageBreak' | 'image'
export interface Block {
  id: string
  kind: BlockKind
  text: string
  cells?: string[][]
  image?: string
  align?: 'left' | 'center' | 'right' | 'justify'
  fontSize?: number
  fontFamily?: string
  bold?: boolean
  italic?: boolean
  underline?: boolean
  color?: string
  lineHeight?: number
  runs?: TextRun[]
  sourceIndex?: number
  /** PDF physical page dimensions in points. */
  width?: number
  height?: number
}
export type TextRun = Pick<
  Block,
  'text' | 'bold' | 'italic' | 'underline' | 'fontSize' | 'fontFamily' | 'color'
>
export interface Anchor {
  blockId: string
  start: number
  end: number
  quote: string
}
export interface DocComment extends Anchor {
  id: string
  author: string
  text: string
  resolved: boolean
  replies: string[]
}
export type ReviewIssue = Suggestion | DocComment
export interface Suggestion extends Anchor {
  author?: string
  id: string
  replacement: string
  reason: string
  source?: string
  status: 'pending' | 'accepted' | 'rejected' | 'stale'
  title?: string
  level?: 'high' | 'medium' | 'info'
}
export interface DocContent {
  blocks: Block[]
  comments: DocComment[]
  suggestions: Suggestion[]
  originalDocx?: string
  /** For these drafts originalDocx holds the current Word package, never a template. */
  format?: 'word-v1' | 'pdf-v1'
  /** Current verified bytes, never part of WorkspaceInput. */
  originalPdf?: string
}
export interface LayoutBlock {
  blockId: string
  page: number
  x: number
  y: number
  width: number
  height: number
}
export interface LayoutInfo {
  layoutId: string
  pages: number
  blocks: LayoutBlock[]
}

export interface DocumentSummary {
  id: string
  title: string
  revision: number
  updatedAt: string
  label?: string
  externalRef?: string
}
export interface WorkspaceDocument extends DocumentSummary {
  content: DocContent
}
export type DocumentMode = 'read' | 'suggest' | 'auto'
export interface WorkspaceInput {
  type: 'document'
  documentId: string
  revision: number
  title: string
  mode: DocumentMode
  blocks: Pick<Block, 'id' | 'kind' | 'text'>[]
  selection?: Anchor
  layout?: LayoutInfo
}
