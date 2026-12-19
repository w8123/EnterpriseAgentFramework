export const W_NS = 'http://schemas.openxmlformats.org/wordprocessingml/2006/main'
export const R_NS = 'http://schemas.openxmlformats.org/officeDocument/2006/relationships'
export const WP_NS = 'http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing'
export const A_NS = 'http://schemas.openxmlformats.org/drawingml/2006/main'
export const PIC_NS = 'http://schemas.openxmlformats.org/drawingml/2006/picture'
export const V_NS = 'urn:schemas-microsoft-com:vml'
export const O_NS = 'urn:schemas-microsoft-com:office:office'
export const W14_NS = 'http://schemas.microsoft.com/office/word/2010/wordml'
export const W15_NS = 'http://schemas.microsoft.com/office/word/2012/wordml'
export const PKG_REL_NS = 'http://schemas.openxmlformats.org/package/2006/relationships'
export const CT_NS = 'http://schemas.openxmlformats.org/package/2006/content-types'
export const XML_NS = 'http://www.w3.org/XML/1998/namespace'
export const XMLNS_NS = 'http://www.w3.org/2000/xmlns/'

export const DOCX_MIME =
  'application/vnd.openxmlformats-officedocument.wordprocessingml.document'

export const REL_OFFICE_DOCUMENT =
  'http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument'
export const REL_STYLES =
  'http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles'
export const REL_COMMENTS =
  'http://schemas.openxmlformats.org/officeDocument/2006/relationships/comments'
export const REL_COMMENTS_EXTENDED =
  'http://schemas.microsoft.com/office/2011/relationships/commentsExtended'
export const REL_IMAGE =
  'http://schemas.openxmlformats.org/officeDocument/2006/relationships/image'

export const CT_DOCUMENT_MAIN =
  'application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml'
export const CT_STYLES =
  'application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml'
export const CT_COMMENTS =
  'application/vnd.openxmlformats-officedocument.wordprocessingml.comments+xml'
export const CT_COMMENTS_EXTENDED =
  'application/vnd.openxmlformats-officedocument.wordprocessingml.commentsExtended+xml'

export const MAX_IMPORT_BYTES = 20 * 1024 * 1024
export const MAX_UNZIPPED_BYTES = 50 * 1024 * 1024
export const MAX_SINGLE_ENTRY_BYTES = 25 * 1024 * 1024
export const MAX_ZIP_ENTRIES = 1000
export const MAX_COMPRESSION_RATIO = 100
export const MIN_BYTES_FOR_RATIO_CHECK = 256 * 1024

export const SUGGESTION_COMMENT_INITIALS = 'EAFSG'

export const ALLOWED_IMAGE_MIME_TO_EXT: Readonly<Record<string, string>> = {
  'image/png': 'png',
  'image/jpeg': 'jpeg',
  'image/jpg': 'jpeg',
  'image/gif': 'gif',
  'image/webp': 'webp',
  'image/bmp': 'bmp',
}

export const ALLOWED_IMAGE_EXT_TO_MIME: Readonly<Record<string, string>> = {
  png: 'image/png',
  jpg: 'image/jpeg',
  jpeg: 'image/jpeg',
  gif: 'image/gif',
  webp: 'image/webp',
  bmp: 'image/bmp',
}
